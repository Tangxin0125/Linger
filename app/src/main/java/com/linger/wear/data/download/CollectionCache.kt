package com.linger.wear.data.download

import android.util.AtomicFile
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.linger.wear.R
import com.linger.wear.core.design.LingerToastBus
import com.linger.wear.core.i18n.lingerString
import com.linger.wear.core.model.Playlist
import com.linger.wear.core.model.Song
import com.linger.wear.data.AppContainer
import com.linger.wear.data.db.CollectionCacheFile
import com.linger.wear.playback.PlaybackEntry
import com.linger.wear.playback.PlaybackLocalIndex
import com.linger.wear.playback.PlaybackOrigin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.TimeUnit

@Serializable
internal data class CacheCollection(val playlist: Playlist? = null, val songs: List<Song>) {
    val key: String get() = playlist?.let { "playlist:${it.id}" } ?: FAVORITES

    companion object {
        const val FAVORITES = "favorites"
        fun playlistKey(id: String) = "playlist:$id"
    }
}

internal enum class CollectionCacheStatus { EMPTY, PARTIAL, COMPLETE, RUNNING }

internal data class CachedCollection(
    val playlist: Playlist,
    val entries: List<PlaybackEntry>,
    val snapshot: CacheCollection,
)

internal data class CachedFavorites(val songs: List<Song>, val entries: List<PlaybackEntry>)

internal class CollectionFiles(rows: List<CollectionCacheFile>) {
    private val byFingerprint = rows.associateBy { it.fingerprint }
    private val bySongId = rows.groupBy { it.songId }
    private val presence = HashMap<String, Boolean>()

    fun find(song: Song): CollectionCacheFile? {
        fun CollectionCacheFile.present() = presence.getOrPut(filePath) { PlaybackLocalIndex.isPresent(filePath, size) }
        return byFingerprint[song.fingerprint]?.takeIf { it.present() }
            ?: bySongId[song.id]?.firstOrNull { it.present() }
    }
}

@OptIn(ExperimentalSerializationApi::class)
internal class CollectionCache(private val container: AppContainer) {
    private val context = container.applicationContext
    private val workManager by lazy { WorkManager.getInstance(context) }
    private val commands = Mutex()
    private val snapshotsLock = Any()
    private val snapshotChanges = MutableStateFlow(0L)
    private val partialChanges = MutableStateFlow(0L)
    private val json = Json { ignoreUnknownKeys = true }
    private val root = File(context.filesDir, "linger-cached-collections")

    private fun name(account: String, key: String) = "linger-collection:$account:${cacheToken(key)}"
    private fun accountFolder(account: String) = File(root, account)
    private fun snapshotFile(account: String, key: String) = AtomicFile(File(accountFolder(account), "${cacheToken(key)}.json"))

    private suspend fun account(): String? = container.settingsRepository.current()
        .takeIf { it.isConfigured }?.transferAccount()

    internal fun read(account: String, key: String): CacheCollection? = read(snapshotFile(account, key))

    private fun read(file: AtomicFile): CacheCollection? = synchronized(snapshotsLock) {
        try {
            file.openRead().use { json.decodeFromStream(CacheCollection.serializer(), it) }
        } catch (_: FileNotFoundException) {
            null
        } catch (error: Exception) {
            android.util.Log.w("LingerCollection", "Could not read offline list", error)
            null
        }
    }

    private fun readAll(account: String): List<CacheCollection> = accountFolder(account).listFiles().orEmpty()
        .filter { it.name.endsWith(".json") || it.name.endsWith(".json.bak") }
        .distinctBy { it.name.removeSuffix(".bak") }
        .mapNotNull { read(AtomicFile(File(it.parentFile, it.name.removeSuffix(".bak")))) }

    private fun write(account: String, snapshot: CacheCollection) {
        val file = snapshotFile(account, snapshot.key)
        synchronized(snapshotsLock) {
            val output = file.startWrite()
            try {
                val buffered = output.buffered()
                json.encodeToStream(CacheCollection.serializer(), snapshot, buffered)
                buffered.flush()  
                file.finishWrite(output)
            } catch (error: Throwable) {
                file.failWrite(output)
                throw error
            }
        }
        snapshotChanges.atomicIncrement()
    }

    private fun records(): Flow<List<CollectionCacheFile>> = container.dao.observeCollectionCacheFiles().distinctUntilChanged()

    private fun files(): Flow<CollectionFiles> = records().map(::CollectionFiles)

    private fun running(account: String, key: String): Flow<Boolean> = workManager.getWorkInfosForUniqueWorkFlow(name(account, key))
        .map { list -> list.any { !it.state.isFinished } }.distinctUntilChanged()

    fun status(snapshot: CacheCollection): Flow<CollectionCacheStatus> = flow {
        val account = account() ?: return@flow
        val coverage = if (snapshot.songs.isEmpty()) {
            flow { emit(CollectionCacheStatus.EMPTY) }
        } else {
            files().map { files ->
                val count = snapshot.songs.count { files.find(it) != null }
                when (count) {
                    0 -> CollectionCacheStatus.EMPTY
                    snapshot.songs.size -> CollectionCacheStatus.COMPLETE
                    else -> CollectionCacheStatus.PARTIAL
                }
            }.distinctUntilChanged()
        }
        val partial = partialChanges.map { hasPartial(account, snapshot.key) }.distinctUntilChanged()
        emitAll(combine(running(account, snapshot.key), coverage, partial) { running, status, hasPartial ->
            when {
                running -> CollectionCacheStatus.RUNNING
                status == CollectionCacheStatus.EMPTY && hasPartial -> CollectionCacheStatus.PARTIAL
                else -> status
            }
        })
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun offlinePlaylists(): Flow<List<Playlist>> = flow {
        val account = account()
        if (account == null) {
            emit(emptyList())
            return@flow
        }
        val playlists = snapshotChanges.map { readAll(account).filter { it.playlist != null } }.distinctUntilChanged()
        emitAll(combine(playlists, files()) { snapshots, files ->
            snapshots.mapNotNull { snapshot ->
                var count = 0
                var duration = 0L
                for (song in snapshot.songs) {
                    if (files.find(song) == null) continue
                    count++
                    duration += song.durationMs
                }
                if (count == 0) null else snapshot.playlist?.copy(songCount = count, durationSeconds = duration / 1000)
            }.sortedBy { it.name.lowercase() }
        })
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun offlinePlaylist(key: String): Flow<CachedCollection?> = flow {
        val account = account()
        if (account == null) {
            emit(null)
            return@flow
        }
        val snapshot = snapshotChanges.map { read(account, key) }.distinctUntilChanged()
        emitAll(combine(snapshot, files()) { saved, files ->
            val playlist = saved?.playlist ?: return@combine null
            val entries = saved.songs.mapNotNull { song -> files.find(song)?.entry(song) }
            if (entries.isEmpty()) null else CachedCollection(
                playlist.copy(songCount = entries.size, durationSeconds = entries.sumOf { it.song.durationMs } / 1000L),
                entries,
                saved,
            )
        })
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun offlineFavorites(): Flow<CachedFavorites> = combine(
        container.musicRepository.observeFavoriteSongs().distinctUntilChanged(),
        records(),
    ) { songs, records ->
        val files = CollectionFiles(records)
        CachedFavorites(songs, songs.mapNotNull { song -> files.find(song)?.entry(song) })
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    private fun CollectionCacheFile.entry(song: Song) = PlaybackEntry(song, PlaybackOrigin.CACHED, filePath, qualityEncoded)

    suspend fun rememberPlaylist(snapshot: CacheCollection, expectedArtworkServerId: String? = null) = withContext(Dispatchers.IO) {
        commands.withLock {
            val settings = container.settingsRepository.current()
            if (!settings.isConfigured || container.isLoggingOut.value) return@withLock
            if (expectedArtworkServerId != null && settings.serverAccountId != expectedArtworkServerId) return@withLock
            val account = settings.transferAccount()
            if (running(account, snapshot.key).first()) return@withLock
            val existing = read(account, snapshot.key)
            if (existing == snapshot) return@withLock
            val files = CollectionFiles(container.dao.collectionCacheFiles())
            if (existing != null || snapshot.songs.any { files.find(it) != null }) {
                val current = container.settingsRepository.current()
                if (!container.isLoggingOut.value && current.sameCredentials(settings)) write(account, snapshot)
            }
        }
    }

    fun start(snapshot: CacheCollection) = launchCommand {
        if (!container.musicApi.isOnline) {
            LingerToastBus.post(context.lingerString(R.string.backend_operation_offline))
            return@launchCommand
        }
        val settings = container.settingsRepository.current()
        if (!settings.isConfigured || snapshot.songs.isEmpty()) return@launchCommand
        val account = settings.transferAccount()
        if (running(account, snapshot.key).first()) return@launchCommand
        TransferRuntime.reactivate(account)
        write(account, snapshot)
        val request = OneTimeWorkRequestBuilder<TransferWorker>()
            .setInputData(workDataOf(TransferWorker.KEY_ACCOUNT to account, TransferWorker.KEY_COLLECTION to snapshot.key))
            .addTag(TAG)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        workManager.enqueueUniqueWork(name(account, snapshot.key), ExistingWorkPolicy.KEEP, request).result.awaitWorkManager()
    }

    fun pause(key: String) = launchCommand {
        val account = account() ?: return@launchCommand
        cancel(workManager.getWorkInfosForUniqueWork(name(account, key)).awaitWorkManager().filter { !it.state.isFinished }.map { it.id })
    }

    fun delete(snapshot: CacheCollection) = launchCommand {
        val account = account() ?: return@launchCommand
        val key = snapshot.key
        cancel(workManager.getWorkInfosForUniqueWork(name(account, key)).awaitWorkManager().filter { !it.state.isFinished }.map { it.id })
        val others = readAll(account).filterNot { it.key == key }.flatMap { it.songs }
        val sharedIds = others.mapTo(HashSet()) { it.id }
        val sharedFingerprints = others.mapTo(HashSet()) { it.fingerprint }
        val songs = (read(account, key)?.songs.orEmpty() + snapshot.songs).distinctBy { it.id to it.fingerprint }
        val records = songs.chunked(300).flatMap { batch ->
            container.dao.collectionCacheRecords(batch.map { it.fingerprint }, batch.map { it.id })
        }.distinctBy { it.fingerprint }
        val exclusive = records.filter { it.fingerprint !in sharedFingerprints && it.songId !in sharedIds }
        container.cacheManager.invalidateCollection(exclusive)
        partialFolder(account, key).deleteRecursively()
        snapshotFile(account, key).delete()
        snapshotChanges.atomicIncrement()
        partialChanged()
    }

    suspend fun stopAll(discardSnapshots: Boolean) = withContext(NonCancellable + Dispatchers.IO) {
        commands.withLock {
            val active = workManager.getWorkInfosByTag(TAG).awaitWorkManager().filter { !it.state.isFinished }
            cancel(active.map { it.id })
            partialRoot.deleteRecursively()
            if (discardSnapshots) {
                root.deleteRecursively()
                snapshotChanges.atomicIncrement()
            }
            partialChanged()
        }
    }

    private suspend fun cancel(ids: List<java.util.UUID>) {
        val closing = ids.mapNotNull(TransferRuntime::cancel)
        withContext(NonCancellable) {
            try {
                val operations = ids.map { workManager.cancelWorkById(it) }
                for (operation in operations) operation.result.awaitWorkManager()
            } finally {
                closing.forEach { it.await() }
                partialChanged()
            }
        }
    }

    private fun launchCommand(action: suspend () -> Unit) {
        container.applicationScope.launch(Dispatchers.IO) {
            try {
                commands.withLock {
                    if (!container.isLoggingOut.value) action()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("LingerCollection", "List cache command failed", error)
                LingerToastBus.post(context.lingerString(R.string.backend_transfer_failed))
            }
        }
    }

    private val partialRoot get() = File(container.paths.cacheRoot, "CollectionStage")
    internal fun partialFolder(account: String, key: String) = File(File(partialRoot, account), cacheToken(key))
    private fun hasPartial(account: String, key: String) = File(partialFolder(account, key), "track.part").length() > 0
    internal fun partialChanged() = partialChanges.atomicIncrement()

    internal fun trimPartials(folder: File, budget: Long) {
        val others = partialRoot.walkTopDown().maxDepth(3)
            .filter { it.name == "track.part" && it.parentFile != folder && it.isFile }
            .sortedByDescending { it.lastModified() }
        var remaining = budget / 4
        for (part in others) {
            val size = part.length()
            if (size <= remaining) {
                remaining -= size
            } else {
                part.delete()
                File(part.parentFile, "resume.json").delete()
            }
        }
    }

    private companion object { const val TAG = "linger-collection-transfer" }
}

internal fun cacheToken(value: String): String = java.security.MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray()).toHexString()

private fun MutableStateFlow<Long>.atomicIncrement() {
    while (true) {
        val previous = value
        if (compareAndSet(previous, previous + 1L)) return
    }
}
