package com.linger.wear.data.download

import android.util.AtomicFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

internal class CollectionResume(private val folder: File) {
    val raw = File(folder, "track.part")
    private val sidecar = AtomicFile(File(folder, "resume.json"))

    @Serializable
    private data class Resume(val key: String, val validatorHeader: String, val validator: String, val total: Long)

    fun discard() {
        raw.delete()
        sidecar.delete()
    }

    fun pendingKey(): String? = if (raw.length() > 0) readSidecar()?.key else null

    private fun readSidecar(): Resume? = runCatching {
        Json.decodeFromString(Resume.serializer(), sidecar.readFully().decodeToString())
    }.getOrNull()

    suspend fun receive(client: OkHttpClient, url: String, key: String, maxBytes: Long): Long {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot create cache staging directory")
        val previous = readSidecar()
        val offset = raw.length()
        if (previous?.key == key && offset > 0 && offset <= previous.total && previous.total <= maxBytes) {
            if (offset == previous.total) return offset
            val resumed = request(client, url, key, previous, offset, maxBytes)
            if (resumed != null) return resumed
        }
        discard()
        return request(client, url, key, null, 0L, maxBytes) ?: throw IOException("Incomplete audio response")
    }

    private suspend fun request(
        client: OkHttpClient,
        url: String,
        key: String,
        previous: Resume?,
        offset: Long,
        maxBytes: Long,
    ): Long? {
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity").apply {
            if (previous != null) {
                header("Range", "bytes=$offset-")
                header("If-Range", previous.validator)
            }
        }.build()
        return client.newCall(request).consumeTransferBody { response ->
            val active = currentCoroutineContext()
            write(response, key, previous, offset, maxBytes) { active.ensureActive() }
        }
    }

    private fun write(
        response: Response,
        key: String,
        previous: Resume?,
        offset: Long,
        maxBytes: Long,
        checkActive: () -> Unit,
    ): Long? {
        checkActive()
        if (response.code in 400..499 && response.code != 416 && response.code !in setOf(408, 429)) {
            throw CollectionTransferRejected("Audio request returned HTTP ${response.code}")
        }
        val wireLength = response.body.contentLength().takeIf { it >= 0 }
        val encoded = response.header("Content-Encoding")?.equals("identity", ignoreCase = true) == false
        if (encoded) {
            if (previous != null) return null
            throw CollectionTransferRejected("Unexpected audio content encoding")
        }
        val total = if (previous != null) {
            if (response.code >= 500 || response.code in setOf(408, 429)) throw IOException("Audio request returned HTTP ${response.code}")
            if (response.code != 206 || response.header(previous.validatorHeader) != previous.validator ||
                response.header("Content-Range") != "bytes $offset-${previous.total - 1}/${previous.total}" ||
                (wireLength != null && wireLength != previous.total - offset)
            ) return null
            previous.total
        } else {
            if (response.code != 200 || response.header("Content-Range") != null) throw IOException("Audio request returned HTTP ${response.code}")
            wireLength
        }
        val type = response.body.contentType()
        if (type?.type in setOf("text", "image") || type?.subtype in setOf("json", "xml")) {
            throw CollectionTransferRejected("Response is not audio")
        }
        if (total != null && total > maxBytes) throw CollectionTransferRejected("Track exceeds cache limit")
        if (previous == null && total != null && total > 0) {
            val etag = response.header("ETag")?.takeIf { it.startsWith('"') && it.endsWith('"') }
            val modified = response.header("Last-Modified")
            val resume = when {
                etag != null -> Resume(key, "ETag", etag, total)
                modified != null -> Resume(key, "Last-Modified", modified, total)
                else -> null
            }
            if (resume != null) writeSidecar(resume)
        }
        var bytes = offset
        FileOutputStream(raw, offset > 0).use { out ->
            response.body.byteStream().use { input ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    checkActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    bytes += count
                    if (bytes > maxBytes) throw CollectionTransferRejected("Track exceeds cache limit")
                    if (total != null && bytes > total) throw CollectionTransferRejected("Audio response exceeded its declared length")
                    out.write(buffer, 0, count)
                }
            }
            if (bytes == 0L || (total != null && bytes != total)) throw IOException("Incomplete audio file")
            out.fd.sync()
        }
        return bytes
    }

    private fun writeSidecar(resume: Resume) {
        val out = sidecar.startWrite()
        try {
            out.write(Json.encodeToString(Resume.serializer(), resume).encodeToByteArray())
            sidecar.finishWrite(out)
        } catch (error: Throwable) {
            sidecar.failWrite(out)
            throw error
        }
    }
}

internal class CollectionTransferRejected(message: String) : IOException(message)
