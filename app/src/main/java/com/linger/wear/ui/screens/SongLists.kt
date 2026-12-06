package com.linger.wear.ui.screens

import android.Manifest
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.Dialog
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.RadioButton
import androidx.wear.compose.material3.Text
import com.linger.wear.R
import com.linger.wear.core.design.LingerShapes
import com.linger.wear.core.design.LingerToastBus
import com.linger.wear.core.model.ConnectionState
import com.linger.wear.core.model.LocalKind
import com.linger.wear.core.model.Song
import androidx.core.content.ContextCompat
import com.linger.wear.data.AppContainer
import com.linger.wear.data.image.ArtworkSource
import com.linger.wear.data.download.CacheCollection
import com.linger.wear.data.download.TransferPause
import com.linger.wear.data.download.TransferProgress
import com.linger.wear.data.download.TransferStage
import com.linger.wear.playback.PlaybackEntry
import com.linger.wear.playback.PlaybackOrigin
import com.linger.wear.core.design.ConfirmDialog
import java.util.UUID
import com.linger.wear.ui.components.ClockScreenScaffold
import com.linger.wear.ui.components.BackToTopButton
import com.linger.wear.ui.components.BackToTopHost
import com.linger.wear.ui.components.ArtworkLazyColumn
import com.linger.wear.ui.components.rememberListArtworkGate
import com.linger.wear.ui.components.EmptyState
import com.linger.wear.ui.components.IconPillButton
import com.linger.wear.ui.components.ROW_PROGRESS_FINISH_MS
import com.linger.wear.ui.components.SortBarButton
import com.linger.wear.ui.components.SongActionSheet
import com.linger.wear.ui.components.SongRow
import com.linger.wear.ui.components.SongSheetMode
import com.linger.wear.ui.components.formatTotalDuration
import com.linger.wear.ui.components.rememberPlayingSongKey
import com.linger.wear.ui.components.roundScrollPadding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch

private var mediaPermissionAsked = false

data class SongSort(val labelRes: Int, val field: String, val order: String, val legacyLabel: String)

private const val SONGS_SORT_KEY = "songs"

object SongSorts {
    val Title = SongSort(R.string.library_sort_title, "title", "ASC", "标题")
    val Artist = SongSort(R.string.library_artist, "artist", "ASC", "艺术家")
    val Album = SongSort(R.string.library_album, "album", "ASC", "专辑")
    val Added = SongSort(R.string.library_sort_added, "createdAt", "DESC", "添加时间")
    val all = listOf(Title, Artist, Album, Added)
}

@Composable
fun PagedSongsScreen(
    container: AppContainer,
    connection: ConnectionState,
    title: String,
    onOpenSong: (Song) -> Unit,
    onOpenPlayer: () -> Unit,
    modifier: Modifier = Modifier,
    filters: Map<String, String> = emptyMap(),
    initialSort: SongSort = SongSorts.Title,
    showSort: Boolean = true,
) {
    val listState = rememberTransformingLazyColumnState()
    val artworkGate = rememberListArtworkGate(listState)
    val scope = rememberCoroutineScope()
    val online = connection is ConnectionState.Online
    var sort by remember(initialSort) {
        mutableStateOf(
            container.settingsRepository.settings.value.sortOrders[SONGS_SORT_KEY]?.let { stored ->
                SongSorts.all.firstOrNull { it.field == stored || it.legacyLabel == stored }
            } ?: initialSort
        )
    }
    var showSortDialog by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Song?>(null) }
    val total = remember { kotlinx.coroutines.flow.MutableStateFlow<Int?>(null) }
    val totalCount by total.collectAsStateWithLifecycle()
    val playingId = rememberPlayingSongKey(container)

    val pages = rememberCatalogPages("songs", container, online, sort.field, sort.order, filters) { repository, query ->
        val field = sort.field
        val order = sort.order
        Pager(PagingConfig(pageSize = 50, prefetchDistance = 30, enablePlaceholders = false)) {
            repository.songPagingSource(field, order, query, onTotal = { total.value = it })
        }.flow
    }
    val paging = pages?.collectAsLazyPagingItems()
    val refreshing = online && paging != null &&
        paging.loadState.refresh is androidx.paging.LoadState.Loading && paging.itemCount == 0

    com.linger.wear.core.design.LingerLoadingSwap(
        loading = refreshing,
        modifier = modifier,
        label = stringResource(R.string.library_loading_songs),
    ) {
    BackToTopHost(listState) { backToTop ->
        if (!online) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                ListTopBar(title)
                EmptyState(
                    title = stringResource(R.string.library_offline),
                    message = stringResource(R.string.library_catalog_needs_server),
                )
            }
        } else {
            ClockScreenScaffold(scrollState = listState) { padding ->
                ArtworkLazyColumn(
                    state = listState,
                    gate = artworkGate,
                    contentPadding = padding.roundScrollPadding(),
                    modifier = backToTop.listModifier,
                ) {
                    item(key = "top", contentType = "top") {
                        ListTopBar(title = title, subtitle = totalCount?.let { songsLabel(it) })
                    }
                    if (showSort) {
                        item(key = "sortbar", contentType = "top") {
                            SortBarButton(
                                label = stringResource(sort.labelRes),
                                onClick = { showSortDialog = true },
                            )
                        }
                    }
                    if (paging != null) {
                        items(
                            count = paging.itemCount,
                            key = { index -> paging.peek(index)?.id ?: "loading-$index" },
                            contentType = { "song" },
                        ) { index ->
                            val song = paging[index]
                            if (song != null) {
                                SongRow(
                                    song = song,
                                    artwork = container.artworkRepository,
                                    onClick = {
                                        val snapshot = paging.itemSnapshotList.items
                                        onOpenPlayer()
                                        scope.launch {
                                            val start = if (snapshot.getOrNull(index)?.id == song.id) index else {
                                                withContext(Dispatchers.Default) { snapshot.indexOfFirst { it.id == song.id } }
                                            }
                                            container.playerConnection.playSongs(
                                                snapshot.ifEmpty { listOf(song) },
                                                start.coerceAtLeast(0),
                                            )
                                        }
                                    },
                                    onLongClick = { selected = song },
                                    playingKey = playingId,
                                )
                            }
                        }
                        if (paging.loadState.append is androidx.paging.LoadState.Loading ||
                            paging.loadState.refresh is androidx.paging.LoadState.Loading
                        ) {
                            item(key = "loading", contentType = "status") {
                                Box(
                                    Modifier.fillMaxWidth().padding(12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        stringResource(R.string.library_loading),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        if (paging.loadState.append is androidx.paging.LoadState.Error) {
                            item(key = "retry", contentType = "button") {
                                Button(
                                    onClick = { paging.retry() },
                                    shape = LingerShapes.pill(),
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(stringResource(R.string.library_load_retry)) }
                            }
                        }
                    }
                }
            }
            BackToTopButton(listState, backToTop, artworkGate = artworkGate)
        }

        SongActionSheetHost(
            container = container,
            selected = selected,
            onDismiss = { selected = null },
            onOpenSong = { song -> selected = null; onOpenSong(song) },
            onOpenPlayer = { selected = null; onOpenPlayer() },
        )
        SongSortDialog(
            visible = showSortDialog,
            current = sort,
            onSelect = { picked ->
                sort = picked
                showSortDialog = false
                scope.launch {
                    container.settingsRepository.setSortOrder(SONGS_SORT_KEY, picked.field)
                }
            },
            onDismiss = { showSortDialog = false },
        )
    }
    }
}

enum class SongOrder(val labelRes: Int) {
    ADDED(R.string.library_sort_added),
    TITLE(R.string.library_sort_title),
}

private fun List<Song>.ordered(
    order: SongOrder,
    unknownTitle: String,
    checkActive: (() -> Unit)? = null,
): List<Song> {
    fun Song.sortTitle() = if (hasGeneratedTitle || title.isBlank()) unknownTitle else title
    val compare = when (order) {
        SongOrder.TITLE -> Comparator<Song> { a, b ->
            String.CASE_INSENSITIVE_ORDER.compare(a.sortTitle(), b.sortTitle())
        }
        SongOrder.ADDED -> Comparator<Song> { a, b ->
            (b.starredAt ?: b.createdAt ?: 0L).compareTo(a.starredAt ?: a.createdAt ?: 0L)
        }
    }
    if (checkActive == null) return sortedWith(compare)
    var comparisons = 0
    return sortedWith { a, b ->
        if (++comparisons and 255 == 0) checkActive()
        compare.compare(a, b)
    }
}

private enum class FavoritePlaybackAction { LIST, SONG, NEXT }

private data class FavoritePlaybackRequest(val songId: String, val action: FavoritePlaybackAction)

private data class SortedSongs(
    val input: List<Song>,
    val order: SongOrder,
    val unknownTitle: String,
    val rows: List<Song>,
)

@Composable
fun StaticSongsScreen(
    container: AppContainer,
    title: String,
    songs: List<Song>,
    onOpenSong: (Song) -> Unit,
    onOpenPlayer: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    emptyMessage: String? = stringResource(R.string.library_no_songs),
    excludeTopBar: Boolean = false,
    leadingContent: (@Composable () -> Unit)? = null,
    localOnlyActions: Boolean = false,
    onDeleteSong: ((Song) -> Unit)? = null,
    sortable: Boolean = false,
    progressById: Map<String, Float> = emptyMap(),
    pendingIds: Set<String> = emptySet(),
    onPendingLongClick: ((String) -> Unit)? = null,
    entryFor: (Song) -> PlaybackEntry = { PlaybackEntry(it) },
    savedUriFor: (Song) -> String? = { null },
    useInputOrder: Boolean = false,
    sortKey: String? = null,
    savedSongsPage: Boolean = false,
    downloadTaskIds: Map<String, UUID> = emptyMap(),
    sortActions: (@Composable (String, () -> Unit) -> Unit)? = null,
    allowDuplicateSongs: Boolean = false,
    syncing: Boolean? = null,
    syncFailed: Boolean = false,
) {
    val listState = rememberTransformingLazyColumnState()
    val artworkGate = rememberListArtworkGate(listState)
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<Song?>(null) }
    var order by remember(sortKey) {
        mutableStateOf(
            container.settingsRepository.settings.value.sortOrders[sortKey]?.let { name ->
                SongOrder.entries.firstOrNull { it.name == name }
            } ?: SongOrder.ADDED
        )
    }
    var showOrder by remember { mutableStateOf(false) }
    val playingKey = rememberPlayingSongKey(container, savedSongsPage)
    val unknownTitle = stringResource(R.string.library_unknown_song)
    val backgroundSort = !useInputOrder && songs.size > 128
    var sorted by remember { mutableStateOf<SortedSongs?>(null) }
    LaunchedEffect(songs, order, unknownTitle, backgroundSort) {
        sorted = if (backgroundSort) {
            withContext(Dispatchers.Default) {
                ensureActive()
                SortedSongs(songs, order, unknownTitle, songs.ordered(order, unknownTitle) { ensureActive() })
            }
        } else null
    }
    val lastSort = sorted?.takeIf { it.input == songs }
    val currentSort = lastSort?.takeIf { it.order == order && it.unknownTitle == unknownTitle }
    val shown = if (backgroundSort) currentSort?.rows ?: lastSort?.rows.orEmpty() else {
        remember(songs, order, useInputOrder, unknownTitle) {
            if (useInputOrder) songs else songs.ordered(order, unknownTitle)
        }
    }
    val sortPending = backgroundSort && currentSort == null
    val playsNext = stringResource(R.string.library_plays_next)
    val songMissing = stringResource(R.string.library_song_missing)
    var pendingPlayback by remember { mutableStateOf<FavoritePlaybackRequest?>(null) }
    var playListJob by remember { mutableStateOf<Job?>(null) }

    fun playListAt(index: Int) {
        if (shown[index].id in pendingIds) return
        onOpenPlayer()
        playListJob?.cancel()
        playListJob = scope.launch {
            val (entries, start) = withContext(Dispatchers.Default) {
                val entries = ArrayList<PlaybackEntry>(shown.size)
                var start = 0
                shown.forEachIndexed { position, song ->
                    ensureActive()
                    if (position == index) start = entries.size
                    if (song.id !in pendingIds) entries.add(entryFor(song))
                }
                entries to start
            }
            container.playerConnection.playEntries(entries, start)
        }
    }

    fun playFavorite(request: FavoritePlaybackRequest) {
        val start = shown.indexOfFirst { it.id == request.songId }
        val freshSong = shown.getOrNull(start)
        if (freshSong == null) {
            LingerToastBus.post(songMissing)
            return
        }
        when (request.action) {
            FavoritePlaybackAction.NEXT -> container.playerConnection.playNext(entryFor(freshSong), playsNext)
            FavoritePlaybackAction.LIST -> playListAt(start)
            FavoritePlaybackAction.SONG -> {
                playListJob?.cancel()
                onOpenPlayer()
                scope.launch { container.playerConnection.playEntries(listOf(entryFor(freshSong))) }
            }
        }
    }

    LaunchedEffect(syncing, syncFailed, sortPending, pendingPlayback) {
        val request = pendingPlayback ?: return@LaunchedEffect
        if (syncing == true || (sortPending && syncing == false && !syncFailed)) return@LaunchedEffect
        pendingPlayback = null
        if (syncing == false && !syncFailed) playFavorite(request)
    }

    BackToTopHost(listState, modifier = modifier) { backToTop ->
        ClockScreenScaffold(scrollState = listState) { padding ->
            ArtworkLazyColumn(
                state = listState,
                gate = artworkGate,
                contentPadding = padding.roundScrollPadding(),
                modifier = backToTop.listModifier,
            ) {
                if (!excludeTopBar) {
                    item(key = "top", contentType = "top") {
                        ListTopBar(title = title, subtitle = subtitle, syncing = syncing)
                    }
                }
                leadingContent?.let { content ->
                    item(key = "leading", contentType = "leading") { content() }
                }
                if (sortable) {
                    item(key = "sortbar", contentType = "top") {
                        val label = stringResource(order.labelRes)
                        if (sortActions == null) SortBarButton(label = label, onClick = { showOrder = true })
                        else sortActions(label) { showOrder = true }
                    }
                }
                if (emptyMessage != null && songs.isEmpty() && progressById.isEmpty() && downloadTaskIds.isEmpty()) {
                    item(key = "empty", contentType = "status") {
                        Text(
                            text = emptyMessage,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(20.dp),
                        )
                    }
                }
                items(
                    count = shown.size,
                    key = { index -> if (allowDuplicateSongs) "song:$index:${shown[index].id}" else shown[index].id },
                    contentType = { "song" },
                ) { index ->
                    val song = shown[index]
                    val savedUri = savedUriFor(song)
                    val taskId = downloadTaskIds[song.id]
                    val completedProgress = progressById[song.id]
                    val progress: (@Composable () -> Float?)? = if (completedProgress == null && taskId == null) null else {
                        { completedProgress ?: taskId?.let { rememberDownloadProgress(it) } }
                    }
                    SongRow(
                        song = song,
                        artwork = container.artworkRepository,
                        coverSource = remember(savedUri) {
                            savedUri?.let { ArtworkSource.Embedded(Uri.parse(it)) }
                        },
                        onClick = {
                            if (syncing == true) {
                                pendingPlayback = FavoritePlaybackRequest(song.id, FavoritePlaybackAction.LIST)
                            } else {
                                playListAt(index)
                            }
                        },
                        onLongClick = if (song.id in pendingIds) {
                            onPendingLongClick?.let { cancel -> { cancel(song.id) } }
                        } else ({ selected = song }),
                        progress = progress,
                        playingKey = playingKey,
                        rowPlayingKey = if (savedSongsPage) savedUri else song.id,
                        downloadCompleted = completedProgress != null,
                    )
                }
            }
        }
        BackToTopButton(listState, backToTop, artworkGate = artworkGate)
        SongActionSheetHost(
            container = container,
            selected = selected,
            onDismiss = { selected = null },
            onOpenSong = { song -> selected = null; onOpenSong(song) },
            onOpenPlayer = { selected = null; onOpenPlayer() },
            localOnly = localOnlyActions,
            onDelete = onDeleteSong,
            entryFor = entryFor,
            onDeferredPlay = if (syncing == true) {
                { song, next ->
                    pendingPlayback = FavoritePlaybackRequest(
                        song.id, if (next) FavoritePlaybackAction.NEXT else FavoritePlaybackAction.SONG,
                    )
                }
            } else null,
        )
        OrderDialog(
            visible = showOrder,
            current = order,
            onSelect = { picked ->
                order = picked
                showOrder = false
                if (sortKey != null) {
                    scope.launch {
                        container.settingsRepository.setSortOrder(sortKey, picked.name)
                    }
                }
            },
            onDismiss = { showOrder = false },
        )
    }
}

@Composable
private fun OrderDialog(
    visible: Boolean,
    current: SongOrder,
    onSelect: (SongOrder) -> Unit,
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
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.library_sort_by), style = MaterialTheme.typography.titleSmall)
            SongOrder.entries.forEach { option ->
                RadioButton(
                    selected = option == current,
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

@Composable
private fun rememberDownloadProgress(taskId: UUID): Float {
    val taskKey = remember(taskId) { taskId.toString() }
    val flow = remember(taskKey) {
        TransferProgress.jobs.mapNotNull { it[taskKey]?.ringProgress() }.distinctUntilChanged()
    }
    return key(taskId) {
        flow.collectAsStateWithLifecycle(
            initialValue = TransferProgress.jobs.value[taskKey]?.ringProgress() ?: 0f,
        ).value
    }
}

private fun com.linger.wear.data.download.TransferJob.ringProgress(): Float = when (stage) {
    TransferStage.QUEUED, TransferStage.CONNECTING -> 0f
    TransferStage.TRANSFERRING -> fraction ?: 0f
    TransferStage.FINALIZING -> 1f
}

@Composable
fun DownloadedSongsScreen(
    container: AppContainer,
    onOpenSong: (Song) -> Unit,
    onOpenPlayer: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = container.downloadedFileStore
    val snapshot by store.snapshots.collectAsStateWithLifecycle()
    val files = snapshot.files.orEmpty()
    val scanning = snapshot.files == null && !snapshot.failed
    val transfers by TransferProgress.downloads.collectAsStateWithLifecycle()
    var cancelTask by remember { mutableStateOf<UUID?>(null) }
    val latestCancelTask by androidx.compose.runtime.rememberUpdatedState(cancelTask)
    DisposableEffect(Unit) {
        onDispose { latestCancelTask?.let { TransferPause.resume(it) } }
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { store.requestRefresh() }
    LaunchedEffect(Unit) {
        if (mediaPermissionAsked) return@LaunchedEffect
        mediaPermissionAsked = true
        val permission = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (ContextCompat.checkSelfPermission(context, permission) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { launcher.launch(permission) }
        }
    }
    val savedById = remember(files) { files.associateBy { it.song.id } }
    val incoming = remember(transfers) {
        transfers.entries.associateBy { it.value.id }
    }
    val downloadTaskIds = remember(incoming) { incoming.mapValues { it.value.key } }
    var settling by remember { mutableStateOf<Map<String, Song>>(emptyMap()) }
    var finishing by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(Unit) {
        TransferProgress.saved.collect { song ->
            settling = settling + (song.id to song)
            finishing = finishing + song.id
            launch {
                delay(ROW_PROGRESS_FINISH_MS + 120L)
                finishing = finishing - song.id
                delay(15_000L - ROW_PROGRESS_FINISH_MS - 120L)
                settling = settling - song.id
            }
        }
    }
    val settlingSongs = remember(settling, savedById, incoming) {
        settling.values.filter { it.id !in savedById && it.id !in incoming }
    }
    val progressById = remember(finishing) { finishing.associateWith { 1f } }
    val songs = remember(files, incoming, savedById, settlingSongs) {
        files.map { it.song } + incoming.values.map { it.value }.filter { it.id !in savedById } + settlingSongs
    }
    val totalMs = remember(files) { files.sumOf { it.song.durationMs } }
    val deleted = stringResource(R.string.library_deleted)
    com.linger.wear.core.design.LingerLoadingSwap(
        loading = scanning,
        label = stringResource(R.string.library_loading_downloaded),
    ) {
        StaticSongsScreen(
            container = container,
            title = stringResource(R.string.library_downloaded),
            subtitle = downloadedSubtitle(files.size, totalMs, incoming.size),
            songs = songs,
            onOpenSong = onOpenSong,
            onOpenPlayer = onOpenPlayer,
            emptyMessage = if (snapshot.failed) stringResource(R.string.library_downloaded_read_error) else stringResource(R.string.library_no_downloaded),
            localOnlyActions = true,
            sortable = true,
            sortKey = "downloaded",
            savedSongsPage = true,
            progressById = progressById,
            downloadTaskIds = downloadTaskIds,
            pendingIds = (incoming.keys - savedById.keys) + settlingSongs.map { it.id },
            onPendingLongClick = { id ->
                val task = downloadTaskIds[id]
                if (task != null) {
                    TransferPause.pause(task)
                    cancelTask = task
                }
            },
            entryFor = { song ->
                savedById[song.id]?.savedEntry(fromSavedSongsPage = true) ?: PlaybackEntry(song, PlaybackOrigin.SAVED)
            },
            savedUriFor = { savedById[it.id]?.uri },
            onDeleteSong = { song ->
                val file = files.firstOrNull { it.song.id == song.id }
                scope.launch {
                    if (file != null && container.audioFileStore.deleteFile(file.uri).getOrDefault(false)) {
                        store.forget(file.uri)
                        LingerToastBus.post(deleted)
                    }
                }
            },
        )
    }
    val confirming = cancelTask
    ConfirmDialog(
        visible = confirming != null,
        title = stringResource(R.string.library_cancel_download),
        message = null,
        onConfirm = {
            val task = confirming
            cancelTask = null
            if (task != null) {
                container.applicationScope.launch { container.downloadManager.cancel(task) }
            }
        },
        onDismissRequest = {
            confirming?.let { TransferPause.resume(it) }
            cancelTask = null
        },
    )
}

@Composable
fun CachedSongsScreen(
    container: AppContainer,
    onOpenSong: (Song) -> Unit,
    onOpenPlayer: () -> Unit,
) {
    val result = key(container) {
        val songsFlow = remember { container.musicRepository.observeCachedSongs() }
        songsFlow.collectAsStateWithLifecycle(initialValue = null).value
    }
    com.linger.wear.core.design.LingerLoadingSwap(
        loading = result == null,
        label = stringResource(R.string.library_loading_cached),
    ) {
        val songs = result ?: return@LingerLoadingSwap
        StaticSongsScreen(
            container = container,
            title = stringResource(R.string.library_cached),
            subtitle = songsLabel(songs.size),
            songs = songs,
            onOpenSong = onOpenSong,
            onOpenPlayer = onOpenPlayer,
            emptyMessage = stringResource(R.string.library_no_cached),
            sortable = true,
            sortKey = "cached",
            entryFor = { PlaybackEntry(it, PlaybackOrigin.CACHED) },
        )
    }
}

private enum class FavoriteSync { SYNCING, COMPLETE, FAILED }

private data class OnlineFavorites(val songs: List<Song>, val sync: FavoriteSync, val totalMs: Long)

@Composable
fun FavoritesScreen(
    container: AppContainer,
    connection: ConnectionState,
    onOpenSong: (Song) -> Unit,
    onOpenPlayer: () -> Unit,
) {
    val online = connection is ConnectionState.Online
    val artworkSession = com.linger.wear.ui.components.LocalArtworkSession.current
    val onlineFavorites = if (online && artworkSession != null) key(container, artworkSession.artworkServerId) {
        val sync = remember { MutableStateFlow(FavoriteSync.SYNCING) }
        val favoritesFlow = remember {
            channelFlow {
                sync.collectLatest { status ->
                    container.musicRepository.observeFavoriteSongs().distinctUntilChanged().collect { songs ->
                        val totalMs = if (status == FavoriteSync.COMPLETE) songs.sumOf { it.durationMs } else 0L
                        send(OnlineFavorites(songs, status, totalMs))
                    }
                }
            }.flowOn(Dispatchers.Default)
        }
        LaunchedEffect(sync, artworkSession) {
            sync.value = FavoriteSync.SYNCING
            sync.value = try {
                container.musicRepository.loadFavoritesFromServer()
                FavoriteSync.COMPLETE
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                FavoriteSync.FAILED
            }
        }
        favoritesFlow.collectAsStateWithLifecycle(
            initialValue = remember { OnlineFavorites(emptyList(), FavoriteSync.SYNCING, 0L) },
        ).value
    } else null
    val offlineFavorites = if (!online) key(container) {
        val favoritesFlow = remember { container.collectionCache.offlineFavorites() }
        favoritesFlow.collectAsStateWithLifecycle(initialValue = null).value
    } else null
    val content: @Composable () -> Unit = favoritesContent@{
        val favorites = onlineFavorites?.songs ?: offlineFavorites?.songs ?: return@favoritesContent
        val snapshot = remember(favorites) { CacheCollection(songs = favorites) }
        val offlineEntries = offlineFavorites?.entries.orEmpty()
        val offlineById = remember(offlineEntries) { offlineEntries.associateBy { it.song.id } }
        val songs = if (online) favorites else remember(offlineEntries) { offlineEntries.map { it.song } }
        val sync = onlineFavorites?.sync
        StaticSongsScreen(
            container = container,
            title = stringResource(R.string.library_favorites),
            subtitle = onlineFavorites?.let { result ->
                when (result.sync) {
                    FavoriteSync.COMPLETE -> stringResource(
                        R.string.library_metadata_pair,
                        songsLabel(result.songs.size),
                        formatTotalDuration(result.totalMs),
                    )
                    FavoriteSync.FAILED -> stringResource(R.string.library_sync_failed)
                    FavoriteSync.SYNCING -> null
                }
            },
            songs = songs,
            onOpenSong = onOpenSong,
            onOpenPlayer = onOpenPlayer,
            emptyMessage = when {
                !online -> stringResource(R.string.library_no_cached_favorites)
                sync == FavoriteSync.COMPLETE -> stringResource(R.string.library_no_favorites)
                else -> null
            },
            sortable = true,
            sortKey = "favorites",
            entryFor = { offlineById[it.id] ?: PlaybackEntry(it) },
            sortActions = { label, sort ->
                CollectionCacheActions(container.collectionCache, snapshot, online, label, sort)
            },
            syncing = sync?.let { it == FavoriteSync.SYNCING },
            syncFailed = sync == FavoriteSync.FAILED,
        )
    }
    if (online) {
        content()
    } else {
        com.linger.wear.core.design.LingerLoadingSwap(
            loading = offlineFavorites == null,
            label = stringResource(R.string.library_loading_favorites),
        ) { content() }
    }
}

@Composable
fun ListTopBar(
    title: String,
    subtitle: String? = null,
    trailing: String? = null,
    onTrailing: (() -> Unit)? = null,
    syncing: Boolean? = null,
    animateTitle: Boolean = false,
) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (onTrailing != null) 34.dp else 0.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (animateTitle) {
                SequentialListTitle(title)
            } else {
                ListTitle(title)
            }
            if (syncing != null) {
                AnimatedContent(
                    targetState = syncing,
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                    transitionSpec = {
                        (fadeIn(tween(150, delayMillis = 130)) togetherWith fadeOut(tween(130)))
                            .using(null)
                    },
                    label = "list-sync-subtitle",
                ) { pending ->
                    ListSubtitle(if (pending) stringResource(R.string.library_syncing) else subtitle.orEmpty())
                }
            } else if (!subtitle.isNullOrBlank()) {
                ListSubtitle(subtitle)
            }
        }
        if (trailing != null && onTrailing != null) {
            Box(Modifier.align(Alignment.CenterEnd)) {
                IconPillButton(
                    iconRes = R.drawable.sym_sort,
                    contentDescription = stringResource(R.string.library_sorted_by, trailing),
                    onClick = onTrailing,
                )
            }
        }
    }
}

internal const val LIST_TITLE_FADE_OUT_MS = 180
internal const val LIST_TITLE_FADE_IN_MS = 200

@Composable
private fun SequentialListTitle(title: String) {
    val alpha = remember { Animatable(1f) }
    var displayed by remember { mutableStateOf(title) }
    LaunchedEffect(title) {
        if (title != displayed) {
            alpha.animateTo(0f, tween(LIST_TITLE_FADE_OUT_MS))
            displayed = title
        }
        if (alpha.value != 1f) alpha.animateTo(1f, tween(LIST_TITLE_FADE_IN_MS))
    }
    ListTitle(displayed, Modifier.graphicsLayer { this.alpha = alpha.value })
}

@Composable
private fun ListTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.titleSmall,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun ListSubtitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun SongSortDialog(
    visible: Boolean,
    current: SongSort,
    onSelect: (SongSort) -> Unit,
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
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.library_sort_by), style = MaterialTheme.typography.titleSmall)
            SongSorts.all.forEach { option ->
                RadioButton(
                    selected = option == current,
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

@Composable
fun SongActionSheetHost(
    container: AppContainer,
    selected: Song?,
    onDismiss: () -> Unit,
    onOpenSong: (Song) -> Unit,
    onOpenPlayer: () -> Unit,
    localOnly: Boolean = false,
    onDelete: ((Song) -> Unit)? = null,
    entryFor: (Song) -> PlaybackEntry = { PlaybackEntry(it) },
    onDeferredPlay: ((Song, Boolean) -> Unit)? = null,
) {
    val song = selected ?: return
    val scope = rememberCoroutineScope()
    val canTransfer = if (localOnly) false else {
        val connection by container.connectionManager.state.collectAsStateWithLifecycle()
        connection is ConnectionState.Online
    }
    val index = if (localOnly) null else container.musicRepository.localAudioIndex.collectAsStateWithLifecycle()
    val snapshot = index?.value
    val download = snapshot?.downloads?.get(song.fingerprint)
    val cache = snapshot?.caches?.get(song.fingerprint)
    val deletedDownload = stringResource(R.string.library_deleted_download)
    val deletedCache = stringResource(R.string.library_deleted_cache)
    val playsNext = stringResource(R.string.library_plays_next)
    SongActionSheet(
        visible = selected != null,
        song = song,
        download = download,
        cache = cache,
        isFavorite = song.starredAt != null,
        canTransfer = canTransfer,
        mode = if (localOnly) SongSheetMode.LOCAL_ONLY else SongSheetMode.NORMAL,
        onDelete = onDelete?.let { delete ->
            {
                onDismiss()
                delete(song)
            }
        },
        onDeleteDownload = download?.let { file ->
            {
                scope.launch {
                    container.audioFileStore.deleteFile(file.filePath)
                    container.downloadedFileStore.forget(file.filePath)
                    LingerToastBus.post(deletedDownload)
                }
            }
        },
        onDeleteCache = cache?.let { file ->
            {
                scope.launch {
                    if (container.cacheManager.invalidateCurrent(song.fingerprint, file.filePath)) {
                        LingerToastBus.post(deletedCache)
                    }
                }
            }
        },
        onDismiss = onDismiss,
        onPlay = {
            if (onDeferredPlay != null) {
                onDeferredPlay(song, false)
                onDismiss()
            } else {
                val entry = entryFor(song)
                onOpenPlayer()
                container.applicationScope.launch(Dispatchers.Main.immediate) {
                    container.playerConnection.playEntries(listOf(entry), 0)
                }
            }
        },
        onPlayNext = {
            if (onDeferredPlay != null) onDeferredPlay(song, true)
            else container.playerConnection.playNext(entryFor(song), playsNext)
            onDismiss()
        },
        onToggleFavorite = {
            scope.launch {
                container.musicRepository.setStarred(song, song.starredAt == null)
            }
            onDismiss()
        },
        onDownload = {
            container.applicationScope.launch { container.downloadManager.request(song, LocalKind.DOWNLOAD) }
        },
        onCache = {
            container.applicationScope.launch { container.downloadManager.request(song, LocalKind.CACHE) }
            onDismiss()
        },
        onDetail = { onOpenSong(song) },
    )
}

@Composable
fun songsLabel(count: Int): String = pluralStringResource(R.plurals.library_songs_count, count, count)

@Composable
internal fun songsWithDurationLabel(count: Int, durationMs: Long): String {
    val countLabel = songsLabel(count)
    return if (durationMs > 0) {
        stringResource(R.string.library_metadata_pair, countLabel, formatTotalDuration(durationMs))
    } else {
        countLabel
    }
}

@Composable
private fun downloadedSubtitle(saved: Int, durationMs: Long, incoming: Int): String {
    val savedLabel = songsWithDurationLabel(saved, durationMs)
    return if (incoming > 0) {
        val incomingLabel = pluralStringResource(R.plurals.library_downloads_active, incoming, incoming)
        stringResource(R.string.library_metadata_pair, savedLabel, incomingLabel)
    } else {
        savedLabel
    }
}
