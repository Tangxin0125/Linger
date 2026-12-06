package com.linger.wear.data.storage

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import kotlin.math.roundToInt

data class AudioMetadata(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val genre: String? = null,
    val track: Int? = null,
    val discNumber: Int? = null,
    val year: Int? = null,
    val bitRate: Int? = null,
    val bitDepth: Int? = null,
    val samplingRate: Int? = null,
    val channels: Int? = null,
    val format: String? = null,
    val mimeType: String? = null,
    val durationMs: Long? = null,
    val sizeBytes: Long? = null,
)

object AudioMetadataReader {
    private data class Version(val path: String, val size: Long, val modified: Long, val generation: Long)
    internal data class Cover(val bytes: ByteArray, val digest: String)
    private data class CachedCover(val cover: Cover?)
    private val details = LruCache<Pair<Version, Boolean>, AudioMetadata>(32)
    private val covers = object : LruCache<Version, CachedCover>(2 * 1024 * 1024) {
        override fun sizeOf(key: Version, value: CachedCover) = (value.cover?.bytes?.size ?: 0) + 512
    }

    suspend fun read(context: Context, filePath: String, savedFile: Boolean): AudioMetadata? = withContext(Dispatchers.IO) {
        val version = version(context, filePath)
        val cacheKey = version?.let { it to savedFile }
        cacheKey?.let { details.get(it) }?.let { return@withContext it }
        val track = audioTrack(context, filePath) ?: return@withContext null
        val result = runCatching {
            withRetriever(context, filePath) { tags ->
                fun value(id: Int) = tags.extractMetadata(id)?.takeIf { it.isNotBlank() }
                fun number(id: Int) = value(id)?.substringBefore('/')?.trim()?.toIntOrNull()
                val mime = track.getString(MediaFormat.KEY_MIME)
                val format = formatFor(mime, value(MediaMetadataRetriever.METADATA_KEY_MIMETYPE), filePath)
                val durationUs = track.longOrNull(MediaFormat.KEY_DURATION)?.takeIf { it > 0 }
                    ?: value(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }?.times(1000)
                val reportedDepth = if (!savedFile || mime == "audio/alac") {
                    track.intOrNull("bits-per-sample")?.takeIf { it > 0 }
                        ?: value(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull()?.takeIf { it > 0 }
                } else null
                val size = version?.size?.takeIf { it > 0 }
                val fileStats = if (savedFile || (reportedDepth == null && (format == "flac" || format == "wav"))) {
                    LocalAudioFileStats.read(context, filePath, format, size)
                } else null
                val localDurationUs = fileStats?.durationUs ?: durationUs
                val bitrateKbps = if (savedFile) {
                    val bytes = fileStats?.audioBytes ?: size
                    fileStats?.bitRateBps?.div(1000.0)
                        ?: if (bytes != null && localDurationUs != null) bytes * 8000.0 / localDurationUs else null
                } else {
                    (track.intOrNull(MediaFormat.KEY_BIT_RATE)?.takeIf { it > 0 }
                        ?: value(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()?.takeIf { it > 0 })?.div(1000.0)
                }
                val bitDepth = if (savedFile) fileStats?.bitDepth ?: reportedDepth else reportedDepth ?: fileStats?.bitDepth
                AudioMetadata(
                    title = value(MediaMetadataRetriever.METADATA_KEY_TITLE),
                    artist = value(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                    album = value(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                    albumArtist = value(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                    genre = value(MediaMetadataRetriever.METADATA_KEY_GENRE),
                    track = number(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER),
                    discNumber = number(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER),
                    year = number(MediaMetadataRetriever.METADATA_KEY_YEAR)
                        ?: value(MediaMetadataRetriever.METADATA_KEY_DATE)?.take(4)?.toIntOrNull(),
                    bitRate = bitrateKbps?.roundToInt(),
                    bitDepth = bitDepth,
                    samplingRate = track.intOrNull(MediaFormat.KEY_SAMPLE_RATE),
                    channels = track.intOrNull(MediaFormat.KEY_CHANNEL_COUNT),
                    format = format,
                    mimeType = mime,
                    durationMs = localDurationUs?.div(1000),
                    sizeBytes = size,
                )
            }
        }.getOrNull() ?: return@withContext null
        if (cacheKey != null) details.put(cacheKey, result)
        result
    }

    internal suspend fun artwork(context: Context, filePath: String): Cover? = withContext(Dispatchers.IO) {
        val version = version(context, filePath)
        version?.let { covers.get(it) }?.let { return@withContext it.cover }
        val result = runCatching { withRetriever(context, filePath) { it.embeddedPicture } }
        val cover = result.getOrNull()?.let { bytes ->
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            Cover(bytes, java.util.HexFormat.of().formatHex(digest))
        }
        if (version != null && result.isSuccess) covers.put(version, CachedCover(cover))
        cover
    }

    internal fun audioTrack(context: Context, filePath: String): MediaFormat? = runCatching {
        val extractor = MediaExtractor()
        try {
            val uri = Uri.parse(filePath)
            if (uri.scheme == "content") extractor.setDataSource(context, uri, null)
            else extractor.setDataSource(uri.filePath(filePath))
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") != true) continue
                extractor.selectTrack(index)
                if (extractor.sampleSize > 0) return@runCatching format
                extractor.unselectTrack(index)
            }
            null
        } finally {
            extractor.release()
        }
    }.getOrNull()

    internal fun formatFor(mime: String?, container: String?, path: String): String? = when (mime) {
        "audio/mpeg" -> "mp3"
        "audio/flac" -> "flac"
        "audio/opus" -> "opus"
        "audio/vorbis" -> "ogg"
        "audio/mp4a-latm", "audio/alac" -> if (container == "audio/aac" || path.endsWith(".aac")) "aac" else "m4a"
        "audio/wav", "audio/x-wav" -> "wav"
        "audio/raw" -> if (container in setOf("audio/wav", "audio/x-wav") || path.endsWith(".wav")) "wav" else null
        "audio/amr-nb", "audio/amr-wb", "audio/3gpp" -> "amr"
        else -> null
    }

    private inline fun <T> withRetriever(context: Context, path: String, block: (MediaMetadataRetriever) -> T): T {
        val retriever = MediaMetadataRetriever()
        try {
            val uri = Uri.parse(path)
            if (uri.scheme == "content") retriever.setDataSource(context, uri)
            else retriever.setDataSource(uri.filePath(path))
            return block(retriever)
        } finally {
            retriever.release()
        }
    }

    private fun version(context: Context, path: String): Version? = runCatching {
        val uri = Uri.parse(path)
        if (uri.scheme == "content") {
            val projection = arrayOf(MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.GENERATION_MODIFIED)
            context.contentResolver.query(uri, projection, null, null, null)?.use {
                if (it.moveToFirst()) Version(path, it.getLong(0), it.getLong(1), it.getLong(2)) else null
            }
        } else {
            val file = File(uri.filePath(path))
            if (file.isFile) Version(path, file.length(), file.lastModified(), 0) else null
        }
    }.getOrNull()

    private fun Uri.filePath(fallback: String) = if (scheme == "file") path ?: fallback else fallback
    private fun MediaFormat.intOrNull(key: String) = runCatching { getInteger(key) }.getOrNull()
    private fun MediaFormat.longOrNull(key: String) = runCatching { getLong(key) }.getOrNull()
}
