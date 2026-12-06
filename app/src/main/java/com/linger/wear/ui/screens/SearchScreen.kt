package com.linger.wear.ui.screens

import android.content.Context
import android.net.Uri
import android.view.HapticFeedbackConstants
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.linger.wear.R
import com.linger.wear.core.design.LingerShapes
import com.linger.wear.core.design.LingerToastBus
import com.linger.wear.core.model.Album
import com.linger.wear.core.model.Artist
import com.linger.wear.core.model.ConnectionState
import com.linger.wear.core.model.Song
import com.linger.wear.data.AppContainer
import com.linger.wear.data.OfflineLibrary
import com.linger.wear.data.image.ArtworkSource
import com.linger.wear.data.network.ActiveSession
import com.linger.wear.data.network.SearchResults
import com.linger.wear.playback.PlaybackEntry
import com.linger.wear.playback.PlaybackOrigin
import com.linger.wear.ui.components.ClockScreenScaffold
import com.linger.wear.ui.components.AlbumRow
import com.linger.wear.ui.components.ArtistRow
import com.linger.wear.ui.components.ArtworkLazyColumn
import com.linger.wear.ui.components.BackToTopButton
import com.linger.wear.ui.components.BackToTopHost
import com.linger.wear.ui.components.NativeCapsuleField
import com.linger.wear.ui.components.rememberListArtworkGate
import com.linger.wear.ui.components.SongRow
import com.linger.wear.ui.components.rememberPlayingSongKey
import com.linger.wear.ui.components.roundScrollPadding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class SearchTab(val labelRes: Int, val promptRes: Int) {
    SONG(R.string.library_tab_songs, R.string.library_search_songs),
    ALBUM(R.string.library_tab_albums, R.string.library_search_albums),
    ARTIST(R.string.library_tab_artists, R.string.library_search_artists),
}

private class ServerSearchRequest(val query: String, val session: ActiveSession)
private data class SearchSnapshot(
    val request: ServerSearchRequest,
    val results: SearchResults = SearchResults(),
    val failureRes: Int? = null,
)

private class LocalSearchRequest(val query: String, val library: OfflineLibrary)
private data class LocalSearchAnswer(
    val request: LocalSearchRequest,
    val entries: List<PlaybackEntry>,
    val results: SearchResults,
)

@Composable
fun SearchScreen(
    container: AppContainer,
    connection: ConnectionState,
    onOpenSong: (PlaybackEntry) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onOpenPlayer: () -> Unit,
) {
    val listState = rememberTransformingLazyColumnState()
    val scope = rememberCoroutineScope()
    val online = connection is ConnectionState.Online
    var query by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf(SearchTab.SONG) }
    var snapshot by remember { mutableStateOf<SearchSnapshot?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val session by container.musicApi.activeSession.collectAsStateWithLifecycle()
    var selected by remember(online, session) { mutableStateOf<PlaybackEntry?>(null) }
    val text = query.trim()
    val onlineRequest = remember(text, session, online, retry) {
        if (online && text.isNotBlank()) session?.let { ServerSearchRequest(text, it) } else null
    }
    val offlineLibrary = if (!online && text.isNotBlank()) {
        container.offlineLibrary.collectAsStateWithLifecycle().value
    } else null
    val localRequest = remember(text, offlineLibrary, online) {
        if (!online && text.isNotBlank()) offlineLibrary?.let { LocalSearchRequest(text, it) } else null
    }
    var localAnswer by remember { mutableStateOf<LocalSearchAnswer?>(null) }
    val unknownAlbum = stringResource(R.string.library_unknown_album)
    val unknownArtist = stringResource(R.string.library_unknown_artist)
    LaunchedEffect(localRequest, unknownAlbum, unknownArtist) {
        if (localRequest == null) {
            localAnswer = null
            return@LaunchedEffect
        }
        delay(150)
        localAnswer = withContext(Dispatchers.Default) {
            val entries = ArrayList<PlaybackEntry>()
            val songs = ArrayList<Song>()
            val albums = LinkedHashMap<String, AlbumMatch>()
            val artists = LinkedHashMap<String, ArtistMatch>()
            for (entry in localRequest.library.entries) {
                ensureActive()
                val song = entry.song
                if (!song.matches(localRequest.query)) continue
                entries.add(entry)
                songs.add(song)
                val albumId = song.albumId
                if (!albumId.isNullOrBlank()) {
                    albums.getOrPut(albumId) { AlbumMatch(song) }.count++
                }
                val artistId = song.artistId
                if (!artistId.isNullOrBlank()) {
                    val match = artists.getOrPut(artistId) { ArtistMatch(song) }
                    if (albumId != null) match.albumIds.add(albumId)
                }
            }
            val albumResults = albums.map { (id, match) ->
                ensureActive()
                val first = match.first
                Album(id, first.album.ifBlank { unknownAlbum }, first.albumArtist.ifBlank { first.artist },
                    first.artistId, first.coverArt, songCount = match.count)
            }.sortedBy { it.name.lowercase() }
            val artistResults = artists.map { (id, match) ->
                ensureActive()
                Artist(id, match.first.artist.ifBlank { unknownArtist }, match.first.coverArt, match.albumIds.size)
            }.sortedBy { it.name.lowercase() }
            LocalSearchAnswer(localRequest, entries, SearchResults(songs, albumResults, artistResults))
        }
    }
    val local = localAnswer?.takeIf { localRequest != null && it.request === localRequest }
    val artworkGate = rememberListArtworkGate(listState)
    val playingId = rememberPlayingSongKey(container)

    val keyboardView = LocalView.current
    val inputMethodManager = remember(keyboardView) {
        keyboardView.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    }

    LaunchedEffect(onlineRequest) {
        snapshot = null
        val request = onlineRequest ?: return@LaunchedEffect
        delay(320)
        try {
            val results = container.musicApi.search(request.query, request.session)
            container.musicRepository.cacheSongs(results.songs, request.session)
            ensureActive()
            snapshot = SearchSnapshot(request, results)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ensureActive()
            snapshot = SearchSnapshot(request, failureRes = R.string.library_search_failed)
        }
    }

    val server = snapshot?.takeIf { it.request === onlineRequest }
    val results = if (online) server?.results else local?.results
    val songs = results?.songs.orEmpty()
    val albums = results?.albums.orEmpty()
    val artists = results?.artists.orEmpty()
    val searching = text.isNotBlank()
    val awaiting = searching && if (online) server == null else local == null
    val tabEmpty = when (tab) {
        SearchTab.SONG -> songs.isEmpty()
        SearchTab.ALBUM -> albums.isEmpty()
        SearchTab.ARTIST -> artists.isEmpty()
    }
    val failureRes = if (online) server?.failureRes else if (local != null &&
        tabEmpty && offlineLibrary?.savedScanFailed == true
    ) R.string.library_downloaded_read_error else null

    fun playAt(index: Int) {
        onOpenPlayer()
        scope.launch {
            if (online) container.playerConnection.playSongs(songs, index)
            else container.playerConnection.playEntries(local?.entries.orEmpty(), index)
        }
    }

    BackToTopHost(listState) { backToTop ->
        ClockScreenScaffold(scrollState = listState) { padding ->
            ArtworkLazyColumn(
                state = listState,
                gate = artworkGate,
                contentPadding = padding.roundScrollPadding(),
                modifier = backToTop.listModifier,
            ) {
                item(key = "top", contentType = "top") { ListTopBar(stringResource(R.string.library_search)) }
                item(key = "field", contentType = "field") {
                    NativeCapsuleField(
                        label = stringResource(tab.promptRes),
                        value = query,
                        onValueChange = { query = it },
                    )
                }
                item(key = "tabs", contentType = "buttons") {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SearchTab.entries.forEach { entry ->
                            Button(
                                onClick = {
                                    keyboardView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    tab = entry
                                    inputMethodManager
                                        ?.hideSoftInputFromWindow(keyboardView.windowToken, 0)
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(30.dp),
                                shape = LingerShapes.pill(),
                                contentPadding = PaddingValues(0.dp),
                                colors = if (entry == tab) {
                                    ButtonDefaults.buttonColors()
                                } else {
                                    ButtonDefaults.filledTonalButtonColors()
                                },
                            ) {
                                Box(
                                    Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        stringResource(entry.labelRes),
                                        maxLines = 1,
                                        textAlign = TextAlign.Center,
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                    }
                }

                if (!online) {
                    item(key = "offline", contentType = "status") {
                        StatusMessage(stringResource(R.string.library_search_offline))
                    }
                }
                if (awaiting) {
                    item(key = "message", contentType = "status") { StatusMessage(stringResource(R.string.library_searching)) }
                } else if (failureRes != null) {
                    item(key = "failure", contentType = "status") {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = stringResource(failureRes),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(6.dp))
                            Button(
                                onClick = {
                                    if (online) retry++ else container.downloadedFileStore.requestRefresh()
                                },
                                modifier = Modifier.widthIn(max = 140.dp).height(34.dp),
                                shape = LingerShapes.pill(),
                                colors = ButtonDefaults.filledTonalButtonColors(),
                                contentPadding = PaddingValues(0.dp),
                            ) { Text(stringResource(R.string.library_retry), maxLines = 1) }
                        }
                    }
                }

                if (searching && !awaiting && failureRes == null && tabEmpty) {
                    item(key = "empty", contentType = "status") { EmptyHint() }
                }
                when (tab) {
                    SearchTab.SONG -> {
                        items(
                            count = songs.size,
                            key = { index -> "song-${songs[index].id}" },
                            contentType = { "song" },
                        ) { index ->
                            val song = songs[index]
                            val entry = local?.entries?.getOrNull(index)
                            val savedUri = entry?.localUri?.takeIf { entry.origin == PlaybackOrigin.SAVED }
                            SongRow(
                                song = song,
                                artwork = container.artworkRepository,
                                coverSource = remember(savedUri) { savedUri?.let { ArtworkSource.Embedded(Uri.parse(it)) } },
                                onClick = { playAt(index) },
                                onLongClick = { selected = entry ?: PlaybackEntry(song) },
                                playingKey = playingId,
                            )
                        }
                    }

                    SearchTab.ALBUM -> {
                        items(
                            count = albums.size,
                            key = { index -> "album-${albums[index].id}" },
                            contentType = { "album" },
                        ) { index ->
                            val album = albums[index]
                            AlbumRow(
                                album = album,
                                artwork = container.artworkRepository,
                                onClick = { onOpenAlbum(album) },
                            )
                        }
                    }

                    SearchTab.ARTIST -> {
                        items(
                            count = artists.size,
                            key = { index -> "artist-${artists[index].id}" },
                            contentType = { "artist" },
                        ) { index ->
                            val artist = artists[index]
                            ArtistRow(
                                artist = artist,
                                artwork = container.artworkRepository,
                                onClick = { onOpenArtist(artist) },
                            )
                        }
                    }
                }
            }
        }

        BackToTopButton(listState, backToTop, artworkGate = artworkGate)

        selected?.let { entry ->
            val deletedDownload = stringResource(R.string.library_deleted_download)
            SongActionSheetHost(
                container = container,
                selected = entry.song,
                onDismiss = { selected = null },
                onOpenSong = { selected = null; onOpenSong(entry) },
                onOpenPlayer = { selected = null; onOpenPlayer() },
                localOnly = !online,
                entryFor = { entry },
                onDelete = entry.localUri?.takeIf { entry.origin == PlaybackOrigin.SAVED }?.let { uri ->
                    { _ ->
                        scope.launch {
                            if (container.audioFileStore.deleteFile(uri).getOrDefault(false)) {
                                container.downloadedFileStore.forget(uri)
                                LingerToastBus.post(deletedDownload)
                            }
                        }
                    }
                },
            )
        }
    }
}

private fun Song.matches(query: String): Boolean =
    title.contains(query, ignoreCase = true) ||
        artist.contains(query, ignoreCase = true) ||
        albumArtist.contains(query, ignoreCase = true) ||
        album.contains(query, ignoreCase = true)

private class AlbumMatch(val first: Song, var count: Int = 0)
private class ArtistMatch(val first: Song, val albumIds: MutableSet<String> = HashSet())

@Composable
private fun StatusMessage(text: String) {
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun EmptyHint() {
    Box(
        Modifier.fillMaxWidth().padding(vertical = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.library_search_no_results),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
