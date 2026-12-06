package com.linger.wear.playback

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.linger.wear.data.cache.StreamCacheRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.util.ArrayDeque
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

internal class StreamCaptureStore(
    directoryProvider: () -> File,
    private val byteLimit: () -> Long,
    private val onComplete: (Completed) -> Unit,
) {
    data class Completed(val uri: Uri, val file: File, val size: Long, val generation: Long)

    private val captures = mutableSetOf<Capture>()
    private val writer = CoroutineScope(Dispatchers.IO.limitedParallelism(1))
    private var reserved = 0L
    private var stopped = false
    private val directory by lazy(directoryProvider)
    private val staging by lazy { directory.resolve(".capture").resolve(processStagingName) }

    @Synchronized
    fun canStart(size: Long): Boolean = hasCapacity(size)

    private fun hasCapacity(size: Long): Boolean =
        !stopped && size > 0L && size <= byteLimit() - reserved && captures.size < 2

    @Synchronized
    fun start(uri: Uri, size: Long): Capture? {
        if (!hasCapacity(size)) return null
        val file = staging.resolve("${UUID.randomUUID()}.part")
        val capture = Capture(uri, file, size, StreamCacheRegistry.generation)
        reserved += size
        captures.add(capture)
        writer.launch { capture.writeFile() }
        return capture
    }

    fun discardActive() {
        val active = synchronized(this) { captures.toList() }
        active.forEach { it.discard() }
    }

    fun stop() {
        synchronized(this) { stopped = true }
        discardActive()
    }

    fun release(completed: Completed) {
        completed.file.delete()
        synchronized(this) { reserved -= completed.size }
    }

    suspend fun publish(completed: Completed, save: suspend (file: File, actualFormat: String?) -> Boolean): Boolean {
        try {
            if (completed.generation != StreamCacheRegistry.generation) return false
            val format = audioTrackFormat(completed.file) ?: return false
            return StreamCacheRegistry.mutation.withLock {
                if (completed.generation != StreamCacheRegistry.generation || completed.file.length() != completed.size) {
                    return@withLock false
                }
                val destination = directory.resolve("linger-stream-${UUID.randomUUID()}.$format")
                if (!completed.file.renameTo(destination)) return@withLock false
                var saved = false
                try {
                    saved = save(destination, format)
                    saved
                } finally {
                    if (!saved) destination.delete()
                }
            }
        } finally {
            release(completed)
        }
    }

    private fun audioTrackFormat(file: File): String? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("audio/")) continue
                extractor.selectTrack(i)
                return when (mime) {
                    "audio/mpeg" -> "mp3"
                    "audio/flac" -> "flac"
                    "audio/vorbis" -> "ogg"
                    "audio/opus" -> "opus"
                    "audio/mp4a-latm", "audio/alac" -> "m4a"
                    "audio/raw" -> "wav"
                    else -> "bin"
                }
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            extractor.release()
        }
    }

    inner class Capture internal constructor(
        private val uri: Uri,
        private val file: File,
        private val size: Long,
        private val generation: Long,
    ) {
        private val wake = Channel<Unit>(Channel.CONFLATED)
        private val ready = ArrayDeque<Chunk>()
        private val free = ArrayDeque<Chunk>()
        private var allocated = 0
        private var partial: Chunk? = null
        private var received = 0L
        private var closed = false
        private var abandoned = false

        @Synchronized
        fun append(buffer: ByteArray, offset: Int, count: Int) {
            if (closed || abandoned) return
            if (generation != StreamCacheRegistry.generation || count > size - received) {
                discard()
                return
            }
            var copied = 0
            while (copied < count) {
                val chunk = partial ?: takeChunk() ?: run {
                    discard()
                    return
                }
                val bytes = minOf(count - copied, CHUNK_BYTES - chunk.size)
                buffer.copyInto(chunk.bytes, chunk.size, offset + copied, offset + copied + bytes)
                chunk.size += bytes
                copied += bytes
                if (chunk.size == CHUNK_BYTES) {
                    ready.addLast(chunk)
                    partial = null
                } else {
                    partial = chunk
                }
            }
            received += count
            if (ready.isNotEmpty()) wake.trySend(Unit)
        }

        private fun takeChunk(): Chunk? = free.pollFirst() ?: if (allocated < MAX_CHUNKS) {
            allocated++
            Chunk()
        } else null

        @Synchronized
        fun discard() {
            abandoned = true
            closed = true
            partial = null
            ready.clear()
            free.clear()
            wake.trySend(Unit)
        }

        @Synchronized
        fun close() {
            if (closed) return
            if (received != size || generation != StreamCacheRegistry.generation) {
                discard()
                return
            }
            closed = true
            partial?.let(ready::addLast)
            partial = null
            wake.trySend(Unit)
        }

        internal suspend fun writeFile() {
            var written = 0L
            var complete = false
            try {
                if (synchronized(this) { abandoned }) return
                if (!staging.isDirectory && !staging.mkdirs() && !staging.isDirectory) return
                FileOutputStream(file).use { output ->
                    while (true) {
                        val chunk = synchronized(this) {
                            if (generation != StreamCacheRegistry.generation) discard()
                            ready.pollFirst()
                        }
                        if (chunk == null) {
                            if (synchronized(this) { closed && ready.isEmpty() }) break
                            wake.receive()
                            continue
                        }
                        output.write(chunk.bytes, 0, chunk.size)
                        written += chunk.size
                        synchronized(this) {
                            if (!abandoned && !closed) {
                                chunk.size = 0
                                free.addLast(chunk)
                            }
                        }
                    }
                }
                complete = synchronized(this) { !abandoned } && written == size && file.length() == size
            } catch (_: java.io.IOException) {
            } finally {
                discard()
                wake.close()
                val publish = synchronized(this@StreamCaptureStore) {
                    captures.remove(this)
                    val accepted = complete && !stopped && generation == StreamCacheRegistry.generation
                    if (!accepted) reserved -= size
                    accepted
                }
                if (publish) onComplete(Completed(uri, file, size, generation)) else file.delete()
            }
        }
    }

    private class Chunk(val bytes: ByteArray = ByteArray(CHUNK_BYTES), var size: Int = 0)

    companion object {
        private const val CHUNK_BYTES = 32 * 1024
        private const val MAX_CHUNKS = 8
        private val processStagingName = UUID.randomUUID().toString()

        fun purgeStaleFiles(directory: File) {
            directory.resolve(".capture").listFiles().orEmpty()
                .filterNot { it.name == processStagingName }
                .forEach { it.deleteRecursively() }
            directory.resolve("stream").deleteRecursively()  
        }
    }
}
