package com.linger.wear.playback

import android.content.Context
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.linger.wear.core.model.QualityCodec
import com.linger.wear.core.model.QualitySpec
import com.linger.wear.core.model.Song
import com.linger.wear.data.network.MusicApi
import com.linger.wear.data.network.localizedSongTitle
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
enum class PlaybackOrigin { ONLINE, CACHED, SAVED }

@Serializable
data class PlaybackEntry(
    val song: Song,
    val origin: PlaybackOrigin = PlaybackOrigin.ONLINE,
    val localUri: String? = null,
    val qualityEncoded: String? = null,
    val queuedNext: Boolean = false,
    val fromSavedSongsPage: Boolean = origin == PlaybackOrigin.SAVED,
)

object PlaybackMediaItems {
    private const val EXTRA_ENTRY = "linger.entry"
    private const val EXTRA_TOKEN = "linger.token"
    private const val EXTRA_NETWORK_ONLY = "linger.networkOnly"
    private const val EXTRA_QUEUED_NEXT = "linger.queuedNext"
    private const val EXTRA_URI = "linger.playbackUri"
    private const val EXTRA_SAVED = "linger.saved"
    private val json = Json { ignoreUnknownKeys = true }

    private object EncodedQueueEntry

    fun build(context: Context, entries: List<PlaybackEntry>, quality: QualitySpec, api: MusicApi): List<MediaItem> =
        entries.map { entry ->
            build(context, entry.copy(qualityEncoded = entry.qualityEncoded ?: QualityCodec.encode(quality)), api)
        }

    fun build(
        context: Context,
        entry: PlaybackEntry,
        api: MusicApi,
        itemToken: String = UUID.randomUUID().toString(),
        networkOnly: Boolean = false,
    ): MediaItem {
        val song = entry.song
        val saved = entry.origin == PlaybackOrigin.SAVED
        val artwork = if (saved) null else (song.coverArt ?: song.albumId)?.let { id ->
            runCatching { android.net.Uri.parse(api.coverUrlNow(id, 500)) }.getOrNull()
        }
        val uri = if (saved) {
            entry.localUri?.let(PlaybackLocalIndex::localUri)
                ?: android.net.Uri.parse("linger://missing-saved")
        } else {
            PlaybackCommands.streamUri(song.fingerprint, song.id, entry.qualityEncoded.orEmpty(),
                song.bitRate, song.isLossless, entry.origin, itemToken, networkOnly)
        }
        val extras = Bundle().apply {
            putString(EXTRA_ENTRY, json.encodeToString(PlaybackEntry.serializer(), entry))
            putString(EXTRA_TOKEN, itemToken)
            putBoolean(EXTRA_NETWORK_ONLY, networkOnly)
            putBoolean(EXTRA_QUEUED_NEXT, entry.queuedNext)
            putString(EXTRA_URI, uri.toString())
            putBoolean(EXTRA_SAVED, saved)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(context.localizedSongTitle(song))
            .setArtist(song.artist)
            .setAlbumTitle(song.album)
            .setAlbumArtist(song.albumArtist)
            .setTrackNumber(song.track)
            .setDiscNumber(song.discNumber)
            .setIsPlayable(true)
            .setDurationMs(song.durationMs.coerceAtLeast(0L))
            .setArtworkUri(artwork)
            .setExtras(extras)
            .build()
        return MediaItem.Builder()
            .setMediaId(song.id)
            .setUri(uri)
            .setTag(EncodedQueueEntry)
            .setMediaMetadata(metadata)
            .build()
    }

    fun encodedEntry(item: MediaItem): PlaybackEntry? = entryJson(item)?.let { encoded ->
        runCatching { json.decodeFromString(PlaybackEntry.serializer(), encoded) }.getOrNull()
    }

    internal fun entryJson(item: MediaItem): String? = item.mediaMetadata.extras?.getString(EXTRA_ENTRY)

    internal fun queueEntryJson(item: MediaItem): String =
        entryJson(item)?.takeIf { item.localConfiguration?.tag === EncodedQueueEntry }
            ?: json.encodeToString(PlaybackEntry.serializer(), toEntry(item))

    fun toEntry(item: MediaItem): PlaybackEntry = encodedEntry(item) ?: PlaybackEntry(
        Song(
            id = item.mediaId,
            title = item.mediaMetadata.title?.toString().orEmpty(),
            artist = item.mediaMetadata.artist?.toString().orEmpty(),
            album = item.mediaMetadata.albumTitle?.toString().orEmpty(),
            durationMs = item.mediaMetadata.durationMs ?: 0L,
        )
    )

    fun restoreLocalConfiguration(item: MediaItem): MediaItem? {
        val uri = item.mediaMetadata.extras?.getString(EXTRA_URI) ?: return null
        val configuration = item.localConfiguration
        if (configuration?.tag != null) return item
        return item.buildUpon().apply {
            if (configuration == null) setUri(uri)
            setTag(EncodedQueueEntry)
        }.build()
    }

    fun isSaved(item: MediaItem): Boolean = item.mediaMetadata.extras?.let { extras ->
        if (extras.containsKey(EXTRA_SAVED)) extras.getBoolean(EXTRA_SAVED)
        else encodedEntry(item)?.origin == PlaybackOrigin.SAVED
    } ?: false

    fun toSong(item: MediaItem): Song = toEntry(item).song
    fun token(item: MediaItem?): String? = item?.mediaMetadata?.extras?.getString(EXTRA_TOKEN)
    fun networkOnly(item: MediaItem): Boolean = item.mediaMetadata.extras?.getBoolean(EXTRA_NETWORK_ONLY) == true
    fun queuedNext(item: MediaItem): Boolean = item.mediaMetadata.extras?.getBoolean(EXTRA_QUEUED_NEXT) == true
}
