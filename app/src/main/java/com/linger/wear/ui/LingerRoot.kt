package com.linger.wear.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.rotary.onPreRotaryScrollEvent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.wear.compose.foundation.CurvedTextStyle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeSource
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.material3.TimeTextDefaults
import androidx.wear.compose.material3.timeTextCurvedText
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.linger.wear.R
import com.linger.wear.core.model.ConnectionState
import com.linger.wear.data.AppContainer
import com.linger.wear.playback.PlaybackEntry
import com.linger.wear.playback.PlaybackOrigin
import com.linger.wear.playback.PlayerUiState
import com.linger.wear.ui.components.ArtworkViewer
import com.linger.wear.ui.components.ClockAppScaffold
import com.linger.wear.ui.components.ClockScrolls
import com.linger.wear.ui.components.CoverBackdropOpaqueAt
import com.linger.wear.ui.components.CoverDragVelocity
import com.linger.wear.ui.components.animateCoverReveal
import com.linger.wear.ui.components.CoverAnchor
import com.linger.wear.ui.components.FullscreenArtworkState
import com.linger.wear.ui.components.PlayerDismissMotion
import com.linger.wear.ui.components.PlayerFrost
import com.linger.wear.ui.components.PlayerFrostCache
import com.linger.wear.ui.components.PlayerFrostRadius
import com.linger.wear.ui.components.PlayerSubPageChromeBlurRadius
import com.linger.wear.ui.components.PlayerSubPageCoverBlurRadius
import com.linger.wear.ui.components.PreparePlayerFrost
import com.linger.wear.ui.components.LocalArtworkSession
import com.linger.wear.ui.components.LocalCatalogueArtworkVisible
import com.linger.wear.ui.components.coverBackdropScale
import com.linger.wear.ui.components.dampedDismiss
import com.linger.wear.ui.components.excludeSystemGestures
import com.linger.wear.ui.components.NowPlayingArtwork
import com.linger.wear.ui.components.UpdateNowPlayingArtwork
import com.linger.wear.ui.components.artworkViewerBackdrop
import com.linger.wear.ui.components.shareExitTouch
import com.linger.wear.ui.screens.AlbumDetailScreen
import com.linger.wear.ui.screens.ArtistDetailScreen
import com.linger.wear.ui.screens.CacheClearScreen
import com.linger.wear.ui.screens.CacheSettingsScreen
import com.linger.wear.ui.screens.DownloadedSongsScreen
import com.linger.wear.ui.screens.FavoritesScreen
import com.linger.wear.ui.screens.GenreDetailScreen
import com.linger.wear.ui.screens.HomeScreen
import com.linger.wear.ui.screens.HomeSettingsScreen
import com.linger.wear.ui.screens.LanguageSettingsScreen
import com.linger.wear.ui.screens.LoginScreen
import com.linger.wear.ui.screens.PagedAlbumsScreen
import com.linger.wear.ui.screens.PagedArtistsScreen
import com.linger.wear.ui.screens.PagedGenresScreen
import com.linger.wear.ui.screens.PagedSongsScreen
import com.linger.wear.ui.screens.PaletteSettingsScreen
import com.linger.wear.ui.screens.PlayerGestureGuide
import com.linger.wear.ui.screens.PlayerSettingsScreen
import com.linger.wear.ui.screens.PlayerOverlayScreen
import com.linger.wear.ui.screens.PlaylistDetailScreen
import com.linger.wear.ui.screens.PlaylistsScreen
import com.linger.wear.ui.screens.QualitySettingsScreen
import com.linger.wear.ui.screens.QueueScreen
import com.linger.wear.ui.screens.ServerSettingsScreen
import com.linger.wear.ui.screens.SettingsHomeScreen
import com.linger.wear.ui.screens.SearchScreen
import com.linger.wear.ui.screens.SongDetailScreen
import com.linger.wear.ui.screens.VolumeScreen
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch

private object Routes {
    const val HOME = "home"
    const val SEARCH = "search"
    const val SONGS = "songs"
    const val ALBUMS = "albums"
    const val ARTISTS = "artists"
    const val GENRES = "genres"
    const val FAVORITES = "favorites"
    const val PLAYLISTS = "playlists"
    const val DOWNLOADED = "downloaded"
    const val CACHED_SONGS = "cached-songs"
    const val SETTINGS = "settings"
    const val SERVER = "settings/server"
    const val SERVER_EDIT = "settings/server/edit"
    const val PALETTE = "settings/palette"
    const val QUALITY = "settings/quality"
    const val PLAYER = "settings/player"
    const val CACHE = "settings/cache"
    const val CACHE_CLEAR = "settings/cache/clear?actionY={actionY}"
    const val HOME_SETTINGS = "settings/home"
    const val LANGUAGE = "settings/language"
    const val ALBUM = "album/{albumId}"
    const val ARTIST = "artist/{artistId}"
    const val GENRE = "genre/{genreName}"
    const val PLAYLIST = "playlist/{playlistId}"
    const val SONG = "song/{songId}?local={local}&cached={cached}"
}

private enum class PlayerLayer { NONE, PLAYER, QUEUE, VOLUME }

private fun PlayerUiState.coverEntry(): PlaybackEntry? =
    currentEntry ?: currentItemPreview ?: currentSong?.let { PlaybackEntry(it) }

@Composable
fun LingerRoot(
    container: AppContainer,
    openPlayerRequest: Boolean = false,
    onOpenPlayerHandled: () -> Unit = {},
) {
    val connection = container.connectionManager.state.collectAsStateWithLifecycle()
    val authFailed by remember(connection) { derivedStateOf { connection.value is ConnectionState.AuthFailed } }
    val settings = container.settingsRepository.settings
    val configured by remember(settings) { settings.map { it.isConfigured }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initialValue = settings.value.isConfigured)

    val loggingOut by container.isLoggingOut.collectAsStateWithLifecycle()
    if (loggingOut) {
        AppScaffold { Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
            Text(stringResource(R.string.status_signing_out))
        } }
        return
    }
    val loginRequired = !configured || authFailed
    var loginHandoff by remember { mutableStateOf(false) }
    var mainPrepared by remember { mutableStateOf(false) }
    LaunchedEffect(loginRequired) {
        if (loginRequired) {
            loginHandoff = false
            mainPrepared = false
        }
    }

    val scope = rememberCoroutineScope()
    var clockBridge by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        if (loginRequired || loginHandoff) {
            ClockAppScaffold {
                StartupReveal(onRevealed = container::requestServerConnection) {
                    LoginScreen(
                        container = container,
                        state = connection.value,
                        handoffOnSuccess = true,
                        onHandoffStart = { loginHandoff = true },
                        onHandoffExitStart = {
                            mainPrepared = true
                            clockBridge = true
                            scope.launch {
                                delay(1_700)
                                clockBridge = false
                            }
                        },
                        onHandoffFinished = { loginHandoff = false },
                    )
                }
            }
        }
        if (mainPrepared || (!loginRequired && !loginHandoff)) {
            StartupReveal(force = mainPrepared, onRevealed = container::requestServerConnection) { startupComplete ->
                MainNavigation(
                    container = container,
                    navigationConnection = connection,
                    startupComplete = startupComplete,
                    openPlayerRequest = openPlayerRequest,
                    onOpenPlayerHandled = onOpenPlayerHandled,
                )
            }
            if (clockBridge) {
                AppScaffold(containerColor = Color.Transparent) {}
            }
        }
    }
}

@Composable
private fun StartupReveal(
    force: Boolean = false,
    onRevealed: () -> Unit,
    content: @Composable (State<Boolean>) -> Unit,
) {
    val play = force || !startupRevealed
    var started by remember { mutableStateOf(!play) }
    val progress by animateFloatAsState(
        targetValue = if (started) 1f else 0f,
        animationSpec = tween(durationMillis = 900, easing = FastOutSlowInEasing),
        label = "startup-reveal",
    )
    LaunchedEffect(Unit) {
        if (play) {
            withFrameNanos { }
            if (!force && !startupGate.value) {
                kotlinx.coroutines.withTimeoutOrNull(3_000) {
                    androidx.compose.runtime.snapshotFlow { startupGate.value }
                        .first { it }
                }
            }
            withFrameNanos { }
            started = true
            startupRevealed = true
        }
    }
    val complete = remember { derivedStateOf { progress >= 1f } }
    val revealed by complete
    LaunchedEffect(revealed) {
        if (revealed) onRevealed()
    }
    val revealModifier = remember {
        Modifier.graphicsLayer {
            val p = progress
            val radius = (7.dp * (1f - p)).toPx()
            val blurred = radius > 0.1.dp.toPx()
            renderEffect = if (blurred) BlurEffect(radius, radius, TileMode.Clamp) else null
            clip = blurred
            alpha = p
            val scale = 0.88f + 0.12f * p
            scaleX = scale
            scaleY = scale
        }
    }
    Box(Modifier.fillMaxSize().then(if (revealed) Modifier else revealModifier)) {
        content(complete)
    }
}

private var startupRevealed = false

val startupGate = mutableStateOf(false)

@Composable
private fun MainNavigation(
    container: AppContainer,
    navigationConnection: State<ConnectionState>,
    startupComplete: State<Boolean>,
    openPlayerRequest: Boolean,
    onOpenPlayerHandled: () -> Unit,
) {
    val artworkSession by container.musicApi.activeSession.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalArtworkSession provides artworkSession) {
        NavigationLayers(container, navigationConnection, startupComplete, openPlayerRequest, onOpenPlayerHandled)
    }
}

@Composable
private fun NavigationLayers(
    container: AppContainer,
    navigationConnection: State<ConnectionState>,
    startupComplete: State<Boolean>,
    openPlayerRequest: Boolean,
    onOpenPlayerHandled: () -> Unit,
) {
    val online = remember(navigationConnection) {
        derivedStateOf { navigationConnection.value is ConnectionState.Online }
    }
    val playerConnection = container.playerConnection
    val coverEntryFlow = remember(playerConnection) {
        playerConnection.state.map { it.coverEntry() }.distinctUntilChanged()
    }
    val coverEntry = coverEntryFlow.collectAsStateWithLifecycle(
        initialValue = playerConnection.state.value.coverEntry(),
    )
    val repository = container.artworkRepository
    val artworkAccount = LocalArtworkSession.current?.artworkServerId
    val nowPlayingSource = remember(coverEntry, repository, artworkAccount) {
        derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
            coverEntry.value?.let(repository::playbackCover)
        }
    }
    val nowPlayingArtwork = remember(repository, artworkAccount) {
        val initial = Snapshot.withoutReadObservation {
            nowPlayingSource.value?.let { repository.recent(it, large = true) }
        }
        NowPlayingArtwork(initial)
    }
    UpdateNowPlayingArtwork(nowPlayingArtwork, nowPlayingSource, repository)
    val homeArtwork = rememberUpdatedState(nowPlayingArtwork)
    val navController = rememberSwipeDismissableNavController()
    val homeListState = remember { TransformingLazyColumnState() }
    val clocks = remember { ClockScrolls() }
    var layer by remember { mutableStateOf(PlayerLayer.NONE) }
    val reveal = remember { mutableFloatStateOf(0f) }
    val lookaheadAllowed by remember {
        derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
            layer == PlayerLayer.PLAYER && reveal.floatValue == 1f
        }
    }
    if (lookaheadAllowed) {
        LifecycleStartEffect(repository) {
            repository.setPlayerArtworkVisible(true)
            onStopOrDispose { repository.setPlayerArtworkVisible(false) }
        }
    }
    val showNavigation = remember(coverEntry, reveal) {
        derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
            val opaqueAt = if (coverEntry.value == null) 1f else CoverBackdropOpaqueAt
            reveal.floatValue < opaqueAt
        }
    }
    val catalogueArtworkReady = remember(reveal) {
        derivedStateOf { layer == PlayerLayer.NONE && reveal.floatValue == 0f }
    }
    val navigationDrawModifier = remember(showNavigation, reveal) {
        Modifier
            .drawWithContent { if (showNavigation.value) drawContent() }
            .graphicsLayer {
                val scale = coverBackdropScale(reveal.floatValue)
                scaleX = scale
                scaleY = scale
            }
    }
    val revealVelocity = remember { CoverDragVelocity() }
    val viewport = remember { CoverAnchor() }
    val artworkViewport = remember { CoverAnchor() }
    val homeCover = remember { CoverAnchor() }
    var useHomeCover by remember { mutableStateOf(false) }
    var revealJob by remember { mutableStateOf<Job?>(null) }
    var playerClosing by remember { mutableStateOf(false) }
    var backStart by remember { mutableStateOf<Float?>(null) }
    var interruptedOpening by remember { mutableStateOf(false) }
    var backStartedDuringClose by remember { mutableStateOf(false) }
    var seekPreview by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val settingsRepository = container.settingsRepository
    val gestureGuideCompletedFlow = remember(settingsRepository) {
        settingsRepository.settings.map { it.playerGestureGuideCompleted }.distinctUntilChanged()
    }
    val gestureGuideCompleted by gestureGuideCompletedFlow.collectAsStateWithLifecycle(
        initialValue = settingsRepository.settings.value.playerGestureGuideCompleted,
    )
    var showGestureGuide by remember { mutableStateOf(false) }
    var gestureGuideAcknowledged by remember { mutableStateOf(false) }

    var subPage by remember { mutableStateOf(PlayerLayer.NONE) }
    val subProgress = remember { mutableFloatStateOf(0f) }
    var subJob by remember { mutableStateOf<Job?>(null) }

    val frostViewport = remember { mutableStateOf(IntSize.Zero) }
    val frostRadius = with(LocalDensity.current) { PlayerFrostRadius.toPx() }
    val subPageRadius = with(LocalDensity.current) { PlayerSubPageCoverBlurRadius.toPx() }
    val frostCache = remember(artworkAccount, frostRadius, subPageRadius) {
        PlayerFrostCache(frostRadius, subPageRadius)
    }
    val queueArtworkReady = remember(subProgress) { derivedStateOf { subProgress.floatValue == 1f } }
    val frostDemand = {
        if (!startupComplete.value || layer == PlayerLayer.NONE || reveal.floatValue != 1f ||
            FullscreenArtworkState.source != null
        ) {
            null
        } else {
            val progress = subProgress.floatValue
            when {
                layer == PlayerLayer.PLAYER && subPage == PlayerLayer.NONE && progress == 0f -> PlayerFrost.CONTROLS
                (layer == PlayerLayer.QUEUE || layer == PlayerLayer.VOLUME) && progress == 1f -> PlayerFrost.SUB_PAGE
                else -> null
            }
        }
    }
    PreparePlayerFrost(nowPlayingArtwork, frostViewport, frostCache,
        demand = frostDemand, awaitQuiet = container::awaitPlayerFrostIdle)

    fun animateSubProgress(target: Float, durationMillis: Int) {
        subJob?.cancel()
        val from = subProgress.floatValue
        subJob = scope.launch {
            animate(
                initialValue = from,
                targetValue = target,
                animationSpec = tween(durationMillis, easing = FastOutSlowInEasing),
            ) { value, _ -> subProgress.floatValue = value }
        }
    }

    fun openSubPage(target: PlayerLayer) {
        val firstMount = subPage == PlayerLayer.NONE
        layer = target
        subPage = target
        if (firstMount) {
            scope.launch {
                withFrameNanos { }
                animateSubProgress(1f, 520)
            }
        } else {
            animateSubProgress(1f, 520)
        }
    }

    fun closeSubPage() {
        subJob?.cancel()
        val duration = if (subProgress.floatValue > 0.85f) 320 else 220
        val from = subProgress.floatValue
        subJob = scope.launch {
            animate(
                initialValue = from,
                targetValue = 0f,
                animationSpec = tween(duration, easing = FastOutSlowInEasing),
            ) { value, _ -> subProgress.floatValue = value }
            subProgress.floatValue = 0f
            subPage = PlayerLayer.NONE
            layer = PlayerLayer.PLAYER
        }
    }

    fun settleSubPage(finishClose: Boolean) {
        if (finishClose) closeSubPage() else animateSubProgress(1f, 220)
    }

    suspend fun animateReveal(target: Float, releaseVelocity: Float) {
        animateCoverReveal(reveal.floatValue, target, releaseVelocity) { reveal.floatValue = it }
    }

    fun onHome() = navController.currentBackStackEntry?.destination?.route == Routes.HOME

    fun settlePlayer(open: Boolean, fromDrag: Boolean = false) {
        revealJob?.cancel()
        val releaseVelocity = if (fromDrag) revealVelocity.release() else 0f
        val velocity = if (open) releaseVelocity else {
            PlayerDismissMotion.closeVelocity(releaseVelocity, interruptedOpening)
        }
        revealVelocity.reset()
        backStart = null
        interruptedOpening = false
        playerClosing = !open
        if (!open) {
            showGestureGuide = false
            if (reveal.floatValue > 0f) clocks.returnClockFromPlayer()
        }
        revealJob = scope.launch {
            animateReveal(if (open) 1f else 0f, velocity)
            if (open) {
                if (subPage == PlayerLayer.NONE && !gestureGuideCompleted && !gestureGuideAcknowledged) {
                    showGestureGuide = true
                }
            } else {
                layer = PlayerLayer.NONE
                playerClosing = false
            }
        }
    }

    fun openPlayer(fromCover: Boolean = false) {
        if (subPage != PlayerLayer.NONE) return
        if (layer == PlayerLayer.PLAYER && !playerClosing && backStart == null) return
        if (layer == PlayerLayer.NONE) useHomeCover = fromCover
        layer = PlayerLayer.PLAYER
        settlePlayer(open = true)
    }

    fun beginPlayerBack(): Boolean {
        if (layer != PlayerLayer.PLAYER || subPage != PlayerLayer.NONE ||
            FullscreenArtworkState.source != null
        ) return false
        if (backStart == null) {
            revealJob?.cancel()
            revealVelocity.reset()
            backStartedDuringClose = playerClosing
            val position = reveal.floatValue.coerceIn(0f, 1f)
            interruptedOpening = !playerClosing && position < 0.999f
            if (position >= 0.999f) useHomeCover = onHome()
            if (position > 0f) clocks.returnClockFromPlayer()
            backStart = position
            seekPreview = false
        }
        return true
    }

    fun previewPlayerBack(dismissed: Float) {
        val start = backStart ?: return
        val position = PlayerDismissMotion.revealAt(start, dismissed, interruptedOpening)
        revealVelocity.add(position)
        reveal.floatValue = position
    }

    fun finishPlayerBack(commit: Boolean) {
        if (backStart != null) settlePlayer(open = !commit && !backStartedDuringClose, fromDrag = true)
    }

    fun closePlayer() {
        if (playerClosing && backStart == null) return
        if (beginPlayerBack()) finishPlayerBack(commit = true)
    }

    LaunchedEffect(openPlayerRequest) {
        if (openPlayerRequest) {
            openPlayer()
            onOpenPlayerHandled()
        }
    }

    val artworkBackdropDraw = remember {
        Modifier.drawWithContent {
            if (FullscreenArtworkState.reveal < CoverBackdropOpaqueAt) drawContent()
        }
    }
    Box(Modifier.fillMaxSize().onPlaced { artworkViewport.coordinates = it }) {
    ClockAppScaffold(
        modifier = artworkBackdropDraw.artworkViewerBackdrop().then(
            if (showGestureGuide) Modifier.onPreRotaryScrollEvent { true }
                .clearAndSetSemantics { hideFromAccessibility() }
            else Modifier,
        ),
        scrolls = clocks,
        listClockFraction = { 1f - reveal.floatValue },
        timeText = { scrollFade ->
            PlayerTimeText(reveal, subProgress, seeking = seekPreview, scrollFade = scrollFade)
        },
    ) {
        Box(Modifier.fillMaxSize().onPlaced { viewport.coordinates = it }
            .onSizeChanged { frostViewport.value = it }) {
            CompositionLocalProvider(LocalCatalogueArtworkVisible provides catalogueArtworkReady) {
            SwipeDismissableNavHost(
                navController = navController,
                startDestination = Routes.HOME,
                modifier = Modifier.fillMaxSize().then(navigationDrawModifier),
                userSwipeEnabled = layer == PlayerLayer.NONE && FullscreenArtworkState.source == null,
            ) {
                composable(Routes.HOME) {
                    HomeScreen(
                        container = container,
                        connection = navigationConnection.value,
                        listState = homeListState,
                        onNavigateSection = { section ->
                            if (section != "cached" && section != "downloaded") {
                                container.requestServerConnection()
                            }
                            when (section) {
                                "favorites" -> navController.navigate(Routes.FAVORITES)
                                "playlists" -> navController.navigate(Routes.PLAYLISTS)
                                "cached" -> navController.navigate(Routes.CACHED_SONGS)
                                "downloaded" -> navController.navigate(Routes.DOWNLOADED)
                                "songs" -> navController.navigate(Routes.SONGS)
                                "albums" -> navController.navigate(Routes.ALBUMS)
                                "artists" -> navController.navigate(Routes.ARTISTS)
                                "genres" -> navController.navigate(Routes.GENRES)
                            }
                        },
                        onOpenSearch = {
                            container.requestServerConnection()
                            navController.navigate(Routes.SEARCH)
                        },
                        onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                        onOpenPlayer = { openPlayer(fromCover = true) },
                        coverAnchor = homeCover,
                        coverEntry = coverEntry,
                        coverArtwork = homeArtwork,
                        homeVisible = showNavigation,
                        playerReveal = { reveal.floatValue },
                    )
                }
                composable(Routes.SEARCH) {
                    SearchScreen(
                        container = container,
                        connection = navigationConnection.value,
                        onOpenSong = { entry ->
                            val route = "song/${Uri.encode(entry.song.id)}"
                            navController.navigate(when (entry.origin) {
                                PlaybackOrigin.SAVED -> "$route?local=true"
                                PlaybackOrigin.CACHED -> "$route?cached=true"
                                PlaybackOrigin.ONLINE -> route
                            })
                        },
                        onOpenAlbum = { album ->
                            navController.navigate("album/${Uri.encode(album.id)}")
                        },
                        onOpenArtist = { artist ->
                            navController.navigate("artist/${Uri.encode(artist.id)}")
                        },
                        onOpenPlayer = { openPlayer() },
                    )
                }
                composable(Routes.SONGS) {
                    PagedSongsScreen(
                        container = container,
                        connection = navigationConnection.value,
                        title = stringResource(R.string.section_songs),
                        onOpenSong = { song ->
                            navController.navigate("song/${Uri.encode(song.id)}")
                        },
                        onOpenPlayer = { openPlayer() },
                    )
                }
                composable(Routes.ALBUMS) {
                    PagedAlbumsScreen(
                        container = container,
                        connection = navigationConnection.value,
                        onOpenAlbum = { id -> navController.navigate("album/${Uri.encode(id)}") },
                    )
                }
                composable(Routes.ARTISTS) {
                    PagedArtistsScreen(
                        container = container,
                        connection = navigationConnection.value,
                        onOpenArtist = { id -> navController.navigate("artist/${Uri.encode(id)}") },
                    )
                }
                composable(Routes.GENRES) {
                    PagedGenresScreen(
                        container = container,
                        connection = navigationConnection.value,
                        onOpenGenre = { name -> navController.navigate("genre/${Uri.encode(name)}") },
                    )
                }
                composable(Routes.FAVORITES) {
                    FavoritesScreen(
                        container = container,
                        connection = navigationConnection.value,
                        onOpenSong = { song -> navController.navigate("song/${Uri.encode(song.id)}") },
                        onOpenPlayer = { openPlayer() },
                    )
                }
                composable(Routes.PLAYLISTS) {
                    PlaylistsScreen(
                        container = container,
                        connection = navigationConnection.value,
                        onOpenPlaylist = { id -> navController.navigate("playlist/${Uri.encode(id)}") },
                    )
                }
                composable(Routes.CACHED_SONGS) {
                    com.linger.wear.ui.screens.CachedSongsScreen(
                        container = container,
                        onOpenSong = { song -> navController.navigate("song/${Uri.encode(song.id)}?cached=true") },
                        onOpenPlayer = { openPlayer() },
                    )
                }
                composable(Routes.DOWNLOADED) {
                    DownloadedSongsScreen(
                        container = container,
                        onOpenSong = { song ->
                            navController.navigate("song/${Uri.encode(song.id)}?local=true")
                        },
                        onOpenPlayer = { openPlayer() },
                    )
                }
                composable(Routes.SETTINGS) {
                    SettingsHomeScreen(
                        container = container,
                        connection = navigationConnection.value,
                        onOpenServer = {
                            container.requestServerConnection()
                            navController.navigate(Routes.SERVER)
                        },
                        onOpenPalette = { navController.navigate(Routes.PALETTE) },
                        onOpenQuality = { navController.navigate(Routes.QUALITY) },
                        onOpenPlayer = { navController.navigate(Routes.PLAYER) },
                        onOpenCache = { navController.navigate(Routes.CACHE) },
                        onOpenHome = { navController.navigate(Routes.HOME_SETTINGS) },
                        onOpenLanguage = { navController.navigate(Routes.LANGUAGE) },
                    )
                }
                composable(Routes.SERVER) {
                    ServerSettingsScreen(
                        container = container,
                        connection = navigationConnection.value,
                        onEditServer = { navController.navigate(Routes.SERVER_EDIT) },
                    )
                }
                composable(Routes.SERVER_EDIT) { entry ->
                    LoginScreen(
                        container = container,
                        state = navigationConnection.value,
                        onConnected = {
                            if (navController.currentBackStackEntry == entry) navController.popBackStack()
                        },
                    )
                }
                composable(Routes.PALETTE) {
                    PaletteSettingsScreen(
                        container = container,
                    )
                }
                composable(Routes.QUALITY) {
                    QualitySettingsScreen(
                        container = container,
                    )
                }
                composable(Routes.PLAYER) {
                    PlayerSettingsScreen(container = container)
                }
                composable(Routes.CACHE) { entry ->
                    CacheSettingsScreen(
                        container = container,
                        lifecycleOwner = entry,
                        onOpenClear = { actionY ->
                            navController.navigate("settings/cache/clear?actionY=$actionY") { launchSingleTop = true }
                        },
                    )
                }
                composable(
                    route = Routes.CACHE_CLEAR,
                    arguments = listOf(navArgument("actionY") { type = NavType.IntType; defaultValue = -1 }),
                ) { entry ->
                    CacheClearScreen(
                        container = container,
                        actionCenterOnScreen = entry.arguments?.getInt("actionY") ?: -1,
                        onDone = { navController.popBackStack() },
                    )
                }
                composable(Routes.LANGUAGE) {
                    LanguageSettingsScreen(container.settingsRepository)
                }
                composable(Routes.HOME_SETTINGS) {
                    HomeSettingsScreen(
                        container = container,
                    )
                }
                composable(
                    route = Routes.ALBUM,
                    arguments = listOf(navArgument("albumId") { type = NavType.StringType }),
                ) { entry ->
                    val id = entry.arguments?.getString("albumId").orEmpty()
                    AlbumDetailScreen(
                        container = container,
                        albumId = Uri.decode(id),
                        connection = navigationConnection.value,
                        onOpenSavedSong = { song -> navController.navigate("song/${Uri.encode(song.id)}?local=true") },
                        onOpenArtist = { artistId ->
                            navController.navigate("artist/${Uri.encode(artistId)}")
                        },
                        onOpenSong = { song ->
                            navController.navigate("song/${Uri.encode(song.id)}")
                        },
                        onOpenPlayer = { openPlayer() },
                    )
                }
                composable(
                    route = Routes.ARTIST,
                    arguments = listOf(navArgument("artistId") { type = NavType.StringType }),
                ) { entry ->
                    val id = entry.arguments?.getString("artistId").orEmpty()
                    ArtistDetailScreen(
                        container = container,
                        artistId = Uri.decode(id),
                        connection = navigationConnection.value,
                        onOpenSavedSong = { song -> navController.navigate("song/${Uri.encode(song.id)}?local=true") },
                        onOpenAlbum = { albumId ->
                            navController.navigate("album/${Uri.encode(albumId)}")
                        },
                        onOpenSong = { song ->
                            navController.navigate("song/${Uri.encode(song.id)}")
                        },
                        onOpenPlayer = { openPlayer() },
                    )
                }
                composable(
                    route = Routes.GENRE,
                    arguments = listOf(navArgument("genreName") { type = NavType.StringType }),
                ) { entry ->
                    val name = entry.arguments?.getString("genreName").orEmpty()
                    GenreDetailScreen(
                        container = container,
                        genreName = Uri.decode(name),
                        connection = navigationConnection.value,
                        onOpenSong = { song ->
                            navController.navigate("song/${Uri.encode(song.id)}")
                        },
                        onOpenPlayer = { openPlayer() },
                    )
                }
                composable(
                    route = Routes.PLAYLIST,
                    arguments = listOf(navArgument("playlistId") { type = NavType.StringType }),
                ) { entry ->
                    val id = entry.arguments?.getString("playlistId").orEmpty()
                    PlaylistDetailScreen(
                        container = container,
                        playlistId = Uri.decode(id),
                        connection = navigationConnection.value,
                        onOpenSong = { song ->
                            navController.navigate("song/${Uri.encode(song.id)}")
                        },
                        onOpenPlayer = { openPlayer() },
                    )
                }
                composable(
                    route = Routes.SONG,
                    arguments = listOf(
                        navArgument("songId") { type = NavType.StringType },
                        navArgument("local") {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                        navArgument("cached") {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                    ),
                ) { entry ->
                    val id = entry.arguments?.getString("songId").orEmpty()
                    val local = entry.arguments?.getBoolean("local") ?: false
                    SongDetailScreen(
                        container = container,
                        songId = Uri.decode(id),
                        onOpenPlayer = { openPlayer() },
                        onOpenAlbum = { albumId ->
                            navController.navigate("album/${Uri.encode(albumId)}")
                        },
                        onOpenArtist = { artistId ->
                            navController.navigate("artist/${Uri.encode(artistId)}")
                        },
                        onOpenGenre = { genre ->
                            navController.navigate("genre/${Uri.encode(genre)}")
                        },
                        metadataClickable = !local,
                        localOnly = local,
                        online = online.value,
                        allowCoverSave = entry.arguments?.getBoolean("cached") != true,
                    )
                }
            }
            }

            if (layer != PlayerLayer.NONE) {
                if (subPage != PlayerLayer.NONE) {
                    PredictiveBackHandler(enabled = true) { events ->
                        var gesture = false
                        try {
                            events.collect { event ->
                                if (event.progress < 0.999f) gesture = true
                                subJob?.cancel()
                                subProgress.floatValue =
                                    (1f - dampedDismiss(event.progress)).coerceIn(0f, 1f)
                            }
                        } catch (cancelled: CancellationException) {
                            animateSubProgress(1f, 220)
                            throw cancelled
                        }
                        if (gesture) {
                            closeSubPage()
                        } else {
                            subProgress.floatValue = 1f
                            closeSubPage()
                        }
                    }
                } else {
                    BackHandler(enabled = true) { closePlayer() }
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .excludeSystemGestures()
                        .shareExitTouch { playerClosing }
                ) {
                    PlayerOverlayScreen(
                        container = container,
                        reveal = reveal,
                        coverBounds = {
                            if (useHomeCover) homeCover.boundsIn(viewport.coordinates) else null
                        },
                        onClose = { closePlayer() },
                        onDragStart = { beginPlayerBack() },
                        onDragProgress = { previewPlayerBack(it) },
                        onDragRelease = { finishPlayerBack(it) },
                        onOpenQueue = { openSubPage(PlayerLayer.QUEUE) },
                        onOpenVolume = { openSubPage(PlayerLayer.VOLUME) },
                        subPageProgress = { subProgress.floatValue },
                        onSeekPreview = { fraction ->
                            val seeking = fraction != null
                            if (seekPreview != seeking) seekPreview = seeking
                        },
                        artwork = nowPlayingArtwork,
                        frostCache = frostCache,
                        bottomSwipeEnabled = subPage == PlayerLayer.NONE,
                        controlsEnabled = !playerClosing,
                    )
                    when (subPage) {
                        PlayerLayer.QUEUE -> SubPageTransition({ subProgress.floatValue }) {
                            CompositionLocalProvider(LocalCatalogueArtworkVisible provides queueArtworkReady) {
                                QueueScreen(
                                    container = container,
                                    pageProgress = { subProgress.floatValue },
                                    onPageProgress = { progress ->
                                        subJob?.cancel()
                                        subProgress.floatValue = progress
                                    },
                                    onPageRelease = { finishClose -> settleSubPage(finishClose) },
                                )
                            }
                        }
                        PlayerLayer.VOLUME -> SubPageTransition({ subProgress.floatValue }) {
                            VolumeScreen(
                                container = container,
                                pageProgress = { subProgress.floatValue },
                                onPageProgress = { progress ->
                                    subJob?.cancel()
                                    subProgress.floatValue = progress
                                },
                                onPageRelease = { finishClose -> settleSubPage(finishClose) },
                            )
                        }
                        else -> Unit
                    }
                }
            }

        }
    }
    ArtworkViewer(
        repository = container.artworkRepository,
        online = online.value,
        sourceBounds = { FullscreenArtworkState.sourceAnchor?.boundsIn(artworkViewport.coordinates) },
        modifier = Modifier.excludeSystemGestures(),
    )
    if (showGestureGuide) {
        PlayerGestureGuide(
            onConfirmed = {
                gestureGuideAcknowledged = true
                container.applicationScope.launch {
                    try {
                        settingsRepository.completePlayerGestureGuide()
                    } catch (error: IOException) {
                        android.util.Log.w("LingerPlayerGuide", "Could not save gesture guide completion", error)
                    }
                }
            },
            onDismissed = { showGestureGuide = false },
        )
    }
    }
}

@Composable
private fun PlayerTimeText(
    reveal: State<Float>,
    subProgress: State<Float>,
    seeking: Boolean,
    scrollFade: Modifier,
) {
    val pill = TimeTextDefaults.backgroundColor()
    val systemTime = TimeTextDefaults.rememberTimeSource(TimeTextDefaults.timeFormat())
    val time = systemTime.currentTime()
    val fixedTime = remember(time) {
        object : TimeSource {
            @Composable override fun currentTime(): String = time
        }
    }
    val clockAlpha = animateFloatAsState(if (seeking) 0f else 1f, tween(160), label = "player-clock")
    val motion = remember(reveal, subProgress, clockAlpha) {
        Modifier.graphicsLayer {
            translationY = (10.dp * reveal.value.coerceIn(0f, 1f)).roundToPx().toFloat()
            val p = subProgress.value.coerceIn(0f, 1f)
            alpha = clockAlpha.value * (1f - p)
            scaleX = 1f + 0.14f * p
            scaleY = scaleX
            val radius = PlayerSubPageChromeBlurRadius.toPx() * p
            renderEffect = if (radius > 0.5f) BlurEffect(radius, radius, TileMode.Clamp) else null
        }
    }
    val pillFade = remember(reveal) {
        Modifier.graphicsLayer {
            compositingStrategy = CompositingStrategy.ModulateAlpha
            alpha = 1f - reveal.value.coerceIn(0f, 1f)
        }
    }
    Box(scrollFade.then(motion)) {
        TimeText(pillFade, backgroundColor = pill, timeSource = fixedTime) {
            timeTextCurvedText(it, InvisibleClockGlyphs)
        }
        TimeText(backgroundColor = Color.Transparent, timeSource = fixedTime)
    }
}

private val InvisibleClockGlyphs = CurvedTextStyle(color = Color.Transparent)

@Composable
private fun SubPageTransition(
    progress: () -> Float,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                val p = progress().coerceIn(0f, 1f)
                alpha = p
                val scale = 0.88f + 0.12f * p
                scaleX = scale
                scaleY = scale
                val radius = PlayerSubPageChromeBlurRadius.toPx() * (1f - p)
                renderEffect = if (radius > 0.5f) {
                    BlurEffect(radius, radius, TileMode.Clamp)
                } else {
                    null
                }
            }
    ) {
        content()
    }
}
