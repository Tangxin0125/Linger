package com.linger.wear.data.network

import com.linger.wear.core.model.Album
import com.linger.wear.core.model.AlbumDetail
import com.linger.wear.core.model.Artist
import com.linger.wear.core.model.ArtistDetail
import com.linger.wear.core.model.BitrateOption
import com.linger.wear.core.model.FormatOption
import com.linger.wear.core.model.Playlist
import com.linger.wear.core.model.PlaylistDetail
import com.linger.wear.core.model.QualitySpec
import com.linger.wear.core.model.ScanStatus
import com.linger.wear.core.model.Song
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.encodeUtf8
import java.security.SecureRandom

class SubsonicClient(
    val baseUrl: String,
    private val client: OkHttpClient,
    private val username: String,
    private val password: String,
    private val probeClient: OkHttpClient = client,
) {
    private val mutationClient by lazy {
        client.newBuilder().retryOnConnectionFailure(false).followRedirects(false).build()
    }
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun ping(): String? = withContext(Dispatchers.IO) {
        val body = getJson("ping", http = probeClient)
        body.string("version")
    }

    suspend fun isAdmin(): Boolean = withContext(Dispatchers.IO) {
        val body = getJson("getUser", "username" to username, http = probeClient)
        val user = body.objectAt("user") ?: return@withContext false
        user.bool("adminRole", "admin") == true
    }

    suspend fun getStarredSongs(): List<Song> = withContext(Dispatchers.IO) {
        val body = getJson("getStarred2")
        val starred = body["starred2"]?.jsonObject ?: return@withContext emptyList()
        starred["song"]?.jsonArray?.mapNotNull { songFromJson(it.jsonObject) }.orEmpty()
    }

    suspend fun getPlaylists(): List<Playlist> = withContext(Dispatchers.IO) {
        val body = getJson("getPlaylists")
        val root = body["playlists"]?.jsonObject ?: return@withContext emptyList()
        root["playlist"]?.jsonArray?.mapNotNull { playlistFromJson(it.jsonObject) }.orEmpty()
    }

    suspend fun getPlaylist(id: String): PlaylistDetail? = withContext(Dispatchers.IO) {
        val body = getJson("getPlaylist", "id" to id)
        val root = body["playlist"]?.jsonObject ?: return@withContext null
        val playlist = playlistFromJson(root) ?: return@withContext null
        val entries = (root["entry"] ?: root["song"])?.jsonArray.orEmpty()
        val songs = entries.mapNotNull { songFromJson(it.jsonObject) }
        PlaylistDetail(playlist, songs.toPersistentList())
    }

    suspend fun getAlbum(id: String): AlbumDetail? = withContext(Dispatchers.IO) {
        val body = getJson("getAlbum", "id" to id)
        val root = body["album"]?.jsonObject ?: return@withContext null
        val album = albumFromJson(root) ?: return@withContext null
        val songs = root["song"]?.jsonArray?.mapNotNull { songFromJson(it.jsonObject) }.orEmpty()
        AlbumDetail(
            album = album,
            songs = songs.sortedWith(compareBy<Song> { it.discNumber ?: 1 }.thenBy { it.track ?: 0 }).toPersistentList(),
        )
    }

    suspend fun getArtist(id: String): ArtistDetail? = withContext(Dispatchers.IO) {
        val body = getJson("getArtist", "id" to id)
        val root = body["artist"]?.jsonObject ?: return@withContext null
        val artist = artistFromJson(root) ?: return@withContext null
        val albums = root["album"]?.jsonArray?.mapNotNull { albumFromJson(it.jsonObject) }.orEmpty()
        ArtistDetail(
            artist = artist,
            albums = albums.toPersistentList(),
        )
    }

    suspend fun search3(query: String, count: Int = 40): SearchResults =
        withContext(Dispatchers.IO) {
            val body = getJson(
                "search3",
                "query" to query,
                "songCount" to count.toString(),
                "albumCount" to count.toString(),
                "artistCount" to count.toString(),
            )
            val root = body["searchResult3"]?.jsonObject
                ?: return@withContext SearchResults()
            SearchResults(
                songs = root["song"]?.jsonArray
                    ?.mapNotNull { songFromJson(it.jsonObject) }.orEmpty(),
                albums = root["album"]?.jsonArray
                    ?.mapNotNull { albumFromJson(it.jsonObject) }.orEmpty(),
                artists = root["artist"]?.jsonArray
                    ?.mapNotNull { artistFromJson(it.jsonObject) }.orEmpty(),
            )
        }

    suspend fun getSongsByGenre(genre: String, count: Int = 500, offset: Int = 0): List<Song> =
        withContext(Dispatchers.IO) {
            val body = getJson(
                "getSongsByGenre",
                "genre" to genre,
                "count" to count.toString(),
                "offset" to offset.toString(),
            )
            val root = body["songsByGenre"]?.jsonObject ?: return@withContext emptyList()
            root["song"]?.jsonArray?.mapNotNull { songFromJson(it.jsonObject) }.orEmpty()
        }

    suspend fun star(songId: String, starred: Boolean) = withContext(Dispatchers.IO) {
        getJson(if (starred) "star" else "unstar", "id" to songId, http = mutationClient)
    }

    suspend fun scrobble(songId: String, submission: Boolean, timeMs: Long = System.currentTimeMillis()) =
        withContext(Dispatchers.IO) {
            getJson(
                "scrobble",
                "id" to songId,
                "submission" to submission.toString(),
                "time" to timeMs.toString(),
                http = mutationClient,
            )
        }

    suspend fun startScan(fullScan: Boolean): ScanStatus = withContext(Dispatchers.IO) {
        val body = getJson("startScan", "fullScan" to fullScan.toString(), http = mutationClient)
        parseScan(body["scanStatus"]?.jsonObject)
    }

    suspend fun getScanStatus(): ScanStatus = withContext(Dispatchers.IO) {
        val body = getJson("getScanStatus")
        parseScan(body["scanStatus"]?.jsonObject)
    }

    private fun parseScan(obj: JsonObject?): ScanStatus {
        if (obj == null) return ScanStatus()
        return ScanStatus(
            scanning = obj.bool("scanning") == true,
            count = obj.int("count") ?: 0,
            folderCount = obj.int("folderCount") ?: 0,
            lastScan = obj.epochMs("lastScan"),
        )
    }

    fun coverArtUrl(coverArtId: String, size: Int?): String {
        val builder = apiUrl("getCoverArt", "id" to coverArtId)
        if (size != null) builder.addQueryParameter("size", size.toString())
        return builder.build().toString()
    }

    fun streamUrl(songId: String, quality: QualitySpec): String {
        val builder = apiUrl("stream", "id" to songId)
        applyQuality(builder, quality, stream = true)
        if (!quality.isFullyOriginal) builder.addQueryParameter("estimateContentLength", "true")
        return builder.build().toString()
    }

    suspend fun getSong(songId: String): Song? = withContext(Dispatchers.IO) {
        getJson("getSong", "id" to songId).objectAt("song")?.let { songFromJson(it) }
    }

    fun downloadUrl(songId: String, quality: QualitySpec): String {
        if (quality.isFullyOriginal) {
            return apiUrl("download", "id" to songId).build().toString()
        }
        val builder = apiUrl("stream", "id" to songId)
        applyQuality(builder, quality, stream = true)
        return builder.build().toString()
    }

    fun expectedExtension(quality: QualitySpec, sourceSuffix: String?): String {
        quality.format.value?.let { return it }
        return sourceSuffix?.lowercase()?.takeIf { it.isNotBlank() } ?: "bin"
    }

    private fun applyQuality(builder: HttpUrl.Builder, quality: QualitySpec, stream: Boolean) {
        when {
            quality.bitrate == BitrateOption.ORIGINAL && quality.format == FormatOption.ORIGINAL -> {
                if (stream) builder.addQueryParameter("format", "raw")
            }
            quality.format == FormatOption.ORIGINAL -> {
                builder.addQueryParameter("maxBitRate", quality.bitrate.kbps.toString())
            }
            else -> {
                builder.addQueryParameter("format", quality.format.value)
                quality.bitrate.kbps?.let { builder.addQueryParameter("maxBitRate", it.toString()) }
            }
        }
    }

    private suspend fun getJson(
        endpoint: String,
        vararg params: Pair<String, String>,
        http: OkHttpClient = client,
    ): JsonObject {
        val url = apiUrl(endpoint, *params).build()
        val request = Request.Builder().url(url).get().build()
        val parsed = http.readResponse(request) {
            if (!it.isSuccessful) {
                val auth = it.code == 401 || it.code == 403
                throw ApiException(
                    if (auth) "Authentication failed" else "HTTP ${it.code}",
                    authFailure = auth,
                    httpStatus = it.code,
                )
            }
            try {
                it.body.readJson(json).jsonObject
            } catch (error: IllegalArgumentException) {
                throw ApiException("Unable to parse the server response", cause = error)
            }
        }
        val body = parsed.subsonicBody() ?: parsed
        if (body.isFailed()) {
            val authError = body.isAuthError()
            throw ApiException(
                if (authError) "Authentication failed" else "Subsonic request failed (code ${body.errorCode()})",
                authFailure = authError,
                serverMessage = body.serverErrorMessage(),
            )
        }
        if (body.string("status")?.equals("ok", ignoreCase = true) != true) {
            throw ApiException("Invalid Subsonic response")
        }
        return body
    }

    private fun apiUrl(endpoint: String, vararg params: Pair<String, String>): HttpUrl.Builder {
        val salt = buildString {
            repeat(10) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
        }
        val token = md5(password + salt)
        val builder = "$baseUrl/rest/$endpoint.view".toHttpUrl().newBuilder()
            .addQueryParameter("u", username)
            .addQueryParameter("t", token)
            .addQueryParameter("s", salt)
            .addQueryParameter("v", "1.16.1")
            .addQueryParameter("c", "Linger")
            .addQueryParameter("f", "json")
        params.forEach { (key, value) -> builder.addQueryParameter(key, value) }
        return builder
    }

    private fun md5(value: String): String = value.encodeUtf8().md5().hex()

    private companion object {
        val random = SecureRandom()
        const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
    }
}
