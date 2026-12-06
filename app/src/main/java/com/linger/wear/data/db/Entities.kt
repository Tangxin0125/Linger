package com.linger.wear.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.linger.wear.core.model.LocalAudio
import com.linger.wear.core.model.LocalKind
import com.linger.wear.core.model.LocalSource
import com.linger.wear.core.model.QualitySpec
import com.linger.wear.core.model.Song
import kotlinx.serialization.json.Json

@Entity(tableName = "songs", indices = [Index("fingerprint"), Index("starredAt")])
data class SongEntity(
    @PrimaryKey val id: String,
    val fingerprint: String,
    val title: String,
    val album: String,
    val albumId: String?,
    val artist: String,
    val artistId: String?,
    val genre: String?,
    val coverArt: String?,
    val durationMs: Long,
    val suffix: String?,
    val bitRate: Int?,
    val bitDepth: Int?,
    val samplingRate: Int?,
    val size: Long?,
    val starredAt: Long?,
    val createdAt: Long?,
    val json: String,
)

@Entity(
    tableName = "local_audio",
    primaryKeys = ["fingerprint", "kind"],
    indices = [Index("songId"), Index("kind"), Index("source"), Index("lastAccess")],
)
data class LocalAudioEntity(
    val fingerprint: String,
    val kind: String,
    val effectiveBitrate: Int,
    val lossless: Boolean,
    val format: String,
    val filePath: String,
    val size: Long,
    val lastAccess: Long,
    val source: String,
    val songId: String,
    val qualityEncoded: String,
    val completedAt: Long,
    val songJson: String? = null,
)

data class CollectionCacheFile(
    val fingerprint: String,
    val songId: String,
    val filePath: String,
    val size: Long,
    val qualityEncoded: String,
)

@Entity(tableName = "palettes")
data class PaletteEntity(
    @PrimaryKey val coverArtId: String,
    val colorsCsv: String,
)

@Entity(tableName = "play_queue")
data class QueueEntity(
    @PrimaryKey val id: Int = 1,
    val songsJson: String,
    val currentIndex: Int,
    val positionMs: Long,
    val shuffleEnabled: Boolean,
    val repeatMode: Int,
    val shuffleOrderCsv: String,
    val updatedAt: Long,
)

internal object EntityMappers {
    private val jsonFormat = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun Song.toEntity(): SongEntity = SongEntity(
        id = id,
        fingerprint = fingerprint,
        title = title,
        album = album,
        albumId = albumId,
        artist = artist,
        artistId = artistId,
        genre = genre,
        coverArt = coverArt,
        durationMs = durationMs,
        suffix = suffix,
        bitRate = bitRate,
        bitDepth = bitDepth,
        samplingRate = samplingRate,
        size = size,
        starredAt = starredAt,
        createdAt = createdAt,
        json = jsonFormat.encodeToString(Song.serializer(), this),
    )

    fun SongEntity.toSong(): Song = runCatching {
        val song = jsonFormat.decodeFromString(Song.serializer(), json)
        if (song.starredAt == starredAt) song else song.copy(starredAt = starredAt)
    }.getOrElse {
        Song(
            id = id,
            title = title,
            album = album,
            albumId = albumId,
            artist = artist,
            artistId = artistId,
            genre = genre,
            durationMs = durationMs,
            suffix = suffix,
            bitRate = bitRate,
            bitDepth = bitDepth,
            samplingRate = samplingRate,
            size = size,
            coverArt = coverArt,
            starredAt = starredAt,
            createdAt = createdAt,
        )
    }

    fun LocalAudioEntity.toModel(): LocalAudio = LocalAudio(
        fingerprint = fingerprint,
        kind = runCatching { LocalKind.valueOf(kind) }.getOrDefault(LocalKind.CACHE),
        effectiveBitrate = effectiveBitrate,
        lossless = lossless,
        format = format,
        filePath = filePath,
        size = size,
        lastAccess = lastAccess,
        source = runCatching { LocalSource.valueOf(source) }.getOrDefault(LocalSource.MANUAL),
        songId = songId,
    )

    fun LocalAudio.toEntity(quality: QualitySpec): LocalAudioEntity = LocalAudioEntity(
        fingerprint = fingerprint,
        kind = kind.name,
        effectiveBitrate = effectiveBitrate,
        lossless = lossless,
        format = format,
        filePath = filePath,
        size = size,
        lastAccess = lastAccess,
        source = source.name,
        songId = songId,
        qualityEncoded = "${quality.bitrate.name}|${quality.format.name}",
        completedAt = System.currentTimeMillis(),
    )

    fun encodeLocalSong(song: Song): String = jsonFormat.encodeToString(Song.serializer(), song)

    fun decodeLocalSong(value: String?): Song? = value?.let {
        runCatching { jsonFormat.decodeFromString(Song.serializer(), it) }.getOrNull()
    }

    fun encodeQueueEntries(entries: List<com.linger.wear.playback.PlaybackEntry>): String =
        jsonFormat.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(com.linger.wear.playback.PlaybackEntry.serializer()),
            entries,
        )

    fun decodeQueueEntries(value: String): List<com.linger.wear.playback.PlaybackEntry> = runCatching {
        jsonFormat.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(com.linger.wear.playback.PlaybackEntry.serializer()),
            value,
        )
    }.getOrElse {
        decodeQueueSongs(value).map { com.linger.wear.playback.PlaybackEntry(it) }
    }

    fun encodeQueueSongs(songs: List<Song>): String =
        jsonFormat.encodeToString(kotlinx.serialization.builtins.ListSerializer(Song.serializer()), songs)

    fun decodeQueueSongs(value: String): List<Song> = runCatching {
        jsonFormat.decodeFromString(kotlinx.serialization.builtins.ListSerializer(Song.serializer()), value)
    }.getOrDefault(emptyList())
}
