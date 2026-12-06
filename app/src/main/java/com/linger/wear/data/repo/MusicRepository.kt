package com.linger.wear.data.repo

import android.content.Context
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.room.withTransaction
import com.linger.wear.R
import com.linger.wear.core.design.LingerToastBus
import com.linger.wear.core.i18n.lingerString
import com.linger.wear.core.model.Album
import com.linger.wear.core.model.AlbumDetail
import com.linger.wear.core.model.Artist
import com.linger.wear.core.model.ArtistDetail
import com.linger.wear.core.model.Genre
import com.linger.wear.core.model.LocalAudio
import com.linger.wear.core.model.LocalKind
import com.linger.wear.core.model.Playlist
import com.linger.wear.core.model.PlaylistDetail
import com.linger.wear.core.model.QualitySpec
import com.linger.wear.core.model.Song
import com.linger.wear.data.db.EntityMappers
import com.linger.wear.data.db.LingerDatabase
import com.linger.wear.data.db.SongEntity
import com.linger.wear.data.db.SongSyncState
import com.linger.wear.data.db.EntityMappers.toEntity
import com.linger.wear.data.db.EntityMappers.toModel
import com.linger.wear.data.db.EntityMappers.toSong
import com.linger.wear.data.network.ActiveSession
import com.linger.wear.data.network.MusicApi
import com.linger.wear.data.network.OfflineException
import com.linger.wear.data.network.PagedItems
import com.linger.wear.data.settings.LingerSettings
import com.linger.wear.data.settings.SettingsRepository
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class FavoriteSort { ADDED, NAME }
enum class PlaylistSort { ADDED, NAME }

class MusicRepository(
    private val context: Context,
    private val api: MusicApi,
    private val database: LingerDatabase,
    private val settings: SettingsRepository,
) {
    private val dao = database.dao()
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val favoriteChanges = Mutex()
    private val favoriteRefresh = Mutex()
    private var favoriteMutation = 0L  

    suspend fun loadFavoritesFromServer(): List<Song> = withContext(Dispatchers.IO) {
        val session = api.requireSession()
        favoriteRefresh.withLock { syncFavorites(session) }
    }

    private suspend fun syncFavorites(session: ActiveSession): List<Song> {
        while (true) {
            checkAccount(session)
            val revision = favoriteChanges.withLock { favoriteMutation }
            val songs = api.favorites(session)
            val now = System.currentTimeMillis()
            val active = currentCoroutineContext()
            val starred = songs.map {
                active.ensureActive()
                it.toEntity()
            }
            val serverIds = starred.mapTo(HashSet()) { it.id }
            favoriteChanges.withLock {
                checkAccount(session)
                if (revision != favoriteMutation) return@withLock
                database.withTransaction {
                    checkAccount(session)
                    val stale = dao.starredIds().filterNot { it in serverIds }
                    for (batch in starred.asSequence().chunked(SQL_BATCH_SIZE)) {
                        upsertChangedSongs(batch) { row, known ->
                            row.starredAt ?: known?.starredAt ?: now
                        }
                    }
                    stale.asSequence().chunked(SQL_BATCH_SIZE).forEach { dao.clearStarred(it) }
                    checkAccount(session)
                }
                return songs
            }
        }
    }

    suspend fun clearServerCatalogue() = database.withTransaction {
        dao.clearAllStarred()
        dao.deleteSongsPreservingDownloads()
    }

    private fun checkAccount(session: ActiveSession) {
        if (!isSameAccount(session) || api.session?.credentialId != session.credentialId) {
            throw CancellationException("Server account changed")
        }
    }

    private fun isSameAccount(session: ActiveSession): Boolean {
        val snapshot = settings.settings.value
        return snapshot.serverAccountId == session.artworkServerId && !snapshot.catalogueResetPending &&
            snapshot.serverCredentialId() == session.credentialId
    }

    fun observeFavoriteSongs(): Flow<List<Song>> = dao.observeFavoriteSongs()
        .distinctUntilChanged().map { rows -> rows.map { it.toSong() } }.flowOn(Dispatchers.Default)

    fun observeOfflineFavoriteSongs(): Flow<List<Song>> = dao.observeOfflineFavorites()
        .distinctUntilChanged().map { rows -> rows.map { it.toSong() } }.flowOn(Dispatchers.Default)

    fun observeDownloadedSongs(): Flow<List<Song>> = dao.observeDownloadedSongs()
        .distinctUntilChanged().map { rows -> rows.map { it.toSong() } }.flowOn(Dispatchers.Default)

    fun observeCachedEntries(): Flow<List<com.linger.wear.playback.PlaybackEntry>> = cachedEntries

    private val cachedEntries = dao.observeCachedSongRows().distinctUntilChanged().map { rows ->
        val active = currentCoroutineContext()
        val decoded = rows.mapNotNull { record ->
            active.ensureActive()
            if (!com.linger.wear.playback.PlaybackLocalIndex.isPresent(record.filePath, record.size)) {
                return@mapNotNull null
            }
            record to EntityMappers.decodeLocalSong(record.songJson)
        }
        val legacy = songsById(decoded.mapNotNull { (record, song) -> record.songId.takeIf { song == null } })
        val seen = HashSet<String>()
        decoded.mapNotNull { (record, decodedSong) ->
            val song = decodedSong ?: legacy[record.songId] ?: return@mapNotNull null
            if (!seen.add(song.id)) return@mapNotNull null
            com.linger.wear.playback.PlaybackEntry(
                song = song,
                origin = com.linger.wear.playback.PlaybackOrigin.CACHED,
                localUri = record.filePath,
                qualityEncoded = record.qualityEncoded,
            )
        }
    }.flowOn(Dispatchers.IO)
        .shareIn(repositoryScope, SharingStarted.WhileSubscribed(2_000L, 0L), replay = 1)

    fun observeCachedSongs(): Flow<List<Song>> =
        observeCachedEntries().map { entries -> entries.map { it.song } }.flowOn(Dispatchers.Default)

    suspend fun cachedAudioForSong(songId: String): LocalAudio? = withContext(Dispatchers.IO) {
        dao.latestCachedAudioForSong(songId)?.toModel()
    }

    internal val localAudioIndex = dao.observeAllLocalAudio()
        .distinctUntilChanged()
        .map { rows -> LocalAudioIndex.from(rows.map { it.toModel() }) }
        .flowOn(Dispatchers.Default)
        .stateIn(repositoryScope, SharingStarted.WhileSubscribed(5_000, 0), LocalAudioIndex.Empty)

    fun observeLocalAudio(): Flow<List<LocalAudio>> =
        localAudioIndex.filter { it !== LocalAudioIndex.Empty }.map { it.all }.distinctUntilChanged()

    internal val localDownloads: Flow<List<LocalAudio>> =
        localAudioIndex.map { it.downloadRows }.distinctUntilChanged()

    fun observeLocalAudioForSong(songId: String): Flow<List<LocalAudio>> =
        dao.observeLocalAudioForSong(songId).distinctUntilChanged()
            .map { rows -> rows.map { it.toModel() } }.flowOn(Dispatchers.Default)

    suspend fun localAudioForSong(songId: String): List<LocalAudio> =
        withContext(Dispatchers.IO) { dao.localAudioForSong(songId).map { it.toModel() } }

    suspend fun bestLocalAudio(fingerprint: String): LocalAudio? = withContext(Dispatchers.IO) {
        dao.bestLocalAudio(fingerprint)?.toModel()
    }

    suspend fun localAudio(fingerprint: String, kind: LocalKind): LocalAudio? =
        withContext(Dispatchers.IO) {
            dao.localAudio(fingerprint, kind.name)?.toModel()
        }

    suspend fun touchLocal(local: LocalAudio) {
        withContext(Dispatchers.IO) {
            dao.touchLocalAudio(local.fingerprint, local.kind.name, System.currentTimeMillis())
        }
    }

    suspend fun song(id: String): Song? = withContext(Dispatchers.IO) {
        dao.song(id)?.toSong()
    }

    fun observeSong(id: String): Flow<Song?> = dao.observeSong(id).distinctUntilChanged()
        .map { it?.toSong() }.flowOn(Dispatchers.Default)

    suspend fun cacheSongs(songs: List<Song>, session: ActiveSession = api.requireSession()) {
        if (songs.isEmpty()) return
        withContext(Dispatchers.IO) {
            for (batch in songs.asSequence().chunked(SQL_BATCH_SIZE)) {
                currentCoroutineContext().ensureActive()
                val incoming = batch.map { it.toEntity() }
                database.withTransaction {
                    checkAccount(session)
                    upsertChangedSongs(incoming) { row, known ->
                        if (known == null) row.starredAt else known.starredAt
                    }
                    checkAccount(session)
                }
            }
        }
    }

    private suspend fun upsertChangedSongs(
        incoming: List<SongEntity>,
        starredAt: (SongEntity, SongSyncState?) -> Long?,
    ) {
        val latestById = incoming.associateBy { it.id }
        val known = dao.songSyncStates(latestById.keys.toList()).associateBy { it.id }
        val changed = latestById.values.mapNotNull { row ->
            val state = known[row.id]
            val star = starredAt(row, state)
            if (state != null && state.json == row.json && state.starredAt == star) null
            else if (row.starredAt == star) row else row.copy(starredAt = star)
        }
        if (changed.isNotEmpty()) dao.upsertSongs(changed)
    }

    private suspend fun songsById(ids: List<String>): Map<String, Song> = ids.distinct()
        .chunked(SQL_BATCH_SIZE)
        .flatMap { dao.songs(it) }
        .associate { it.id to it.toSong() }

    suspend fun playlists(): List<Playlist> = withContext(Dispatchers.IO) {
        val session = api.requireSession()
        val subsonic = api.playlists(session)
        val missing = subsonic.filter { it.songCount <= 0 || it.durationSeconds <= 0 || it.coverArt == null }
            .mapTo(HashSet()) { it.id }
        val native = if (missing.isEmpty()) emptyMap() else {
            optionalMetadata { api.nativePlaylists(missing, session) }.orEmpty().associateBy { it.id }
        }
        checkAccount(session)
        subsonic.map { playlist ->
            val extra = native[playlist.id] ?: return@map playlist
            playlist.copy(
                songCount = playlist.songCount.takeIf { it > 0 } ?: extra.songCount,
                durationSeconds = playlist.durationSeconds.takeIf { it > 0 } ?: extra.durationSeconds,
                coverArt = playlist.coverArt ?: extra.coverArt,
            )
        }
    }

    suspend fun playlist(id: String): PlaylistDetail? = withContext(Dispatchers.IO) {
        val session = api.requireSession()
        val detail = api.playlist(id, session) ?: return@withContext null
        checkAccount(session)
        val sparse = detail.songs.filter { it.needsPlaylistMetadata() }
        val known = songsById(sparse.map { it.id })
        val local = detail.songs.map { it.filledFrom(known[it.id]) }
        val native = if ((local.isEmpty() && detail.playlist.songCount > 0) || local.any { it.needsPlaylistMetadata() }) {
            optionalMetadata { api.nativePlaylistSongs(id, session) }.orEmpty()
        } else {
            emptyList()
        }
        val nativeById = native.associateBy { it.id }
        val merged = (detail.songs.ifEmpty { native.toPersistentList() }).map { song ->
            val filled = song.filledFrom(nativeById[song.id]).filledFrom(known[song.id])
            if (filled.coverArt == null && filled.albumId != null) filled.copy(coverArt = filled.albumId) else filled
        }
        val totalSeconds = detail.playlist.durationSeconds.takeIf { it > 0 }
            ?: (merged.sumOf { it.durationMs } / 1000L)
        val coverArt = detail.playlist.coverArt ?: merged.firstNotNullOfOrNull { it.coverArt }
        cacheSongs(merged, session)
        checkAccount(session)
        PlaylistDetail(detail.playlist.copy(durationSeconds = totalSeconds, coverArt = coverArt), merged.toPersistentList())
    }

    private suspend fun <T> optionalMetadata(block: suspend () -> T): T? = try {
        withTimeoutOrNull(3_000L) { block() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    suspend fun album(id: String): AlbumDetail? = withContext(Dispatchers.IO) {
        val session = api.requireSession()
        api.album(id, session)?.also { detail -> cacheSongs(detail.songs, session) }
    }

    suspend fun artist(id: String): ArtistDetail? = withContext(Dispatchers.IO) {
        val session = api.requireSession()
        api.artistDetail(id, session)?.also { detail -> cacheSongs(detail.songs, session) }
    }

    suspend fun genreSongs(genre: String): List<Song> = withContext(Dispatchers.IO) {
        val session = api.requireSession()
        val songs = api.genreSongs(genre, session)
        cacheSongs(songs, session)
        songs
    }

    suspend fun setStarred(song: Song, starred: Boolean): Boolean = withContext(Dispatchers.IO) {
        val session = api.session
        if (session == null) {
            LingerToastBus.post(context.lingerString(R.string.backend_operation_offline))
            return@withContext false
        }
        favoriteChanges.withLock {
            val optimistic = if (starred) System.currentTimeMillis() else null
            var previous: Long? = null
            var optimisticWritten = false
            var confirmed = false
            try {
                database.withTransaction {
                    checkAccount(session)
                    val row = dao.song(song.id)
                    if (row == null) dao.insertSongIfAbsent(song.copy(starredAt = null).toEntity())
                    previous = row?.starredAt
                    dao.setStarred(song.id, optimistic)
                    optimisticWritten = true
                }
                api.setStarred(song.id, starred, session)
                confirmed = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = if (error is OfflineException) R.string.backend_operation_offline
                else R.string.backend_operation_rolled_back
                LingerToastBus.post(context.lingerString(message))
            } finally {
                if (optimisticWritten) favoriteMutation++
                if (!confirmed && optimisticWritten) withContext(NonCancellable) {
                    database.withTransaction {
                        if (isSameAccount(session)) dao.restoreStarred(song.id, optimistic, previous)
                    }
                }
            }
            confirmed
        }
    }

    suspend fun targetQuality(kind: LocalKind): QualitySpec {
        val current = settings.current()
        return when (kind) {
            LocalKind.DOWNLOAD -> current.downloadQuality
            LocalKind.CACHE -> current.cacheQuality
        }
    }

    fun playQuality(settings: LingerSettings): QualitySpec = settings.playQuality

    fun songPagingSource(
        sort: String = "title",
        order: String = "ASC",
        filters: Map<String, String> = emptyMap(),
        onTotal: ((Int?) -> Unit)? = null,
    ): PagingSource<Int, Song> = object : PagingSource<Int, Song>() {
        override fun getRefreshKey(state: PagingState<Int, Song>): Int? {
            val page = state.anchorPosition?.let(state::closestPageToPosition) ?: return null
            val offset = page.nextKey?.minus(page.data.size) ?: page.prevKey?.plus(state.config.pageSize)
            return offset?.coerceAtLeast(0)
        }

        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Song> {
            return try {
                val session = api.requireSession()
                val start = params.key ?: 0
                val page = api.songsPage(start, start + params.loadSize, sort, order, filters, session)
                cacheSongs(page.items, session)
                checkAccount(session)
                onTotal?.invoke(page.total)
                LoadResult.Page(
                    data = page.items,
                    prevKey = if (start == 0) null else (start - params.loadSize).coerceAtLeast(0),
                    nextKey = nextOffset(start, params.loadSize, page),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LoadResult.Error(error)
            }
        }
    }

    fun albumPagingSource(
        sort: String = "name",
        order: String = "ASC",
        onTotal: ((Int?) -> Unit)? = null,
    ): PagingSource<Int, Album> = object : PagingSource<Int, Album>() {
        override fun getRefreshKey(state: PagingState<Int, Album>): Int? = null

        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Album> {
            return try {
                val start = params.key ?: 0
                val page = api.albumsPage(start, start + params.loadSize, sort, order)
                onTotal?.invoke(page.total)
                LoadResult.Page(
                    data = page.items,
                    prevKey = null,
                    nextKey = nextOffset(start, params.loadSize, page),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LoadResult.Error(error)
            }
        }
    }

    fun artistPagingSource(
        sort: String = "name",
        order: String = "ASC",
        onTotal: ((Int?) -> Unit)? = null,
    ): PagingSource<Int, Artist> = object : PagingSource<Int, Artist>() {
        override fun getRefreshKey(state: PagingState<Int, Artist>): Int? = null

        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Artist> {
            return try {
                val start = params.key ?: 0
                val page = api.artistsPage(start, start + params.loadSize, sort, order)
                onTotal?.invoke(page.total)
                LoadResult.Page(
                    data = page.items,
                    prevKey = null,
                    nextKey = nextOffset(start, params.loadSize, page),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LoadResult.Error(error)
            }
        }
    }

    fun genrePagingSource(
        sort: String = "name",
        order: String = "ASC",
        onTotal: ((Int?) -> Unit)? = null,
    ): PagingSource<Int, Genre> = object : PagingSource<Int, Genre>() {
        override fun getRefreshKey(state: PagingState<Int, Genre>): Int? = null

        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Genre> {
            return try {
                val start = params.key ?: 0
                val page = api.genresPage(start, start + params.loadSize, sort, order)
                onTotal?.invoke(page.total)
                LoadResult.Page(
                    data = page.items,
                    prevKey = null,
                    nextKey = nextOffset(start, params.loadSize, page),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LoadResult.Error(error)
            }
        }
    }

    suspend fun saveQueue(
        songs: List<Song>,
        currentIndex: Int,
        positionMs: Long,
        shuffleEnabled: Boolean,
        repeatMode: Int,
        shuffleOrder: IntArray,
    ) = saveQueue(
        songs.map { com.linger.wear.playback.PlaybackEntry(it) },
        currentIndex,
        positionMs,
        shuffleEnabled,
        repeatMode,
        shuffleOrder,
    )

    @kotlin.jvm.JvmName("saveQueueEntries")
    suspend fun saveQueue(
        entries: List<com.linger.wear.playback.PlaybackEntry>,
        currentIndex: Int,
        positionMs: Long,
        shuffleEnabled: Boolean,
        repeatMode: Int,
        shuffleOrder: IntArray,
    ) {
        withContext(Dispatchers.IO) {
            dao.saveQueue(
                com.linger.wear.data.db.QueueEntity(
                    songsJson = EntityMappers.encodeQueueEntries(entries),
                    currentIndex = currentIndex,
                    positionMs = positionMs,
                    shuffleEnabled = shuffleEnabled,
                    repeatMode = repeatMode,
                    shuffleOrderCsv = shuffleOrder.joinToString(","),
                    updatedAt = System.currentTimeMillis(),
                )
            )
        }
    }

    suspend fun savedQueue(): com.linger.wear.data.db.QueueEntity? =
        withContext(Dispatchers.IO) { dao.queue() }

    private fun nextOffset(start: Int, requested: Int, page: PagedItems<*>): Int? {
        val next = start + page.items.size
        val total = page.total
        return next.takeIf {
            page.items.isNotEmpty() && if (total != null) next < total else page.items.size >= requested
        }
    }

    private companion object {
        const val SQL_BATCH_SIZE = 400
    }
}

private fun Song.needsPlaylistMetadata(): Boolean =
    durationMs <= 0L || albumId == null || artist.isBlank() || artistId == null ||
        suffix.isNullOrBlank() || coverArt.isNullOrBlank()

private fun Song.filledFrom(other: Song?): Song {
    if (other == null) return this
    val titleSource = if (title.isBlank()) other else this
    return copy(
        title = titleSource.title,
        hasGeneratedTitle = titleSource.hasGeneratedTitle,
        album = album.ifBlank { other.album },
        albumId = albumId ?: other.albumId,
        artist = artist.ifBlank { other.artist },
        artistId = artistId ?: other.artistId,
        albumArtist = albumArtist.ifBlank { other.albumArtist },
        genre = genre ?: other.genre,
        track = track ?: other.track,
        discNumber = discNumber ?: other.discNumber,
        year = year ?: other.year,
        durationMs = durationMs.takeIf { it > 0 } ?: other.durationMs,
        suffix = suffix ?: other.suffix,
        bitRate = bitRate ?: other.bitRate,
        bitDepth = bitDepth ?: other.bitDepth,
        samplingRate = samplingRate ?: other.samplingRate,
        size = size ?: other.size,
        coverArt = coverArt ?: other.coverArt,
        starredAt = starredAt ?: other.starredAt,
        createdAt = createdAt ?: other.createdAt,
    )
}
