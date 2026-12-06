package com.linger.wear.data.network

import com.linger.wear.core.model.Album
import com.linger.wear.core.model.AlbumDetail
import com.linger.wear.core.model.Artist
import com.linger.wear.core.model.ArtistDetail
import com.linger.wear.core.model.Genre
import com.linger.wear.core.model.LibraryStats
import com.linger.wear.core.model.Playlist
import com.linger.wear.core.model.PlaylistDetail
import com.linger.wear.core.model.QualitySpec
import com.linger.wear.core.model.ScanStatus
import com.linger.wear.core.model.Song
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.EOFException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.UnknownHostException

data class ActiveSession(
    val baseUrl: String,
    val usingBackup: Boolean,
    val latencyMs: Long,
    val isAdmin: Boolean,
    val version: String?,
    val subsonic: SubsonicClient,
    val native: NavidromeNativeClient,
    val artworkServerId: String = baseUrl,
    internal val credentialId: String = "",
)

data class PagedItems<T>(val items: List<T>, val total: Int?)

data class SearchResults(
    val songs: List<Song> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
)

class MusicApi {
    private val _activeSession = MutableStateFlow<ActiveSession?>(null)
    val activeSession: StateFlow<ActiveSession?> = _activeSession.asStateFlow()

    @Volatile private var lastArtworkServerId: String? = null
    val artworkServerId: String? get() = session?.artworkServerId ?: lastArtworkServerId

    @Volatile internal var onTransportFailure: ((ActiveSession) -> Unit)? = null

    var session: ActiveSession?
        get() = _activeSession.value
        @Synchronized set(value) {
            if (value != null) lastArtworkServerId = value.artworkServerId
            _activeSession.value = value
        }

    @Synchronized
    fun forgetArtworkServer() {
        lastArtworkServerId = null
    }

    val isOnline: Boolean get() = session != null

    internal fun requireSession(): ActiveSession = session ?: throw OfflineException()

    internal fun checkSession(expected: ActiveSession) {
        if (session !== expected) throw CancellationException("Server session changed")
    }

    private fun checkAccount(expected: ActiveSession) {
        val current = session
        if (current?.artworkServerId != expected.artworkServerId || current.credentialId != expected.credentialId) {
            throw CancellationException("Server account changed")
        }
    }

    internal fun reportTransportFailure(expected: ActiveSession, error: Exception) {
        if (session !== expected || error is CancellationException) return
        val endpointFailure = generateSequence<Throwable>(error) { it.cause }.take(8).any {
            it is SocketException || it is UnknownHostException || it is InterruptedIOException || it is EOFException ||
                (it is ApiException && (it.authFailure || isEndpointHttpFailure(it.httpStatus)))
        }
        if (endpointFailure) onTransportFailure?.invoke(expected)
    }

    internal fun reportHttpFailure(expected: ActiveSession, status: Int) {
        if (session === expected && isEndpointHttpFailure(status)) onTransportFailure?.invoke(expected)
    }

    private fun isEndpointHttpFailure(status: Int?): Boolean =
        status == 401 || status == 403 || status == 502 || status == 503 || status == 504

    private suspend fun <T> request(expected: ActiveSession, block: suspend ActiveSession.() -> T): T =
        withContext(Dispatchers.IO) {
            checkAccount(expected)
            val result = try {
                expected.block()
            } catch (error: Exception) {
                reportTransportFailure(expected, error)
                throw error
            }
            checkAccount(expected)
            result
        }

    suspend fun songsPage(
        start: Int,
        end: Int,
        sort: String,
        order: String = "ASC",
        filters: Map<String, String> = emptyMap(),
        expectedSession: ActiveSession = requireSession(),
    ): PagedItems<Song> = request(expectedSession) {
        val page = native.page("song", start, end, sort, order, filters)
        PagedItems(page.items.mapNotNull(::songFromJson), page.total)
    }

    suspend fun albumsPage(
        start: Int,
        end: Int,
        sort: String = "name",
        order: String = "ASC",
        filters: Map<String, String> = emptyMap(),
    ): PagedItems<Album> = request(requireSession()) {
        val page = native.page("album", start, end, sort, order, filters)
        PagedItems(page.items.mapNotNull(::albumFromJson), page.total)
    }

    suspend fun artistsPage(start: Int, end: Int, sort: String = "name", order: String = "ASC"): PagedItems<Artist> =
        request(requireSession()) {
            val page = native.page("artist", start, end, sort, order)
            PagedItems(page.items.mapNotNull(::artistFromJson), page.total)
        }

    suspend fun genresPage(start: Int, end: Int, sort: String = "name", order: String = "ASC"): PagedItems<Genre> =
        request(requireSession()) {
            val page = native.page("genre", start, end, sort, order)
            PagedItems(page.items.mapNotNull(::genreFromJson), page.total)
        }

    suspend fun search(query: String, expectedSession: ActiveSession = requireSession()): SearchResults =
        request(expectedSession) {
            checkSession(expectedSession)
            subsonic.search3(query).also { checkSession(expectedSession) }
        }

    suspend fun favorites(expectedSession: ActiveSession = requireSession()): List<Song> =
        request(expectedSession) { subsonic.getStarredSongs() }

    suspend fun playlists(expectedSession: ActiveSession = requireSession()): List<Playlist> =
        request(expectedSession) { subsonic.getPlaylists() }

    suspend fun playlist(id: String, expectedSession: ActiveSession = requireSession()): PlaylistDetail? =
        request(expectedSession) { subsonic.getPlaylist(id) }

    suspend fun nativePlaylistSongs(id: String, expectedSession: ActiveSession = requireSession()): List<Song> =
        request(expectedSession) { native.playlistTracks(id).mapNotNull(::songFromJson) }

    suspend fun nativePlaylists(ids: Set<String>, expectedSession: ActiveSession = requireSession()): List<Playlist> =
        request(expectedSession) {
            val found = mutableListOf<Playlist>()
            val remaining = ids.toMutableSet()
            val seen = HashSet<String>()
            var start = 0
            while (remaining.isNotEmpty()) {
                checkAccount(expectedSession)
                val page = native.page("playlist", start, start + PAGE_SIZE, "id")
                var advanced = false
                for (row in page.items) {
                    val playlist = playlistFromJson(row) ?: continue
                    if (seen.add(playlist.id)) advanced = true
                    if (remaining.remove(playlist.id)) found += playlist
                }
                start += page.items.size
                if (!advanced || endOfPage(start, page.items.size, page.total)) break
            }
            found
        }

    suspend fun album(id: String, expectedSession: ActiveSession = requireSession()): AlbumDetail? =
        request(expectedSession) { subsonic.getAlbum(id) }

    suspend fun artistDetail(id: String, expectedSession: ActiveSession = requireSession()): ArtistDetail? =
        request(expectedSession) {
            val detail = subsonic.getArtist(id) ?: return@request null
            val songs = mutableListOf<Song>()
            val seen = HashSet<String>()
            var start = 0
            while (true) {
                checkAccount(expectedSession)
                val page = native.page("song", start, start + PAGE_SIZE, "title", filters = mapOf("artist_id" to id))
                val before = songs.size
                for (row in page.items) {
                    val song = songFromJson(row) ?: continue
                    if (seen.add(song.id)) songs += song
                }
                start += page.items.size
                if (songs.size == before || endOfPage(start, page.items.size, page.total)) break
            }
            detail.copy(songs = songs.toPersistentList())
        }

    suspend fun genreSongs(genre: String, expectedSession: ActiveSession = requireSession()): List<Song> =
        request(expectedSession) {
            val songs = mutableListOf<Song>()
            val seen = HashSet<String>()
            var offset = 0
            while (true) {
                checkAccount(expectedSession)
                val page = subsonic.getSongsByGenre(genre, count = 500, offset = offset)
                val before = songs.size
                for (song in page) if (seen.add(song.id)) songs += song
                if (songs.size == before || page.size < 500) break
                offset += page.size
            }
            songs.sortedBy { it.title.lowercase() }
        }

    private fun endOfPage(offset: Int, count: Int, total: Int?): Boolean =
        count == 0 || if (total != null) offset >= total else count < PAGE_SIZE

    suspend fun setStarred(songId: String, starred: Boolean, expectedSession: ActiveSession = requireSession()) =
        request(expectedSession) {
            checkSession(expectedSession)
            subsonic.star(songId, starred)
        }

    suspend fun scrobble(songId: String, submission: Boolean, timeMs: Long) =
        request(requireSession()) { subsonic.scrobble(songId, submission, timeMs) }

    suspend fun scan(full: Boolean): ScanStatus = request(requireSession()) { subsonic.startScan(full) }

    suspend fun scanStatus(): ScanStatus = request(requireSession()) { subsonic.getScanStatus() }

    suspend fun stats(): LibraryStats = request(requireSession()) {
        coroutineScope {
            val songs = async { native.count("song") ?: 0 }
            val albums = async { native.count("album") ?: 0 }
            val artists = async { native.count("artist") ?: 0 }
            val genres = async { native.count("genre") ?: 0 }
            LibraryStats(songs.await(), albums.await(), artists.await(), genres.await())
        }
    }

    suspend fun streamUrl(songId: String, quality: QualitySpec): String = withContext(Dispatchers.IO) {
        requireSession().subsonic.streamUrl(songId, quality)
    }

    fun streamUrlNow(songId: String, quality: QualitySpec): String =
        requireSession().subsonic.streamUrl(songId, quality)

    suspend fun downloadUrl(songId: String, quality: QualitySpec): String = withContext(Dispatchers.IO) {
        requireSession().subsonic.downloadUrl(songId, quality)
    }

    fun downloadUrlNow(songId: String, quality: QualitySpec): String =
        requireSession().subsonic.downloadUrl(songId, quality)

    suspend fun coverUrl(coverArtId: String, size: Int?): String = withContext(Dispatchers.IO) {
        requireSession().subsonic.coverArtUrl(coverArtId, size)
    }

    fun coverUrlNow(coverArtId: String, size: Int?): String =
        requireSession().subsonic.coverArtUrl(coverArtId, size)

    suspend fun expectedExtension(quality: QualitySpec, sourceSuffix: String?): String =
        withContext(Dispatchers.IO) { requireSession().subsonic.expectedExtension(quality, sourceSuffix) }

    suspend fun nativePagedRaw(endpoint: String, filters: Map<String, String>): List<JsonObject> =
        request(requireSession()) { native.page(endpoint, 0, 500, "name", "ASC", filters).items }

    private companion object {
        const val PAGE_SIZE = 200
    }
}
