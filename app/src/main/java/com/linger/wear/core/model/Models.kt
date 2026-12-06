package com.linger.wear.core.model

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.linger.wear.R
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.text.Normalizer
import kotlin.math.roundToLong

@Immutable
@Serializable
data class Song(
    val id: String,
    val title: String,
    val album: String = "",
    val albumId: String? = null,
    val artist: String = "",
    val artistId: String? = null,
    val albumArtist: String = "",
    val genre: String? = null,
    val track: Int? = null,
    val discNumber: Int? = null,
    val year: Int? = null,
    val durationMs: Long = 0,
    val suffix: String? = null,
    val bitRate: Int? = null,
    val bitDepth: Int? = null,
    val samplingRate: Int? = null,
    val size: Long? = null,
    val coverArt: String? = null,
    val starredAt: Long? = null,
    val createdAt: Long? = null,
    val hasGeneratedTitle: Boolean = false,
) {
    val displayTrack: String
        get() {
            val disc = discNumber ?: 1
            val number = track ?: 0
            return if (disc > 1) "$disc.$number" else number.toString()
        }

    val isLossless: Boolean
        get() = suffix?.lowercase() in LOSSLESS_SUFFIXES

    val fingerprint: String by lazy {
        val durationBucket = (durationMs / 1000.0).roundToLong()
        val identity = listOf(
            normalize(title),
            normalize(artist),
            normalize(album),
            normalize(albumArtist),
            (discNumber ?: 0).toString(),
            (track ?: 0).toString(),
            durationBucket.toString(),
        ).joinToString("|")
        sha256(identity)
    }

    companion object {
        private val LOSSLESS_SUFFIXES = setOf("flac", "alac", "wav", "aiff", "aif", "dsf", "dff")
        private val NON_WORD = Regex("[\\p{Punct}\\p{IsPunctuation}\\s]+")

        fun normalize(value: String): String {
            val normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase()
            return normalized.replace(NON_WORD, "")
        }

        private fun sha256(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            return buildString(40) {
                for (i in 0 until 20) {
                    val byte = digest[i].toInt() and 0xff
                    append(HEX_DIGITS[byte ushr 4])
                    append(HEX_DIGITS[byte and 0x0f])
                }
            }
        }

        private const val HEX_DIGITS = "0123456789abcdef"
    }
}

@Immutable
@Serializable
data class Album(
    val id: String,
    val name: String,
    val artist: String = "",
    val artistId: String? = null,
    val coverArt: String? = null,
    val songCount: Int = 0,
    val year: Int? = null,
    val createdAt: Long? = null,
    val starredAt: Long? = null,
    val hasGeneratedName: Boolean = false,
)

@Immutable
@Serializable
data class Artist(
    val id: String,
    val name: String,
    val coverArt: String? = null,
    val albumCount: Int = 0,
    val hasGeneratedName: Boolean = false,
)

@Immutable
@Serializable
data class Genre(
    val name: String,
    val songCount: Int = 0,
    val albumCount: Int = 0,
)

@Immutable
@Serializable
data class Playlist(
    val id: String,
    val name: String,
    val comment: String? = null,
    val owner: String? = null,
    val songCount: Int = 0,
    val durationSeconds: Long = 0,
    val createdAt: Long? = null,
    val changedAt: Long? = null,
    val isPublic: Boolean = false,
    val coverArt: String? = null,
    val hasGeneratedName: Boolean = false,
)

@Immutable
data class AlbumDetail(
    val album: Album,
    val songs: ImmutableList<Song> = persistentListOf(),
)

@Immutable
data class ArtistDetail(
    val artist: Artist,
    val albums: ImmutableList<Album> = persistentListOf(),
    val songs: ImmutableList<Song> = persistentListOf(),
)

@Immutable
data class PlaylistDetail(
    val playlist: Playlist,
    val songs: ImmutableList<Song> = persistentListOf(),
)

enum class BitrateOption(@StringRes val titleRes: Int, val kbps: Int?) {
    B128(R.string.bitrate_128, 128),
    B256(R.string.bitrate_256, 256),
    B320(R.string.bitrate_320, 320),
    ORIGINAL(R.string.quality_original, null),
}

enum class FormatOption(@StringRes val titleRes: Int, val value: String?) {
    ORIGINAL(R.string.quality_original, null),
    MP3(R.string.format_mp3, "mp3"),
    OGG(R.string.format_ogg, "ogg"),
    OPUS(R.string.format_opus, "opus"),
}

@Immutable
@Serializable
data class QualitySpec(
    val bitrate: BitrateOption = BitrateOption.ORIGINAL,
    val format: FormatOption = FormatOption.ORIGINAL,
) {
    val isFullyOriginal: Boolean
        get() = bitrate == BitrateOption.ORIGINAL && format == FormatOption.ORIGINAL

    fun effectiveBitrate(originalBitrate: Int?, originalLossless: Boolean): Int {
        if (originalLossless && bitrate == BitrateOption.ORIGINAL && format == FormatOption.ORIGINAL) {
            return Int.MAX_VALUE
        }
        val source = originalBitrate ?: return bitrate.kbps ?: 0
        return bitrate.kbps?.let { minOf(it, source) } ?: source
    }

    fun asStreaming(): QualitySpec =
        if (bitrate == BitrateOption.ORIGINAL) copy(format = FormatOption.ORIGINAL)
        else copy(format = FormatOption.MP3)

    fun asDownload(): QualitySpec =
        if (bitrate == BitrateOption.ORIGINAL) copy(format = FormatOption.ORIGINAL)
        else copy(format = if (format == FormatOption.ORIGINAL) FormatOption.MP3 else format)
}

enum class LocalKind { DOWNLOAD, CACHE }

enum class LocalSource { MANUAL, STREAM }

@Immutable
data class LocalAudio(
    val fingerprint: String,
    val kind: LocalKind,
    val effectiveBitrate: Int,
    val lossless: Boolean,
    val format: String,
    val filePath: String,
    val size: Long,
    val lastAccess: Long,
    val source: LocalSource,
    val songId: String,
)

enum class PlayMode {
    SHUFFLE,
    SEQUENTIAL,
    REPEAT_ONE,
}

enum class AuthFailureReason { CREDENTIALS_UNAVAILABLE, INVALID_CREDENTIALS }

@Immutable
sealed interface ConnectionState {
    data object Checking : ConnectionState
    data object NotConfigured : ConnectionState
    data object Offline : ConnectionState
    data class AuthFailed(val reason: AuthFailureReason) : ConnectionState
    data class Online(
        val baseUrl: String,
        val usingBackup: Boolean,
        val latencyMs: Long,
        val isAdmin: Boolean,
        val serverVersion: String? = null,
    ) : ConnectionState
}

@Immutable
data class LibraryStats(
    val songs: Int = 0,
    val albums: Int = 0,
    val artists: Int = 0,
    val genres: Int = 0,
)

@Immutable
data class ScanStatus(
    val scanning: Boolean = false,
    val count: Int = 0,
    val folderCount: Int = 0,
    val lastScan: Long? = null,
)
