package com.linger.wear.ui.screens

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import com.linger.wear.data.image.ArtworkSource
import com.linger.wear.playback.PlaybackEntry
import com.linger.wear.playback.PlaybackOrigin
import com.linger.wear.data.storage.AudioMetadataReader
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.linger.wear.R
import com.linger.wear.core.design.LingerLoadingSwap
import com.linger.wear.core.design.LingerShapes
import com.linger.wear.core.design.LingerToastBus
import com.linger.wear.core.model.Album
import com.linger.wear.core.model.AlbumDetail
import com.linger.wear.core.model.ArtistDetail
import com.linger.wear.core.model.ConnectionState
import com.linger.wear.core.model.PlayMode
import com.linger.wear.core.model.PlaylistDetail
import com.linger.wear.core.model.Song
import com.linger.wear.data.AppContainer
import com.linger.wear.data.download.CacheCollection
import com.linger.wear.data.download.CachedCollection
import com.linger.wear.ui.components.ClockScreenScaffold
import com.linger.wear.ui.components.AlbumRow
import com.linger.wear.ui.components.BackToTopButton
import com.linger.wear.ui.components.BackToTopHost
import com.linger.wear.ui.components.ArtworkLazyColumn
import com.linger.wear.ui.components.rememberListArtworkGate
import com.linger.wear.ui.components.EmptyState
import com.linger.wear.ui.components.LargeCoverImage
import com.linger.wear.ui.components.PaletteBackground
import com.linger.wear.ui.components.SongRow
import com.linger.wear.ui.components.formatDuration
import com.linger.wear.ui.components.rememberPlayingSongKey
import com.linger.wear.ui.components.roundScrollPadding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class OfflineCategory(
    val id: String,
    val entries: Map<String, PlaybackEntry>,
    val songs: List<Song>,
)

@Composable
private fun OfflineCategorySongs(
    container: AppContainer,
    fallbackTitle: String,
    onOpenSong: (Song) -> Unit,
    onOpenSavedSong: (Song) -> Unit,
    onOpenPlayer: () -> Unit,
    categoryId: String,
    matches: (Song) -> Boolean,
    nameOf: (Song) -> String,
) {
    val library by container.offlineLibrary.collectAsStateWithLifecycle()
    val category by produceState<OfflineCategory?>(null, library, categoryId) {
        value = withContext(Dispatchers.Default) {
            val snapshot = library ?: return@withContext null
            val entries = HashMap<String, PlaybackEntry>()
            val songs = ArrayList<Song>()
            for (entry in snapshot.entries) {
                ensureActive()
                if (matches(entry.song)) {
                    entries[entry.song.id] = entry
                    songs.add(entry.song)
                }
            }
            OfflineCategory(categoryId, entries, songs)
        }
    }
    val current = category?.takeIf { library != null && it.id == categoryId }
    LingerLoadingSwap(loading = current == null, label = stringResource(R.string.library_loading_local_songs)) {
        val result = current ?: return@LingerLoadingSwap
        val byId = result.entries
        val songs = result.songs
        StaticSongsScreen(
            container = container,
            title = songs.firstOrNull()?.let(nameOf)?.takeIf(String::isNotBlank) ?: fallbackTitle,
            subtitle = pluralStringResource(R.plurals.library_offline_songs_count, songs.size, songs.size),
            songs = songs,
            emptyMessage = stringResource(R.string.library_no_local_category_songs),
            onOpenSong = { song ->
                if (byId[song.id]?.origin == PlaybackOrigin.SAVED) onOpenSavedSong(song) else onOpenSong(song)
            },
            onOpenPlayer = onOpenPlayer,
            entryFor = { byId.getValue(it.id) },
            savedUriFor = { song -> byId[song.id]?.takeIf { it.origin == PlaybackOrigin.SAVED }?.localUri },
        )
    }
}

@Composable
fun AlbumDetailScreen(
    container: AppContainer,
    albumId: String,
    connection: ConnectionState,
    onOpenArtist: (String) -> Unit,
    onOpenSong: (Song) -> Unit,
    onOpenSavedSong: (Song) -> Unit,
    onOpenPlayer: () -> Unit,
) {
    val online = connection is ConnectionState.Online
    if (!online) {
        OfflineCategorySongs(container, stringResource(R.string.library_albums), onOpenSong, onOpenSavedSong, onOpenPlayer,
            categoryId = albumId, matches = { it.albumId == albumId }, nameOf = { it.album })
        return
    }
    val session = com.linger.wear.ui.components.LocalArtworkSession.current
    val account = session?.artworkServerId
    var detail by remember(albumId, account) { mutableStateOf<AlbumDetail?>(null) }
    var loading by remember(albumId, account) { mutableStateOf(true) }
    var decodedArt by remember(albumId, account) { mutableStateOf<ImageBitmap?>(null) }
    val scope = rememberCoroutineScope()
    var selected by remember(albumId, account) { mutableStateOf<Song?>(null) }

    LaunchedEffect(albumId, session) {
        if (session == null) return@LaunchedEffect
        loading = detail == null
        detail = try {
            container.musicRepository.album(albumId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        loading = false
    }

    val album = detail?.album
    val albumName = album?.takeUnless { it.hasGeneratedName || it.name.isBlank() }?.name
        ?: stringResource(R.string.library_unknown_album)
    val albumSource = album?.let(container.artworkRepository::album)
    Box(Modifier.fillMaxSize()) {
        PaletteBackground(decodedArt, container.paletteRepository)
        LingerLoadingSwap(loading = loading, label = stringResource(R.string.library_loading_albums)) {
            if (detail == null) {
                Column(Modifier.fillMaxSize()) {
                    ListTopBar(stringResource(R.string.library_albums))
                    EmptyState(stringResource(R.string.library_album_load_error), stringResource(R.string.library_retry_later))
                }
            } else {
                val songs = detail!!.songs
                StaticSongsScreen(
                    container = container,
                    title = albumName,
                    songs = songs,
                    onOpenSong = onOpenSong,
                    onOpenPlayer = onOpenPlayer,
                    excludeTopBar = true,
                    useInputOrder = true,
                    leadingContent = {
                        AlbumHeader(
                            album = album,
                            name = albumName,
                            artwork = container.artworkRepository,
                            source = albumSource,
                            onBitmap = { decodedArt = it },
                            onPlay = {
                                if (songs.isNotEmpty()) {
                                    onOpenPlayer()
                                    scope.launch { container.playerConnection.playSongs(songs, 0) }
                                }
                            },
                            onShuffle = {
                                if (songs.isNotEmpty()) {
                                    onOpenPlayer()
                                    scope.launch {
                                        container.playerConnection.setPlayMode(PlayMode.SHUFFLE)
                                        container.playerConnection.playSongs(songs, 0)
                                    }
                                }
                            },
                            onOpenArtist = {
                                album?.artistId?.let(onOpenArtist)
                            },
                        )
                    },
                )
            }
        }
        SongActionSheetHost(
            container = container,
            selected = selected,
            onDismiss = { selected = null },
            onOpenSong = { song -> selected = null; onOpenSong(song) },
            onOpenPlayer = { selected = null; onOpenPlayer() },
        )
    }
}

@Composable
private fun AlbumHeader(
    album: Album?,
    name: String,
    artwork: com.linger.wear.data.image.ArtworkRepository,
    source: ArtworkSource?,
    onBitmap: (ImageBitmap?) -> Unit,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    onOpenArtist: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LargeCoverImage(
            source = source,
            repository = artwork,
            modifier = Modifier.size(126.dp),
            contentDescription = name,
            onBitmap = onBitmap,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = name,
            style = MaterialTheme.typography.titleSmall,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = listOf(
                album?.artist.orEmpty(),
                album?.year?.let { stringResource(R.string.library_number, it) }.orEmpty(),
                album?.songCount?.takeIf { it > 0 }?.let { songsLabel(it) }.orEmpty(),
            ).filter { it.isNotBlank() }.let { parts ->
                when (parts.size) {
                    3 -> stringResource(R.string.library_metadata_triple, parts[0], parts[1], parts[2])
                    2 -> stringResource(R.string.library_metadata_pair, parts[0], parts[1])
                    else -> parts.firstOrNull().orEmpty()
                }
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilledIconButton(
                onClick = onPlay,
                shapes = IconButtonDefaults.shapes(shape = LingerShapes.pill()),
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.sym_play_arrow),
                    contentDescription = stringResource(R.string.library_play),
                    modifier = Modifier.size(22.dp),
                )
            }
            FilledTonalIconButton(
                onClick = onShuffle,
                shapes = IconButtonDefaults.shapes(shape = LingerShapes.pill()),
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.sym_shuffle),
                    contentDescription = stringResource(R.string.library_shuffle),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        if (album?.artistId != null) {
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = onOpenArtist,
                shape = LingerShapes.pill(),
                colors = ButtonDefaults.filledTonalButtonColors(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.library_view_artist), Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 1) }
        }
    }
}

@Composable
fun ArtistDetailScreen(
    container: AppContainer,
    artistId: String,
    connection: ConnectionState,
    onOpenAlbum: (String) -> Unit,
    onOpenSong: (Song) -> Unit,
    onOpenSavedSong: (Song) -> Unit,
    onOpenPlayer: () -> Unit,
) {
    val listState = rememberTransformingLazyColumnState()
    val artworkGate = rememberListArtworkGate(listState)
    val online = connection is ConnectionState.Online
    if (!online) {
        OfflineCategorySongs(container, stringResource(R.string.library_artists), onOpenSong, onOpenSavedSong, onOpenPlayer,
            categoryId = artistId, matches = { it.artistId == artistId }, nameOf = { it.artist })
        return
    }
    val session = com.linger.wear.ui.components.LocalArtworkSession.current
    val account = session?.artworkServerId
    var detail by remember(artistId, account) { mutableStateOf<ArtistDetail?>(null) }
    var loading by remember(artistId, account) { mutableStateOf(true) }
    var decodedArt by remember(artistId, account) { mutableStateOf<ImageBitmap?>(null) }
    var selected by remember(artistId, account) { mutableStateOf<Song?>(null) }
    val scope = rememberCoroutineScope()
    val playingId = rememberPlayingSongKey(container)

    LaunchedEffect(artistId, session) {
        if (session == null) return@LaunchedEffect
        loading = detail == null
        detail = try {
            container.musicRepository.artist(artistId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        loading = false
    }

    val albums = remember(detail) {
        detail?.albums.orEmpty().sortedWith(
            compareByDescending<Album> { it.year ?: 0 }
                .thenByDescending { it.createdAt ?: 0L }
        )
    }
    val artistSource = detail?.let { container.artworkRepository.artist(it.artist, albums) }
    val albumsById = remember(albums) { albums.associateBy { it.id } }
    BackToTopHost(listState) { backToTop ->
        PaletteBackground(decodedArt, container.paletteRepository)
        if (!online) {
            Column(Modifier.fillMaxSize()) {
                ListTopBar(stringResource(R.string.library_artists))
                EmptyState(stringResource(R.string.library_offline), stringResource(R.string.library_artist_needs_server))
            }
        } else {
            LingerLoadingSwap(
                loading = loading,
                label = stringResource(R.string.library_loading_artists),
            ) {
                ClockScreenScaffold(scrollState = listState) { padding ->
                    ArtworkLazyColumn(
                        state = listState,
                        gate = artworkGate,
                        contentPadding = padding.roundScrollPadding(),
                        modifier = backToTop.listModifier,
                    ) {
                        item(key = "header", contentType = "header") {
                            val artist = detail?.artist
                            val name = artist?.takeUnless { it.hasGeneratedName || it.name.isBlank() }?.name
                                ?: stringResource(R.string.library_unknown_artist)
                            Column(
                                Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                LargeCoverImage(
                                    source = artistSource,
                                    repository = container.artworkRepository,
                                    modifier = Modifier.size(118.dp),
                                    contentDescription = name,
                                    onBitmap = { decodedArt = it },
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    name,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                )
                                val albumsCount = albums.size
                                val songsCount = detail?.songs?.size ?: 0
                                Text(
                                    stringResource(
                                        R.string.library_metadata_pair,
                                        pluralStringResource(R.plurals.library_albums_count, albumsCount, albumsCount),
                                        songsLabel(songsCount),
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (albums.isNotEmpty()) {
                            item(key = "albums-title", contentType = "subheader") {
                                Text(
                                    stringResource(R.string.library_albums),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp),
                                )
                            }
                            items(
                                count = albums.size,
                                key = { index -> "album-${albums[index].id}" },
                                contentType = { "album" },
                            ) { index ->
                                AlbumRow(
                                    album = albums[index],
                                    artwork = container.artworkRepository,
                                    onClick = { onOpenAlbum(albums[index].id) },
                                )
                            }
                        }
                        val songs = detail?.songs.orEmpty()
                        if (songs.isNotEmpty()) {
                            item(key = "songs-title", contentType = "subheader") {
                                Text(
                                    stringResource(R.string.library_songs),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp),
                                )
                            }
                            items(
                                count = songs.size,
                                key = { index -> "song-${songs[index].id}" },
                                contentType = { "song" },
                            ) { index ->
                                val song = songs[index]
                                SongRow(
                                    song = song,
                                    artwork = container.artworkRepository,
                                    album = albumsById[song.albumId],
                                    onClick = {
                                        onOpenPlayer()
                                        scope.launch {
                                            container.playerConnection.playSongs(songs, index)
                                        }
                                    },
                                    onLongClick = { selected = song },
                                    playingKey = playingId,
                                )
                            }
                        }
                    }
                }
                BackToTopButton(listState, backToTop, artworkGate = artworkGate)
            }
        }
        SongActionSheetHost(
            container = container,
            selected = selected,
            onDismiss = { selected = null },
            onOpenSong = { song -> selected = null; onOpenSong(song) },
            onOpenPlayer = { selected = null; onOpenPlayer() },
        )
    }
}

@Composable
fun GenreDetailScreen(
    container: AppContainer,
    genreName: String,
    connection: ConnectionState,
    onOpenSong: (Song) -> Unit,
    onOpenPlayer: () -> Unit,
) {
    val online = connection is ConnectionState.Online
    if (!online) {
        val tracksFlow = remember(container, genreName) {
            container.musicRepository.observeCachedSongs()
                .map { songs -> songs.filter { it.genre.equals(genreName, ignoreCase = true) } }
                .distinctUntilChanged()
                .flowOn(Dispatchers.Default)
        }
        val tracks by tracksFlow.collectAsStateWithLifecycle(initialValue = emptyList())
        StaticSongsScreen(
            container = container,
            title = genreName,
            songs = tracks,
            subtitle = pluralStringResource(R.plurals.library_offline_songs_count, tracks.size, tracks.size),
            emptyMessage = stringResource(R.string.library_no_cached_genre_songs),
            onOpenSong = onOpenSong,
            onOpenPlayer = onOpenPlayer,
            entryFor = { PlaybackEntry(it, PlaybackOrigin.CACHED) },
        )
        return
    }
    val session = com.linger.wear.ui.components.LocalArtworkSession.current
    val account = session?.artworkServerId
    var songs by remember(genreName, account) { mutableStateOf<List<Song>>(emptyList()) }
    var loading by remember(genreName, account) { mutableStateOf(true) }
    LaunchedEffect(genreName, session) {
        if (session == null) return@LaunchedEffect
        loading = songs.isEmpty()
        songs = try {
            container.musicRepository.genreSongs(genreName)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        loading = false
    }
    LingerLoadingSwap(loading = loading, label = stringResource(R.string.library_loading_genres)) {
        StaticSongsScreen(
            container = container,
            title = genreName,
            subtitle = songsLabel(songs.size),
            songs = songs,
            onOpenSong = onOpenSong,
            onOpenPlayer = onOpenPlayer,
            emptyMessage = stringResource(R.string.library_no_genre_songs),
        )
    }
}

private data class OfflinePlaylistResult(val collection: CachedCollection?)

@Composable
fun PlaylistDetailScreen(
    container: AppContainer,
    playlistId: String,
    connection: ConnectionState,
    onOpenSong: (Song) -> Unit,
    onOpenPlayer: () -> Unit,
) {
    val session = com.linger.wear.ui.components.LocalArtworkSession.current
    val account = session?.artworkServerId
    val online = connection is ConnectionState.Online && account != null
    var detail by remember(playlistId, account) { mutableStateOf<PlaylistDetail?>(null) }
    var loading by remember(playlistId, account) { mutableStateOf(true) }
    var decodedArt by remember(playlistId, account) { mutableStateOf<ImageBitmap?>(null) }
    val cacheKey = CacheCollection.playlistKey(playlistId)
    val offlineResult = if (!online) {
        key(container, cacheKey) {
            val flow = remember {
                container.collectionCache.offlinePlaylist(cacheKey).map(::OfflinePlaylistResult)
            }
            flow.collectAsStateWithLifecycle(initialValue = null).value
        }
    } else null
    val cached = offlineResult?.collection
    LaunchedEffect(playlistId, online, session) {
        if (!online || session == null) return@LaunchedEffect
        loading = detail == null
        detail = try {
            container.musicRepository.playlist(playlistId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        loading = false
        detail?.let {
            container.collectionCache.rememberPlaylist(
                CacheCollection(it.playlist, it.songs), expectedArtworkServerId = account,
            )
        }
    }
    val network = detail.takeIf { online }
    val playlist = network?.playlist ?: cached?.playlist
    val offlineEntries = cached?.entries.orEmpty()
    val songs = network?.songs ?: remember(offlineEntries) { offlineEntries.map { it.song } }
    val offlineById = remember(offlineEntries) { offlineEntries.associateBy { it.song.id } }
    val snapshot = remember(network, cached?.snapshot) {
        network?.let { CacheCollection(it.playlist, it.songs) } ?: cached?.snapshot
    }
    val totalMs = remember(playlist, songs) { maxOf((playlist?.durationSeconds ?: 0L) * 1000L, songs.sumOf { it.durationMs }) }
    val pageLoading = if (online) loading else offlineResult == null
    LingerLoadingSwap(loading = pageLoading, label = stringResource(R.string.library_loading_playlists)) {
        if (pageLoading) return@LingerLoadingSwap
        Box(Modifier.fillMaxSize()) {
            val playlistSource = container.artworkRepository.remote(playlist?.coverArt)
            PaletteBackground(decodedArt, container.paletteRepository)
            if (playlist == null) {
                Column(Modifier.fillMaxSize()) {
                    ListTopBar(stringResource(R.string.library_playlists))
                    EmptyState(
                        if (online) stringResource(R.string.library_playlist_load_error) else stringResource(R.string.library_no_cached_playlists),
                        if (online) stringResource(R.string.library_retry_later) else null,
                    )
                }
            } else {
                val name = playlist.name.takeUnless { playlist.hasGeneratedName || it.isBlank() }
                    ?: stringResource(R.string.backend_untitled_playlist)
                StaticSongsScreen(
                    container = container,
                    title = name,
                    songs = songs,
                    onOpenSong = onOpenSong,
                    onOpenPlayer = onOpenPlayer,
                    excludeTopBar = true,
                    sortable = true,
                    sortKey = cacheKey,
                    entryFor = { offlineById[it.id] ?: PlaybackEntry(it) },
                    allowDuplicateSongs = true,
                    sortActions = { label, sort ->
                        snapshot?.let { CollectionCacheActions(container.collectionCache, it, online, label, sort) }
                    },
                    leadingContent = {
                        Column(
                            Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            LargeCoverImage(
                                source = playlistSource,
                                repository = container.artworkRepository,
                                modifier = Modifier.size(116.dp),
                                contentDescription = name,
                                onBitmap = { decodedArt = it },
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                name,
                                style = MaterialTheme.typography.titleSmall,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                songsWithDurationLabel(songs.size, totalMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                )
            }
        }
    }
}

@Composable
fun SongDetailScreen(
    container: AppContainer,
    songId: String,
    onOpenPlayer: () -> Unit,
    onOpenAlbum: (String) -> Unit = {},
    onOpenArtist: (String) -> Unit = {},
    onOpenGenre: (String) -> Unit = {},
    metadataClickable: Boolean = true,
    localOnly: Boolean = false,
    online: Boolean = true,
    allowCoverSave: Boolean = true,
) {
    val listState = rememberTransformingLazyColumnState()
    val saved = if (localOnly) container.downloadedFileStore.infoFor(songId) else null
    val observed by container.musicRepository.observeSong(songId)
        .collectAsStateWithLifecycle(initialValue = null)
    val localAudio = remember(container.musicRepository, songId) {
        container.musicRepository.observeLocalAudioForSong(songId)
    }
    val locals by localAudio
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val cache by produceState<com.linger.wear.core.model.LocalAudio?>(null, songId, locals, online) {
        value = if (!localOnly) container.musicRepository.cachedAudioForSong(songId) else null
    }
    val path = if (localOnly) saved?.uri else cache?.filePath?.takeUnless { online }
    val meta by produceState<com.linger.wear.data.storage.AudioMetadata?>(null, path, localOnly) {
        value = null
        path?.let { value = AudioMetadataReader.read(container.applicationContext, it, savedFile = localOnly) }
    }
    val item = if (localOnly) saved?.song ?: observed else observed
    var waiting by remember(songId) { mutableStateOf(true) }
    LaunchedEffect(songId, item == null) {
        if (item == null) kotlinx.coroutines.delay(650)
        waiting = false
    }
    val source = if (localOnly) saved?.uri?.let(Uri::parse)?.let { ArtworkSource.Embedded(it) }
        else item?.let { container.artworkRepository.song(it) }
    var decodedArt by remember(source) { mutableStateOf<ImageBitmap?>(null) }
    LingerLoadingSwap(loading = item == null && waiting, label = stringResource(R.string.library_loading_songs)) {
        if (item == null) {
            Column(Modifier.fillMaxSize()) {
                ListTopBar(stringResource(R.string.library_song_details))
                EmptyState(stringResource(R.string.library_song_read_error), stringResource(R.string.library_song_missing))
            }
            return@LingerLoadingSwap
        }
        val title = meta?.title?.takeIf(String::isNotBlank)
            ?: item.title.takeUnless { item.hasGeneratedTitle || it.isBlank() }
            ?: stringResource(R.string.library_unknown_song)
        Box(Modifier.fillMaxSize()) {
            PaletteBackground(decodedArt, container.paletteRepository)
            ClockScreenScaffold(scrollState = listState) { padding ->
                TransformingLazyColumn(
                    state = listState,
                    contentPadding = padding.roundScrollPadding(),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(key = "top", contentType = "top") { ListTopBar(stringResource(R.string.library_song_details)) }
                    item(key = "cover", contentType = "cover") {
                        Column(
                            Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            LargeCoverImage(
                                source = source,
                                repository = container.artworkRepository,
                                modifier = Modifier.size(132.dp),
                                contentDescription = title,
                                onBitmap = { decodedArt = it },
                                allowSave = allowCoverSave,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                title,
                                style = MaterialTheme.typography.titleSmall,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    item(key = "meta", contentType = "status") {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
                            val unknown = stringResource(R.string.library_unknown)
                            DetailLine(
                                label = stringResource(R.string.library_album),
                                value = meta?.album ?: item.album.ifBlank { unknown },
                                onClick = if (metadataClickable) {
                                    item.albumId?.let { id -> { onOpenAlbum(id) } }
                                } else {
                                    null
                                },
                            )
                            DetailLine(
                                label = stringResource(R.string.library_artist),
                                value = meta?.artist ?: item.artist.ifBlank { unknown },
                                onClick = if (metadataClickable) {
                                    item.artistId?.let { id -> { onOpenArtist(id) } }
                                } else {
                                    null
                                },
                            )
                            DetailLine(
                                label = stringResource(R.string.library_genre),
                                value = meta?.genre ?: item.genre?.takeIf { it.isNotBlank() } ?: unknown,
                                onClick = if (metadataClickable) {
                                    (item.genre ?: meta?.genre)?.takeIf { it.isNotBlank() }?.let { genre ->
                                        { onOpenGenre(genre) }
                                    }
                                } else {
                                    null
                                },
                            )
                            DetailLine(stringResource(R.string.library_sort_year), (meta?.year ?: item.year)?.let { stringResource(R.string.library_number, it) } ?: unknown)
                            (meta?.albumArtist ?: item.albumArtist)?.takeIf(String::isNotBlank)?.let {
                                DetailLine(stringResource(R.string.library_album_artist), it)
                            }
                            (meta?.track ?: item.track)?.let { DetailLine(stringResource(R.string.library_track_number), stringResource(R.string.library_number, it)) }
                            (meta?.discNumber ?: item.discNumber)?.let { DetailLine(stringResource(R.string.library_disc_number), stringResource(R.string.library_number, it)) }
                            if (localOnly || path != null) {
                                val duration = meta?.durationMs ?: saved?.durationMs
                                val bytes = meta?.sizeBytes ?: saved?.sizeBytes ?: cache?.size
                                val format = meta?.format ?: saved?.displayName?.substringAfterLast('.', "") ?: cache?.format
                                DetailLine(stringResource(R.string.library_file_format), format?.takeIf(String::isNotBlank)?.uppercase() ?: unknown)
                                DetailLine(stringResource(R.string.library_bitrate), meta?.bitRate?.let { stringResource(R.string.library_kbps, it) } ?: unknown)
                                val bitDepth = if (localOnly) meta?.bitDepth else meta?.bitDepth ?: item.bitDepth
                                DetailLine(stringResource(R.string.library_bit_depth), bitDepth?.let { pluralStringResource(R.plurals.library_bits, it, it) } ?: unknown)
                                DetailLine(stringResource(R.string.library_file_size), bytes?.takeIf { it > 0L }?.let { formatBytes(it) } ?: unknown)
                                DetailLine(stringResource(R.string.library_duration), duration?.takeIf { it > 0L }?.let(::formatDuration) ?: unknown)
                            } else {
                                DetailLine(stringResource(R.string.library_original_format), item.suffix?.uppercase() ?: unknown)
                                DetailLine(stringResource(R.string.library_bitrate), item.bitRate?.let { stringResource(R.string.library_kbps, it) } ?: unknown)
                                DetailLine(stringResource(R.string.library_bit_depth), item.bitDepth?.let { pluralStringResource(R.plurals.library_bits, it, it) } ?: unknown)
                                DetailLine(stringResource(R.string.library_file_size), item.size?.let { formatBytes(it) } ?: unknown)
                                DetailLine(stringResource(R.string.library_duration), formatDuration(item.durationMs))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailLine(
    label: String,
    value: String,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = if (onClick != null) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(2f),
        )
        if (onClick != null) {
            Icon(
                painter = painterResource(R.drawable.sym_chevron_right),
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
