package com.linger.wear.data.network

import android.content.Context
import com.linger.wear.R
import com.linger.wear.core.i18n.lingerString
import com.linger.wear.core.model.Album
import com.linger.wear.core.model.Artist
import com.linger.wear.core.model.Genre
import com.linger.wear.core.model.Playlist
import com.linger.wear.core.model.Song
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.time.Instant

internal fun JsonObject.string(vararg names: String): String? {
    for (name in names) {
        val value = this[name] as? JsonPrimitive ?: continue
        if (value.isString) return value.contentOrNull
        return value.contentOrNull
    }
    return null
}

internal fun JsonObject.int(vararg names: String): Int? {
    for (name in names) {
        val value = this[name] as? JsonPrimitive ?: continue
        value.intOrNull?.let { return it }
        value.contentOrNull?.toIntOrNull()?.let { return it }
    }
    return null
}

internal fun JsonObject.long(vararg names: String): Long? {
    for (name in names) {
        val value = this[name] as? JsonPrimitive ?: continue
        value.longOrNull?.let { return it }
        val text = value.contentOrNull ?: continue
        text.toLongOrNull()?.let { return it }
        text.toDoubleOrNull()?.let { return it.toLong() }
    }
    return null
}

internal fun JsonObject.bool(vararg names: String): Boolean? {
    for (name in names) {
        val value = this[name] as? JsonPrimitive ?: continue
        value.booleanOrNull?.let { return it }
        value.contentOrNull?.toBooleanStrictOrNull()?.let { return it }
    }
    return null
}

internal fun JsonObject.epochMs(vararg names: String): Long? {
    for (name in names) {
        val value = this[name] as? JsonPrimitive ?: continue
        val text = value.contentOrNull ?: continue
        if (text.isBlank()) continue
        text.toLongOrNull()?.let { return it }
        runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()?.let { return it }
        runCatching { java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli() }
            .getOrNull()?.let { return it }
        runCatching { java.time.LocalDateTime.parse(text).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }
            .getOrNull()?.let { return it }
    }
    return null
}

internal fun Context.localizedSongTitle(song: Song): String =
    if (song.hasGeneratedTitle || song.title.isBlank()) lingerString(R.string.backend_unknown_song) else song.title

internal fun songFromJson(obj: JsonObject): Song? {
    val id = obj.string("mediaFileId", "media_file_id", "id") ?: return null
    val durationSeconds = obj.long("duration", "durationSeconds", "duration_seconds") ?: 0L
    val starredAt = obj.epochMs("starredAt", "starred_at", "starred")
        ?: if (obj.bool("starred") == true) 1L else null
    val title = obj.string("title", "name")
    return Song(
        id = id,
        title = title ?: "未知歌曲",
        hasGeneratedTitle = title == null,
        album = obj.string("album", "albumName").orEmpty(),
        albumId = obj.string("albumId", "album_id"),
        artist = obj.string("artist", "artistName").orEmpty(),
        artistId = obj.string("artistId", "artist_id"),
        albumArtist = obj.string("albumArtist", "album_artist").orEmpty(),
        genre = obj.string("genre"),
        track = obj.int("track", "trackNumber", "track_number"),
        discNumber = obj.int("discNumber", "disc_number"),
        year = obj.int("year"),
        durationMs = obj.long("durationMs", "duration_ms") ?: (durationSeconds * 1000L),
        suffix = obj.string("suffix"),
        bitRate = obj.int("bitRate", "bit_rate", "bitrate"),
        bitDepth = obj.int("bitDepth", "bit_depth"),
        samplingRate = obj.int("samplingRate", "sampling_rate"),
        size = obj.long("size"),
        coverArt = obj.string("coverArt", "cover_art", "coverArtId"),
        starredAt = starredAt,
        createdAt = obj.epochMs("createdAt", "created_at", "created", "createdAtMs"),
    )
}

internal fun albumFromJson(obj: JsonObject): Album? {
    val id = obj.string("id") ?: return null
    val name = obj.string("name", "title", "album")
    return Album(
        id = id,
        name = name ?: "未知专辑",
        hasGeneratedName = name == null,
        artist = obj.string("artist", "artistName").orEmpty(),
        artistId = obj.string("artistId", "artist_id"),
        coverArt = obj.string("coverArt", "coverArtId", "cover_art") ?: id,
        songCount = obj.int("songCount", "song_count") ?: 0,
        year = obj.int("year", "maxYear"),
        createdAt = obj.epochMs("createdAt", "created_at", "created"),
        starredAt = obj.epochMs("starredAt", "starred_at"),
    )
}

internal fun artistFromJson(obj: JsonObject): Artist? {
    val id = obj.string("id") ?: return null
    val name = obj.string("name", "artist")
    return Artist(
        id = id,
        name = name ?: "未知艺人",
        hasGeneratedName = name == null,
        coverArt = obj.string("coverArt", "coverArtId", "cover_art"),
        albumCount = obj.int("albumCount", "album_count") ?: 0,
    )
}

internal fun genreFromJson(obj: JsonObject): Genre? {
    val name = obj.string("name", "genre", "value") ?: return null
    return Genre(
        name = name,
        songCount = obj.int("songCount", "song_count") ?: 0,
        albumCount = obj.int("albumCount", "album_count") ?: 0,
    )
}

internal fun playlistFromJson(obj: JsonObject): Playlist? {
    val id = obj.string("id") ?: return null
    val name = obj.string("name", "title")
    return Playlist(
        id = id,
        name = name ?: "播放清单",
        hasGeneratedName = name == null,
        comment = obj.string("comment"),
        owner = obj.string("owner"),
        songCount = obj.int("songCount", "song_count") ?: 0,
        durationSeconds = obj.long("duration") ?: 0,
        createdAt = obj.epochMs("createdAt", "created_at", "created"),
        changedAt = obj.epochMs("changedAt", "changed_at", "changed"),
        isPublic = obj.bool("public") ?: false,
        coverArt = obj.string("coverArt", "cover_art"),
    )
}

internal fun JsonObject.arrayAt(vararg keys: String): List<JsonObject> {
    var current: JsonObject = this
    for (key in keys) {
        current = current[key]?.jsonObject ?: return emptyList()
    }
    return runCatching { current.jsonArray.map { it.jsonObject } }.getOrDefault(emptyList())
}

internal fun JsonObject.objectAt(vararg keys: String): JsonObject? {
    var current: JsonObject = this
    for (key in keys) {
        current = current[key]?.jsonObject ?: return null
    }
    return current
}

internal fun JsonObject.subsonicBody(): JsonObject? =
    this["subsonic-response"]?.jsonObject ?: this["subsonicResponse"]?.jsonObject

internal fun JsonObject.isFailed(): Boolean =
    string("status")?.equals("failed", ignoreCase = true) == true

internal fun JsonObject.serverErrorMessage(): String? =
    objectAt("error")?.string("message")

internal fun JsonObject.errorCode(): Int? = objectAt("error")?.int("code")

internal fun JsonObject.isAuthError(): Boolean =
    errorCode() in setOf(40, 41, 42, 43, 44)

internal fun JsonObject.nativeItems(): List<JsonObject> {
    return when {
        this["items"] != null -> runCatching { this["items"]!!.jsonArray.map { it.jsonObject } }
            .getOrDefault(emptyList())
        else -> runCatching { jsonArray.map { it.jsonObject } }.getOrDefault(emptyList())
    }
}
