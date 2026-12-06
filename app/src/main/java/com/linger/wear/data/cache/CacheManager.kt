package com.linger.wear.data.cache

import android.os.SystemClock
import android.util.Log
import androidx.room.withTransaction
import com.linger.wear.data.db.CacheFileVersion
import com.linger.wear.data.db.LingerDatabase
import com.linger.wear.data.db.LocalAudioEntity
import com.linger.wear.data.db.cacheFileVersion
import com.linger.wear.data.image.ArtworkRepository
import com.linger.wear.data.image.PaletteRepository
import com.linger.wear.data.storage.LingerPaths
import com.linger.wear.playback.PlaybackLocalIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal object StreamCacheRegistry {
    val mutation = Mutex()
    @Volatile var generation: Long = 0L
        private set
    @Volatile var discardActive: (() -> Unit)? = null

    fun invalidate() {
        generation++
        discardActive?.invoke()
    }
}

internal enum class CacheKind { AUDIO, ARTWORK }

internal sealed interface CacheClearStatus {
    data object Idle : CacheClearStatus
    data class Running(val progress: Float) : CacheClearStatus
    data class Finished(val success: Boolean) : CacheClearStatus
}

internal data class CacheUsage(val audio: Long = 0L, val artwork: Long = 0L, val total: Long = 0L)

private const val EVICTION_BATCH_SIZE = 32

internal fun audioBudgetBytes(limitMb: Int): Long = limitMb.coerceAtLeast(0) * 1024L * 1024L * 85 / 100

class CacheManager(
    private val database: LingerDatabase,
    private val paths: LingerPaths,
    private val artworkRepository: ArtworkRepository,
    private val paletteRepository: PaletteRepository,
    private val applicationScope: CoroutineScope,
    private val beforeClearAudio: suspend () -> Unit = {},
) {
    private val dao = database.dao()
    private val _clearStatus = MutableStateFlow<CacheClearStatus>(CacheClearStatus.Idle)
    internal val clearStatus = _clearStatus.asStateFlow()

    internal fun startClear(kind: CacheKind) {
        if (!_clearStatus.compareAndSet(CacheClearStatus.Idle, CacheClearStatus.Running(0f))) return
        applicationScope.launch(Dispatchers.IO) {
            var lastUpdate = SystemClock.elapsedRealtime()
            fun report(progress: Float) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastUpdate >= 100L) {
                    lastUpdate = now
                    _clearStatus.value = CacheClearStatus.Running(progress)
                }
            }
            var success = false
            try {
                when (kind) {
                    CacheKind.AUDIO -> {
                        beforeClearAudio()
                        clearAudio(afterTransfersStopped = false, ::report)
                    }
                    CacheKind.ARTWORK -> clearArtwork(::report)
                }
                success = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("LingerCache", "Cache cleanup failed", e)
            } finally {
                _clearStatus.value = CacheClearStatus.Finished(success)
            }
        }
    }

    internal fun acknowledgeClear() {
        val status = _clearStatus.value
        if (status is CacheClearStatus.Finished) _clearStatus.compareAndSet(status, CacheClearStatus.Idle)
    }

    suspend fun enforceLimit(limitMb: Int) = withContext(Dispatchers.IO) {
        StreamCacheRegistry.mutation.withLock {
            withContext(NonCancellable) { makeRoomLocked(audioBudgetBytes(limitMb)) }
        }
        Unit
    }

    internal suspend fun admitAudioLocked(limitMb: Int, size: Long, replacement: LocalAudioEntity? = null): Boolean {
        val budget = audioBudgetBytes(limitMb)
        if (size <= 0L || size > budget) return false
        val replacedBytes = replacement?.takeIf {
            it.kind == "CACHE" && it.completedAt > 0L && ownedFile(it.filePath) != null
        }?.size?.coerceAtLeast(0L) ?: 0L
        return makeRoomLocked(budget - size + replacedBytes, replacement?.fingerprint)
    }

    private suspend fun makeRoomLocked(targetBytes: Long, keepFingerprint: String? = null): Boolean {
        var bytesToFree = dao.completedAudioCacheBytes() - targetBytes
        if (bytesToFree <= 0L) return true
        val candidates = dao.evictionCandidates(keepFingerprint)
        val removed = ArrayList<CacheFileVersion>()
        for (offset in candidates.indices step EVICTION_BATCH_SIZE) {
            val batch = candidates.subList(offset, minOf(offset + EVICTION_BATCH_SIZE, candidates.size))
            val unlinked = ArrayList<CacheFileVersion>(batch.size)
            for (version in batch) {
                val file = ownedFile(version.filePath) ?: continue
                if (file.exists() && !file.delete()) continue
                unlinked += version
                bytesToFree -= version.size
                if (bytesToFree <= 0L) break
            }
            removed += deleteVersions(unlinked)
            if (bytesToFree <= 0L) break
        }
        PlaybackLocalIndex.rejectVersions(removed)
        return bytesToFree <= 0L
    }

    internal suspend fun invalidate(record: LocalAudioEntity): Boolean = withContext(Dispatchers.IO) {
        StreamCacheRegistry.mutation.withLock {
            withContext(NonCancellable) { invalidateVersions(listOf(record.cacheFileVersion())) }
        }
    }

    internal suspend fun invalidateCurrent(fingerprint: String, expectedPath: String): Boolean = withContext(Dispatchers.IO) {
        StreamCacheRegistry.mutation.withLock {
            val record = dao.localAudio(fingerprint, "CACHE") ?: return@withLock false
            if (record.filePath != expectedPath) return@withLock false
            withContext(NonCancellable) { invalidateVersions(listOf(record.cacheFileVersion())) }
        }
    }

    internal suspend fun invalidateCollection(records: List<LocalAudioEntity>): Boolean = withContext(Dispatchers.IO) {
        StreamCacheRegistry.mutation.withLock {
            withContext(NonCancellable) { invalidateVersions(records.map { it.cacheFileVersion() }) }
        }
    }

    private suspend fun invalidateVersions(versions: List<CacheFileVersion>): Boolean {
        val removed = versions.chunked(EVICTION_BATCH_SIZE).flatMap { deleteVersions(it) }
        PlaybackLocalIndex.rejectVersions(removed)
        var succeeded = removed.isNotEmpty() || versions.isEmpty()
        for (version in removed) {
            val file = ownedFile(version.filePath) ?: continue
            if (!file.delete() && file.exists()) succeeded = false
        }
        return succeeded
    }

    private suspend fun deleteVersions(versions: List<CacheFileVersion>): List<CacheFileVersion> {
        if (versions.isEmpty()) return emptyList()
        return database.withTransaction {
            versions.filter { dao.deleteCacheVersion(it.fingerprint, it.filePath, it.completedAt) > 0 }
        }
    }

    private val audioRoot by lazy { paths.audioCacheDir.canonicalFile }

    private fun ownedFile(path: String): File? {
        val uri = PlaybackLocalIndex.localUri(path)?.takeIf { it.scheme == "file" } ?: return null
        return runCatching {
            val candidate = File(requireNotNull(uri.path)).canonicalFile
            candidate.takeIf {
                it.parentFile == audioRoot ||
                    (it.parentFile == audioRoot.resolve("stream") && it.name.startsWith("linger-stream-"))
            }
        }.getOrNull()
    }

    internal suspend fun usage(): CacheUsage = withContext(Dispatchers.IO) {
        var audio = 0L
        var artwork = 0L
        var total = 0L
        for (entry in paths.cacheRoot.listFiles().orEmpty()) {
            val bytes = size(entry)
            total += bytes
            when (entry.name) {
                paths.audioCacheDir.name -> audio += bytes
                paths.artworkCacheDir.name, paths.thumbnailCacheDir.name -> artwork += bytes
            }
        }
        CacheUsage(audio, artwork, total)
    }

    private fun size(root: File): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    suspend fun purgeLegacyStreamRecords() = withContext(Dispatchers.IO) {
        dao.deleteLegacyCacheRecords()
        val files = paths.streamCacheDir.listFiles()
        if (files.isNullOrEmpty()) return@withContext
        val referenced = referencedCacheFiles()
        files.forEach { file ->
            if (file.isFile && ownedFile(file.absolutePath) !in referenced) file.delete()
        }
    }

    internal suspend fun purgeOrphanedManualCacheLocked(retained: Set<String>) {
        val candidates = paths.audioCacheDir.listFiles { _, name -> name.startsWith("linger-manual-") }
        if (candidates.isNullOrEmpty()) return
        val referenced = referencedCacheFiles() + retained.mapNotNull(::ownedFile)
        for (file in candidates) {
            if (file.isFile && ownedFile(file.absolutePath) !in referenced) file.delete()
        }
    }

    private suspend fun referencedCacheFiles(): Set<File> = dao.cacheFilePaths().mapNotNull(::ownedFile).toSet()

    private suspend fun clearAudio(afterTransfersStopped: Boolean, onProgress: (Float) -> Unit = {}) {
        StreamCacheRegistry.mutation.withLock {
            StreamCacheRegistry.invalidate()
            if (afterTransfersStopped) {
                try {
                    dao.deleteAllCacheRecords()
                    if (!paths.audioCacheDir.deleteRecursively()) throw IOException("Cannot remove audio cache")
                } finally {
                    paths.audioCacheDir.mkdirs()
                    PlaybackLocalIndex.clear()
                }
                return@withLock
            }

            val records = dao.cacheFileVersions()
            val streamFiles = paths.streamCacheDir.listFiles { file ->
                file.name.startsWith("linger-stream-") && file.isFile
            }.orEmpty()
            val streamDirectory = paths.streamCacheDir.canonicalFile
            val total = (records.size + streamFiles.size).coerceAtLeast(1)
            var processed = 0
            var failed = false
            for (start in records.indices step 32) {
                val end = minOf(start + 32, records.size)
                val batch = records.subList(start, end)
                val removed = database.withTransaction {
                    batch.filter { dao.deleteCacheVersion(it.fingerprint, it.filePath, it.completedAt) > 0 }
                }
                for (record in removed) {
                    val file = ownedFile(record.filePath) ?: continue
                    if (file.parentFile != streamDirectory && !file.delete() && file.exists()) failed = true
                }
                processed += batch.size
                onProgress(processed.toFloat() / total)
            }
            for (file in streamFiles) {
                if (!file.delete() && file.exists()) failed = true
                processed++
                onProgress(processed.toFloat() / total)
            }
            if (failed) throw IOException("Some audio cache files could not be removed")
        }
    }

    private val artworkClearLock = Mutex()

    private suspend fun clearArtwork(onProgress: (Float) -> Unit = {}) = artworkClearLock.withLock {
        try {
            artworkRepository.clearAll { finishedLoaders -> onProgress(finishedLoaders / 3f) }
        } finally {
            paletteRepository.clearBackgrounds()
            dao.clearPalettes()
        }
    }

    suspend fun clearAllForLogout() = withContext(Dispatchers.IO) {
        try {
            clearAudio(afterTransfersStopped = true)
        } finally {
            clearArtwork()
        }
    }
}
