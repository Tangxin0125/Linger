package com.linger.wear.data.download

import com.linger.wear.core.model.LocalKind
import com.linger.wear.core.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

enum class TransferStage { QUEUED, CONNECTING, TRANSFERRING, FINALIZING }

data class TransferJob(
    val taskId: UUID,
    val song: Song,
    val kind: LocalKind,
    val stage: TransferStage = TransferStage.QUEUED,
    val bytes: Long = 0,
    val totalBytes: Long? = null,
) {
    val fraction: Float?
        get() = totalBytes?.takeIf { stage == TransferStage.TRANSFERRING && it > 0 }
            ?.let { (bytes.toDouble() / it).toFloat().coerceIn(0f, 1f) }
}

object TransferPause {
    private val paused = java.util.concurrent.ConcurrentHashMap<UUID, CompletableDeferred<Unit>>()

    fun pause(taskId: UUID) {
        paused.computeIfAbsent(taskId) { CompletableDeferred() }
        if (!TransferProgress.jobs.value.containsKey(taskId.toString())) resume(taskId)
    }

    fun resume(taskId: UUID) { paused.remove(taskId)?.complete(Unit) }

    internal suspend fun awaitResume(taskId: UUID) {
        while (true) {
            val resumed = paused[taskId] ?: return
            resumed.await()
        }
    }
}

object TransferProgress {
    private val _jobs = MutableStateFlow<Map<String, TransferJob>>(emptyMap())
    val jobs = _jobs.asStateFlow()
    private val _downloads = MutableStateFlow<Map<UUID, Song>>(emptyMap())
    val downloads = _downloads.asStateFlow()
    private val _saved = MutableSharedFlow<Song>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val saved = _saved.asSharedFlow()

    internal fun saved(song: Song) { _saved.tryEmit(song) }

    @Synchronized
    internal fun queued(taskId: UUID, song: Song, kind: LocalKind) {
        val key = taskId.toString()
        if (_jobs.value.containsKey(key)) return
        _jobs.update { it + (key to TransferJob(taskId, song, kind)) }
        if (kind == LocalKind.DOWNLOAD) _downloads.value += taskId to song
    }

    internal fun update(taskId: UUID, stage: TransferStage, bytes: Long, totalBytes: Long?) {
        val key = taskId.toString()
        _jobs.update { jobs ->
            val entry = jobs[key] ?: return@update jobs
            if (entry.stage == stage && entry.bytes == bytes && entry.totalBytes == totalBytes) return@update jobs
            jobs + (key to entry.copy(stage = stage, bytes = bytes, totalBytes = totalBytes))
        }
    }

    @Synchronized
    internal fun finish(taskId: UUID) {
        val key = taskId.toString()
        val entry = _jobs.value[key] ?: return
        _jobs.update { it - key }
        if (entry.kind == LocalKind.DOWNLOAD) _downloads.value -= taskId
        TransferPause.resume(taskId)
    }
}
