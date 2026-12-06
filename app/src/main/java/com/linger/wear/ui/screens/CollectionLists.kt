package com.linger.wear.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Dialog
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.RadioButton
import androidx.wear.compose.material3.Text
import com.linger.wear.R
import com.linger.wear.core.design.LingerShapes
import com.linger.wear.core.model.Album
import com.linger.wear.core.model.Artist
import com.linger.wear.core.model.ConnectionState
import com.linger.wear.core.model.Genre
import com.linger.wear.core.model.Playlist
import com.linger.wear.data.AppContainer
import com.linger.wear.ui.components.ClockScreenScaffold
import com.linger.wear.ui.components.AlbumRow
import com.linger.wear.ui.components.ArtistRow
import com.linger.wear.ui.components.BackToTopButton
import com.linger.wear.ui.components.BackToTopHost
import com.linger.wear.ui.components.ArtworkLazyColumn
import com.linger.wear.ui.components.rememberListArtworkGate
import com.linger.wear.ui.components.EmptyState
import com.linger.wear.ui.components.GenreRow
import com.linger.wear.ui.components.PlaylistRow
import com.linger.wear.ui.components.SortBarButton
import com.linger.wear.ui.components.roundScrollPadding

private data class CollectionSort(
    val labelRes: Int,
    val field: String,
    val order: String,
    val legacyLabel: String,
)

@Composable
fun PagedAlbumsScreen(
    container: AppContainer,
    connection: ConnectionState,
    onOpenAlbum: (String) -> Unit,
) {
    val listState = rememberTransformingLazyColumnState()
    val artworkGate = rememberListArtworkGate(listState)
    val online = connection is ConnectionState.Online
    val sorts = remember { listOf(
        CollectionSort(R.string.library_sort_name, "name", "ASC", "名称"),
        CollectionSort(R.string.library_artist, "artist", "ASC", "艺术家"),
        CollectionSort(R.string.library_sort_year, "max_year", "DESC", "年份"),
        CollectionSort(R.string.library_sort_added, "recently_added", "DESC", "添加时间"),
    ) }
    var selectedField by remember(sorts) {
        mutableStateOf(
            container.settingsRepository.settings.value.sortOrders["albums"]
                ?.let { stored -> sorts.firstOrNull { it.field == stored || it.legacyLabel == stored }?.field }
                ?: sorts.first().field
        )
    }
    var showSort by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val total = remember { MutableStateFlow<Int?>(null) }
    val totalCount by total.collectAsStateWithLifecycle()
    val sort = sorts.firstOrNull { it.field == selectedField } ?: sorts.first()
    val pages = rememberCatalogPages("albums", container, online, sort.field, sort.order) { repository, _ ->
        Pager(PagingConfig(pageSize = 40)) {
            repository.albumPagingSource(sort.field, sort.order, onTotal = { total.value = it })
        }.flow
    }
    val paging = pages?.collectAsLazyPagingItems()
    val refreshing = online && paging != null &&
        paging.loadState.refresh is androidx.paging.LoadState.Loading && paging.itemCount == 0
    com.linger.wear.core.design.LingerLoadingSwap(
        loading = refreshing,
        label = stringResource(R.string.library_loading_albums),
    ) {

    BackToTopHost(listState) { backToTop ->
        if (!online) {
            OfflineCollection(stringResource(R.string.library_albums))
        } else {
            ClockScreenScaffold(scrollState = listState) { padding ->
                ArtworkLazyColumn(
                    state = listState,
                    gate = artworkGate,
                    contentPadding = padding.roundScrollPadding(),
                    modifier = backToTop.listModifier,
                ) {
                    item(key = "top", contentType = "top") {
                        ListTopBar(stringResource(R.string.library_albums), totalCount?.let { pluralStringResource(R.plurals.library_albums_count, it, it) })
                    }
                    item(key = "sortbar", contentType = "top") {
                        SortBarButton(label = stringResource(sort.labelRes), onClick = { showSort = true })
                    }
                    items(
                        count = paging?.itemCount ?: 0,
                        key = { index -> paging?.peek(index)?.id ?: "album-$index" },
                        contentType = { "album" },
                    ) { index ->
                        val album = paging?.get(index) as? Album ?: return@items
                        AlbumRow(
                            album = album,
                            artwork = container.artworkRepository,
                            onClick = { onOpenAlbum(album.id) },
                        )
                    }
                    if (paging?.loadState?.refresh is androidx.paging.LoadState.Loading) {
                        item(key = "loading", contentType = "status") {
                            Text(
                                stringResource(R.string.library_loading),
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            BackToTopButton(listState, backToTop, artworkGate = artworkGate)
        }
        SortDialog(
            visible = showSort,
            title = stringResource(R.string.library_sort_albums),
            options = sorts,
            selected = sort,
            onSelect = { picked ->
                selectedField = picked.field
                showSort = false
                scope.launch { container.settingsRepository.setSortOrder("albums", picked.field) }
            },
            onDismiss = { showSort = false },
        )
    }
    }
}

@Composable
fun PagedArtistsScreen(
    container: AppContainer,
    connection: ConnectionState,
    onOpenArtist: (String) -> Unit,
) {
    val listState = rememberTransformingLazyColumnState()
    val artworkGate = rememberListArtworkGate(listState)
    val online = connection is ConnectionState.Online
    val sorts = remember { listOf(
        CollectionSort(R.string.library_sort_name, "name", "ASC", "名称"),
        CollectionSort(R.string.library_sort_album_count, "album_count", "DESC", "专辑数"),
        CollectionSort(R.string.library_sort_song_count, "song_count", "DESC", "歌曲数"),
    ) }
    var selectedField by remember(sorts) {
        mutableStateOf(
            container.settingsRepository.settings.value.sortOrders["artists"]
                ?.let { stored -> sorts.firstOrNull { it.field == stored || it.legacyLabel == stored }?.field }
                ?: sorts.first().field
        )
    }
    var showSort by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val total = remember { MutableStateFlow<Int?>(null) }
    val totalCount by total.collectAsStateWithLifecycle()
    val sort = sorts.firstOrNull { it.field == selectedField } ?: sorts.first()
    val pages = rememberCatalogPages("artists", container, online, sort.field, sort.order) { repository, _ ->
        Pager(PagingConfig(pageSize = 40)) {
            repository.artistPagingSource(sort.field, sort.order, onTotal = { total.value = it })
        }.flow
    }
    val paging = pages?.collectAsLazyPagingItems()
    val refreshing = online && paging != null &&
        paging.loadState.refresh is androidx.paging.LoadState.Loading && paging.itemCount == 0
    com.linger.wear.core.design.LingerLoadingSwap(
        loading = refreshing,
        label = stringResource(R.string.library_loading_artists),
    ) {
    BackToTopHost(listState) { backToTop ->
        if (!online) {
            OfflineCollection(stringResource(R.string.library_artists))
        } else {
            ClockScreenScaffold(scrollState = listState) { padding ->
                ArtworkLazyColumn(
                    state = listState,
                    gate = artworkGate,
                    contentPadding = padding.roundScrollPadding(),
                    modifier = backToTop.listModifier,
                ) {
                    item(key = "top", contentType = "top") {
                        ListTopBar(stringResource(R.string.library_artists), totalCount?.let { pluralStringResource(R.plurals.library_artists_count, it, it) })
                    }
                    item(key = "sortbar", contentType = "top") {
                        SortBarButton(label = stringResource(sort.labelRes), onClick = { showSort = true })
                    }
                    items(
                        count = paging?.itemCount ?: 0,
                        key = { index -> paging?.peek(index)?.id ?: "artist-$index" },
                        contentType = { "artist" },
                    ) { index ->
                        val artist = paging?.get(index) as? Artist ?: return@items
                        ArtistRow(
                            artist = artist,
                            artwork = container.artworkRepository,
                            onClick = { onOpenArtist(artist.id) },
                        )
                    }
                }
            }
            BackToTopButton(listState, backToTop, artworkGate = artworkGate)
        }
        SortDialog(
            visible = showSort,
            title = stringResource(R.string.library_sort_artists),
            options = sorts,
            selected = sort,
            onSelect = { picked ->
                selectedField = picked.field
                showSort = false
                scope.launch { container.settingsRepository.setSortOrder("artists", picked.field) }
            },
            onDismiss = { showSort = false },
        )
    }
    }
}

@Composable
fun PagedGenresScreen(
    container: AppContainer,
    connection: ConnectionState,
    onOpenGenre: (String) -> Unit,
) {
    val listState = rememberTransformingLazyColumnState()
    val online = connection is ConnectionState.Online
    val sorts = remember { listOf(
        CollectionSort(R.string.library_sort_name, "name", "ASC", "名称"),
        CollectionSort(R.string.library_sort_song_count, "song_count", "DESC", "歌曲数"),
        CollectionSort(R.string.library_sort_album_count, "album_count", "DESC", "专辑数"),
    ) }
    var selectedField by remember(sorts) {
        mutableStateOf(
            container.settingsRepository.settings.value.sortOrders["genres"]
                ?.let { stored -> sorts.firstOrNull { it.field == stored || it.legacyLabel == stored }?.field }
                ?: sorts.first().field
        )
    }
    var showSort by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val total = remember { MutableStateFlow<Int?>(null) }
    val totalCount by total.collectAsStateWithLifecycle()
    val sort = sorts.firstOrNull { it.field == selectedField } ?: sorts.first()
    val pages = rememberCatalogPages("genres", container, online, sort.field, sort.order) { repository, _ ->
        Pager(PagingConfig(pageSize = 40)) {
            repository.genrePagingSource(sort.field, sort.order, onTotal = { total.value = it })
        }.flow
    }
    val paging = pages?.collectAsLazyPagingItems()
    val refreshing = online && paging != null &&
        paging.loadState.refresh is androidx.paging.LoadState.Loading && paging.itemCount == 0
    com.linger.wear.core.design.LingerLoadingSwap(
        loading = refreshing,
        label = stringResource(R.string.library_loading_genres),
    ) {
    BackToTopHost(listState) { backToTop ->
        if (!online) {
            OfflineCollection(stringResource(R.string.library_genres))
        } else {
            ClockScreenScaffold(scrollState = listState) { padding ->
                TransformingLazyColumn(
                    state = listState,
                    contentPadding = padding.roundScrollPadding(),
                    modifier = backToTop.listModifier,
                ) {
                    item(key = "top", contentType = "top") {
                        ListTopBar(stringResource(R.string.library_genres), totalCount?.let { pluralStringResource(R.plurals.library_genres_count, it, it) })
                    }
                    item(key = "sortbar", contentType = "top") {
                        SortBarButton(label = stringResource(sort.labelRes), onClick = { showSort = true })
                    }
                    items(
                        count = paging?.itemCount ?: 0,
                        key = { index -> paging?.peek(index)?.name ?: "genre-$index" },
                        contentType = { "genre" },
                    ) { index ->
                        val genre = paging?.get(index) as? Genre ?: return@items
                        GenreRow(genre = genre, onClick = { onOpenGenre(genre.name) })
                    }
                }
            }
            BackToTopButton(listState, backToTop)
        }
        SortDialog(
            visible = showSort,
            title = stringResource(R.string.library_sort_genres),
            options = sorts,
            selected = sort,
            onSelect = { picked ->
                selectedField = picked.field
                showSort = false
                scope.launch { container.settingsRepository.setSortOrder("genres", picked.field) }
            },
            onDismiss = { showSort = false },
        )
    }
    }
}

@Composable
fun PlaylistsScreen(
    container: AppContainer,
    connection: ConnectionState,
    onOpenPlaylist: (String) -> Unit,
) {
    val listState = rememberTransformingLazyColumnState()
    val session = com.linger.wear.ui.components.LocalArtworkSession.current
    val account = session?.artworkServerId
    var playlists by remember(account) { mutableStateOf<List<Playlist>>(emptyList()) }
    var loading by remember(account) { mutableStateOf(false) }
    val online = connection is ConnectionState.Online && account != null
    val offlinePlaylists = if (!online) {
        val cachedFlow = remember(container) { container.collectionCache.offlinePlaylists() }
        val cached by cachedFlow.collectAsStateWithLifecycle(initialValue = null)
        cached
    } else null
    val shown = if (online) playlists else offlinePlaylists.orEmpty()
    LaunchedEffect(online, session) {
        if (!online) return@LaunchedEffect
        loading = true
        playlists = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            try {
                container.musicRepository.playlists().sortedBy { it.name.lowercase() }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
        }
        loading = false
    }
    com.linger.wear.core.design.LingerLoadingSwap(
        loading = if (online) loading && playlists.isEmpty() else offlinePlaylists == null,
        label = stringResource(R.string.library_loading_playlists),
    ) {
    BackToTopHost(listState) { backToTop ->
        if (!online && shown.isEmpty()) {
            Column(Modifier.fillMaxSize()) {
                ListTopBar(stringResource(R.string.library_playlists))
                EmptyState(stringResource(R.string.library_no_cached_playlists))
            }
        } else {
            ClockScreenScaffold(scrollState = listState) { padding ->
                TransformingLazyColumn(
                    state = listState,
                    contentPadding = padding.roundScrollPadding(),
                    modifier = backToTop.listModifier,
                ) {
                    item(key = "top", contentType = "top") {
                        ListTopBar(
                            stringResource(R.string.library_playlists),
                            if (online && loading) stringResource(R.string.library_loading) else pluralStringResource(R.plurals.library_playlists_count, shown.size, shown.size),
                        )
                    }
                    items(
                        count = shown.size,
                        key = { index -> shown[index].id },
                        contentType = { "playlist" },
                    ) { index ->
                        val playlist = shown[index]
                        PlaylistRow(
                            playlist = playlist,
                            onClick = { onOpenPlaylist(playlist.id) },
                        )
                    }
                }
            }
            BackToTopButton(listState, backToTop)
        }
    }
    }
}

@Composable
private fun OfflineCollection(title: String) {
    Column(Modifier.fillMaxSize()) {
        ListTopBar(title)
        EmptyState(
            title = stringResource(R.string.library_offline),
            message = stringResource(R.string.library_catalog_needs_server),
        )
    }
}

@Composable
private fun SortDialog(
    visible: Boolean,
    title: String,
    options: List<CollectionSort>,
    selected: CollectionSort,
    onSelect: (CollectionSort) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(visible = visible, onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp)
                .padding(top = 24.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            options.forEach { option ->
                RadioButton(
                    selected = option == selected,
                    onSelect = { onSelect(option) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = LingerShapes.pill(),
                ) {
                    Text(stringResource(option.labelRes))
                }
            }
        }
    }
}
