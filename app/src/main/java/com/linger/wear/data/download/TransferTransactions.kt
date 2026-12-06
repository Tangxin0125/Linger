package com.linger.wear.data.download

import android.net.Uri
import android.util.AtomicFile
import androidx.room.withTransaction
import com.linger.wear.core.model.LocalKind
import com.linger.wear.core.model.LocalSource
import com.linger.wear.core.model.Song
import com.linger.wear.data.AppContainer
import com.linger.wear.data.cache.StreamCacheRegistry
import com.linger.wear.data.db.EntityMappers.encodeLocalSong
import com.linger.wear.data.db.EntityMappers.toEntity
import com.linger.wear.data.db.LocalAudioEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.UUID

internal object TransferTransactions {
    @Serializable
    internal data class Commit(
        val taskId: String,
        val account: String,
        val fingerprint: String,
        val kind: LocalKind,
        val song: Song,
        val path: String,
        val previousPath: String?,
        val previousFormat: String? = null,
        val previousSize: Long? = null,
        val previousQuality: String? = null,
        val previousEffectiveBitrate: Int? = null,
        val previousLossless: Boolean? = null,
        val format: String,
        val size: Long,
        val quality: String,
        val effectiveBitrate: Int,
        val lossless: Boolean,
        val completedAt: Long,
    )

    private val gate = Mutex()
    private var startupRecovered = false
    private val json = Json { ignoreUnknownKeys = true }

    private fun directory(container: AppContainer) = File(container.applicationContext.filesDir, "linger-transfer-journal").apply { mkdirs() }
    private fun journal(container: AppContainer, id: String) = AtomicFile(File(directory(container), "$id.json"))

    suspend fun recover(container: AppContainer, discardCache: Boolean = false) = withContext(Dispatchers.IO) {
        gate.withLock {
            if (startupRecovered && !discardCache) return@withLock
            val store = container.audioFileStore
            val account = container.settingsRepository.current().transferAccount()
            val retained = mutableSetOf<String>()
            var unreadableJournal = false
            for (file in directory(container).listFiles().orEmpty().filter { it.name.endsWith(".json") }) {
                val record = AtomicFile(file)
                val entry = runCatching { json.decodeFromString(Commit.serializer(), record.readFully().decodeToString()) }.getOrNull()
                if (entry == null) {
                    unreadableJournal = true
                    android.util.Log.e("LingerTransfer", "Unreadable transfer journal: ${file.name}")
                    continue
                }
                try {
                    val staleCache = entry.kind == LocalKind.CACHE && (discardCache || entry.account != account)
                    withPublicationLock(entry.kind) { reconcile(container, entry, staleCache) }
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    retained += entry.path
                    android.util.Log.w("LingerTransfer", "Transfer recovery deferred for ${file.name}", error)
                }
            }
            if (!unreadableJournal) {
                StreamCacheRegistry.mutation.withLock { container.cacheManager.purgeOrphanedManualCacheLocked(retained) }
            }
            val live = TransferRuntime.activeTasks()
            for (kind in LocalKind.entries) {
                store.stageDirectory(kind).listFiles().orEmpty()
                    .filterNot { live.contains(it.name.substringBefore('.')) }
                    .forEach { it.delete() }
            }
            runCatching {
                store.pendingDownloads()
                    .filterNot { it.taskId in live || it.path in retained }
                    .forEach { store.remove(it.path) }
            }.onFailure { android.util.Log.w("LingerTransfer", "Couldn't sweep pending transfers", it) }
            startupRecovered = true
        }
    }

    private suspend fun <T> withPublicationLock(kind: LocalKind, block: suspend () -> T): T =
        if (kind == LocalKind.CACHE) StreamCacheRegistry.mutation.withLock { block() } else block()

    suspend fun commit(
        container: AppContainer,
        commit: Commit,
        stagedCache: File?,
        runtimeId: UUID = UUID.fromString(commit.taskId),
        onJournaled: () -> Unit = {},
    ) = gate.withLock {
        withPublicationLock(commit.kind) { commitLocked(container, commit, stagedCache, runtimeId, onJournaled) }
    }

    private suspend fun commitLocked(
        container: AppContainer,
        commit: Commit,
        stagedCache: File?,
        runtimeId: UUID,
        onJournaled: () -> Unit,
    ) {
        val store = container.audioFileStore
        currentCoroutineContext().ensureActive()
        if (!TransferRuntime.committing(runtimeId, commit.account)) {
            throw kotlinx.coroutines.CancellationException("Session ended")
        }
        withContext(NonCancellable) {
            val existing = container.dao.localAudio(commit.fingerprint, commit.kind.name)
            if (conflictsWith(commit, existing)) throw IOException("本地文件已更改，请重试")
            val entry = commit.copy(
                previousPath = existing?.filePath,
                previousFormat = existing?.format,
                previousSize = existing?.size,
                previousQuality = existing?.qualityEncoded,
                previousEffectiveBitrate = existing?.effectiveBitrate,
                previousLossless = existing?.lossless,
            )
            val cacheTarget = if (stagedCache == null) null else {
                val target = File(entry.path)
                val parent = target.parentFile ?: throw IOException("Missing cache directory")
                if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
                    throw IOException("Cannot create cache directory")
                }
                target
            }
            if (entry.kind == LocalKind.CACHE && !container.cacheManager.admitAudioLocked(
                    container.settingsRepository.current().cacheLimitMb, entry.size, existing,
                )
            ) throw IOException("缓存空间不足")

            val record = journal(container, entry.taskId)
            val output = record.startWrite()
            try {
                output.write(json.encodeToString(Commit.serializer(), entry).encodeToByteArray())
                output.fd.sync()
                record.finishWrite(output)
            } catch (error: Throwable) {
                record.failWrite(output)
                throw error
            }
            onJournaled()
            try {
                if (stagedCache != null && cacheTarget != null && !stagedCache.renameTo(cacheTarget)) {
                    throw IOException("无法发布缓存文件")
                }
                if (store.size(entry.path) != entry.size) throw IOException("写入文件长度不符")
                if (!publishAndRegister(container, entry)) throw IOException("本地记录已更改，请重试")
            } catch (error: Exception) {
                val current = runCatching { container.dao.localAudio(entry.fingerprint, entry.kind.name) }
                if (current.isSuccess && current.getOrNull()?.filePath != entry.path &&
                    runCatching { store.remove(entry.path) }.getOrDefault(false)
                ) record.delete()
                throw error
            }
            finish(container, entry)
        }
    }

    private fun conflictsWith(entry: Commit, existing: LocalAudioEntity?): Boolean =
        existing?.filePath != entry.previousPath &&
            !(entry.kind == LocalKind.CACHE && (existing == null || existing.source == LocalSource.STREAM.name))

    private suspend fun reconcile(container: AppContainer, entry: Commit, staleCache: Boolean) {
        val store = container.audioFileStore
        val current = container.dao.localAudio(entry.fingerprint, entry.kind.name)
        val record = journal(container, entry.taskId)
        if (staleCache || store.size(entry.path) != entry.size ||
            (current?.filePath != entry.path && conflictsWith(entry, current))
        ) {
            if (current?.filePath == entry.path) {
                container.database.withTransaction {
                    val row = container.dao.localAudio(entry.fingerprint, entry.kind.name)
                    if (row?.filePath == entry.path) {
                        val previous = entry.previousPath
                        if (!staleCache && previous != null && previous != entry.path &&
                            (store.size(previous) ?: 0) > 0
                        ) {
                            container.dao.upsertLocalAudio(row.copy(
                                filePath = previous,
                                format = entry.previousFormat ?: row.format,
                                size = entry.previousSize ?: (store.size(previous) ?: row.size),
                                qualityEncoded = entry.previousQuality ?: row.qualityEncoded,
                                effectiveBitrate = entry.previousEffectiveBitrate ?: row.effectiveBitrate,
                                lossless = entry.previousLossless ?: row.lossless,
                            ))
                        } else {
                            container.dao.deleteLocalAudio(entry.fingerprint, entry.kind.name)
                            if (staleCache && previous != null && previous != entry.path) {
                                store.remove(previous)
                            }
                        }
                    }
                }
            }
            if (store.remove(entry.path)) record.delete() else throw IOException("Could not remove transfer candidate")
            return
        }
        if (current?.filePath != entry.path) {
            val recovered = if (entry.kind == LocalKind.CACHE) {
                entry.copy(previousPath = current?.filePath)
            } else entry
            if ((recovered.kind == LocalKind.CACHE && !container.cacheManager.admitAudioLocked(
                    container.settingsRepository.current().cacheLimitMb, recovered.size, current,
                )) || !publishAndRegister(container, recovered)
            ) {
                if (store.remove(entry.path)) record.delete() else throw IOException("Could not remove stale transfer candidate")
                return
            }
            finish(container, recovered)
        } else {
            finish(container, entry)
        }
    }

    private suspend fun publishAndRegister(container: AppContainer, entry: Commit): Boolean {
        if (entry.kind == LocalKind.DOWNLOAD) {
            val store = container.audioFileStore
            store.publishDownload(Uri.parse(entry.path), store.downloadName(entry.song, entry.format))
        }
        return container.database.withTransaction {
            val previous = container.dao.localAudio(entry.fingerprint, entry.kind.name)
            if (previous?.filePath != entry.previousPath) return@withTransaction false
            if (entry.kind == LocalKind.CACHE) {
                container.dao.insertSongIfAbsent(entry.song.toEntity())
            }
            container.dao.upsertLocalAudio(LocalAudioEntity(
                fingerprint = entry.fingerprint,
                kind = entry.kind.name,
                filePath = entry.path,
                format = entry.format,
                size = entry.size,
                qualityEncoded = entry.quality,
                effectiveBitrate = entry.effectiveBitrate,
                lossless = entry.lossless,
                songId = entry.song.id,
                source = LocalSource.MANUAL.name,
                lastAccess = entry.completedAt,
                completedAt = entry.completedAt,
                songJson = encodeLocalSong(entry.song),
            ))
            true
        }
    }

    private fun finish(container: AppContainer, entry: Commit) {
        val previous = entry.previousPath
        if (previous == null || previous == entry.path ||
            runCatching { container.audioFileStore.remove(previous) }.getOrDefault(false)
        ) journal(container, entry.taskId).delete()
    }
}
