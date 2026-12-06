package com.linger.wear.ui.screens

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.Uri
import android.text.format.DateFormat
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Dialog
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import com.linger.wear.R
import com.linger.wear.core.design.LingerShapes
import com.linger.wear.core.model.PlayMode
import com.linger.wear.core.model.Song
import com.linger.wear.data.AppContainer
import com.linger.wear.data.image.ArtworkSource
import com.linger.wear.playback.PlaybackEntry
import com.linger.wear.playback.PlaybackOrigin
import com.linger.wear.playback.PlayerProgress
import com.linger.wear.playback.PlayerUiState
import com.linger.wear.playback.TrackDirection
import com.linger.wear.ui.components.ClockScreenScaffold
import com.linger.wear.ui.components.NowPlayingArtwork
import com.linger.wear.ui.components.NowPlayingCoverImage
import com.linger.wear.ui.components.PlayerFrost
import com.linger.wear.ui.components.PlayerFrostCache
import com.linger.wear.ui.components.PlayerSubPageCoverBlurRadius
import com.linger.wear.ui.components.PlayerFrostRadius
import com.linger.wear.ui.components.PlayerSubPageChromeBlurRadius
import com.linger.wear.ui.components.BouncingLine
import com.linger.wear.ui.components.BouncingLineMetrics
import com.linger.wear.ui.components.RoundTextBand
import com.linger.wear.ui.components.rememberBouncingLineMetrics
import com.linger.wear.ui.components.ArtworkLazyColumn
import com.linger.wear.ui.components.rememberListArtworkGate
import com.linger.wear.ui.components.IconPillButton
import com.linger.wear.ui.components.LingerListRow
import com.linger.wear.ui.components.SortPillButton
import com.linger.wear.ui.components.ReorderState
import com.linger.wear.ui.components.crownScroll
import com.linger.wear.ui.components.dampedDismiss
import com.linger.wear.ui.components.displayTitle
import com.linger.wear.ui.components.coverBackdropAlpha
import com.linger.wear.ui.components.reorderItem
import com.linger.wear.ui.components.formatDuration
import com.linger.wear.ui.components.formatTotalDuration
import com.linger.wear.ui.components.roundScrollPadding
import com.linger.wear.ui.components.predictiveSwipeBack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

private object PlayerCoverCircle : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val diameter = size.minDimension
        val radius = diameter / 2f
        val left = (size.width - diameter) / 2f
        val top = (size.height - diameter) / 2f
        return Outline.Rounded(RoundRect(left, top, left + diameter, top + diameter, CornerRadius(radius)))
    }
}

private const val FavoriteControlTag = "favorite"
private const val QueueControlTag = "queue"
private const val VolumeControlTag = "volume"
private val SmallControlSize = 34.dp
private val SmallControlSpacing = 12.dp
private val FavoriteVisibilitySpring = spring<Float>(dampingRatio = 1f, stiffness = 205f, visibilityThreshold = 0.004f)

private const val FavoriteBlurSteps = 12
private val FavoriteMaxBlur = 8.dp

private class SmallControlMotion(private val insetPx: Float) {
    fun offsetX(tag: String, shown: Float): Float = when (tag) {
        QueueControlTag -> insetPx * (1f - shown)
        VolumeControlTag -> -insetPx * (1f - shown)
        else -> 0f
    }
}

private class FrostGeometry {
    private var root: LayoutCoordinates? = null
    private val coordinates = mutableMapOf<String, LayoutCoordinates>()
    private val bounds = mutableStateMapOf<String, Rect>()

    fun controlShape(favoriteScale: Float, motion: SmallControlMotion): Shape {
        val path = Path()
        for ((tag, rect) in bounds) {
            if (rect.width <= 1f) continue
            if (tag != FavoriteControlTag) {
                val dx = motion.offsetX(tag, favoriteScale)
                path.addOval(if (dx == 0f) rect else rect.translate(dx, 0f))
            } else if (favoriteScale > 0f) {
                val inset = (1f - favoriteScale) * rect.width / 2f
                path.addOval(Rect(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset))
            }
        }
        path.close()
        val outline = Outline.Generic(path)
        return object : Shape {
            override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) = outline
        }
    }

    fun placeRoot(placed: LayoutCoordinates) {
        val firstPlacement = root !== placed
        root = placed
        if (firstPlacement) coordinates.forEach { (tag, control) -> update(tag, control) }
    }

    fun report(tag: String, control: LayoutCoordinates) {
        coordinates[tag] = control
        update(tag, control)
    }

    private fun update(tag: String, control: LayoutCoordinates) {
        val parent = root ?: return
        if (!parent.isAttached || !control.isAttached) return
        val rect = parent.localBoundingBoxOf(control, clipBounds = false)
        if (bounds[tag] != rect) bounds[tag] = rect
    }
}

private class PlayerTransitionBlur(private val maxRadiusPx: Float) {
    private var lastRadius = 0f
    private var effect: BlurEffect? = null

    fun at(progress: Float): BlurEffect? {
        val radius = maxRadiusPx * progress
        if (radius > 0.5f) {
            if (radius != lastRadius) {
                lastRadius = radius
                effect = BlurEffect(radius, radius, TileMode.Clamp)
            }
            return effect
        }
        return null
    }
}

private data class PlayerOverlayState(
    val song: Song?,
    val durationMs: Long,
    val showFavorite: Boolean,
    val showPause: Boolean,
    val trackRevision: Long,
    val currentIndex: Int,
    val trackDirection: TrackDirection,
)

private fun PlayerUiState.forOverlay(): PlayerOverlayState {
    val entry = currentEntry ?: currentItemPreview
    val song = currentSong ?: entry?.song
    return PlayerOverlayState(
        song = song,
        durationMs = maxOf(durationMs, song?.durationMs ?: 0L, 1L),
        showFavorite = entry?.origin != PlaybackOrigin.SAVED,
        showPause = showPause,
        trackRevision = trackRevision,
        currentIndex = currentIndex,
        trackDirection = trackDirection,
    )
}

@Composable
internal fun PlayerOverlayScreen(
    container: AppContainer,
    reveal: State<Float>,
    coverBounds: () -> Rect?,
    onClose: () -> Unit,
    onDragStart: () -> Boolean,
    onDragProgress: (Float) -> Unit,
    onDragRelease: (Boolean) -> Unit,
    onOpenQueue: () -> Unit,
    onOpenVolume: () -> Unit,
    subPageProgress: () -> Float = { 0f },
    onSeekPreview: (Float?) -> Unit = {},
    artwork: NowPlayingArtwork,
    frostCache: PlayerFrostCache,
    bottomSwipeEnabled: Boolean = true,
    controlsEnabled: Boolean = true,
) {
    val connection = container.playerConnection
    val overlayFlow = remember(connection) { connection.state.map { it.forOverlay() }.distinctUntilChanged() }
    val state by overlayFlow.collectAsStateWithLifecycle(
        initialValue = remember(connection) { connection.state.value.forOverlay() },
    )
    val song = state.song
    val seekFraction = remember { mutableStateOf<Float?>(null) }
    val seeking = remember {
        derivedStateOf(structuralEqualityPolicy()) { seekFraction.value != null }
    }
    val scope = rememberCoroutineScope()

    val currentSubPageProgress = rememberUpdatedState(subPageProgress)
    val currentCoverBounds = rememberUpdatedState(coverBounds)
    val chromeVisible by remember {
        derivedStateOf(structuralEqualityPolicy()) { currentSubPageProgress.value() < 1f }
    }
    val controlsAlpha = remember(reveal) {
        derivedStateOf(structuralEqualityPolicy()) {
            val shown = ((reveal.value - 0.30f) / 0.70f).coerceIn(0f, 1f)
            shown * shown * (3f - 2f * shown)
        }
    }
    val frostVisible = remember(controlsAlpha) {
        derivedStateOf(structuralEqualityPolicy()) {
            controlsAlpha.value > 0f && currentSubPageProgress.value().coerceIn(0f, 1f) < 1f
        }
    }
    val density = LocalDensity.current
    val coverBlur = remember(density) { PlayerTransitionBlur(with(density) { PlayerSubPageCoverBlurRadius.toPx() }) }
    val controlsBlur = remember(density) { PlayerTransitionBlur(with(density) { PlayerSubPageChromeBlurRadius.toPx() }) }
    val staticBackdrop = remember { derivedStateOf { currentSubPageProgress.value() >= 1f } }
    val scrim = remember(reveal) {
        Modifier.fillMaxSize().graphicsLayer {
            compositingStrategy = CompositingStrategy.ModulateAlpha
            alpha = 0.58f * reveal.value.coerceIn(0f, 1f)
        }.background(Color.Black)
    }
    val backdrop = remember(reveal) {
        Modifier.fillMaxSize().graphicsLayer {
            compositingStrategy = CompositingStrategy.ModulateAlpha
            alpha = coverBackdropAlpha(reveal.value)
        }.background(Color.Black)
    }

    val frost = remember { FrostGeometry() }
    val placeFrostRoot: (LayoutCoordinates) -> Unit = remember(frost) { frost::placeRoot }
    val reportControlBounds: (String, LayoutCoordinates) -> Unit = remember(frost) { frost::report }
    val controlsTreatment = remember(controlsBlur) {
        Modifier.graphicsLayer {
            val p = currentSubPageProgress.value().coerceIn(0f, 1f)
            alpha = 1f - p
            val scale = 1f + 0.14f * p
            scaleX = scale
            scaleY = scale
            renderEffect = controlsBlur.at(p)
        }
    }

    val dragStart = rememberUpdatedState(onDragStart)
    val dragProgress = rememberUpdatedState(onDragProgress)
    val dragRelease = rememberUpdatedState(onDragRelease)
    val hasSong = song != null
    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned(placeFrostRoot)
            .crownScroll { delta ->
                if (hasSong && controlsEnabled) connection.seekBy((delta * 18).toLong())
            }
            .pointerInput(bottomSwipeEnabled) {
                if (!bottomSwipeEnabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (down.position.y < size.height * 0.85f) return@awaitEachGesture
                    val slop = viewConfiguration.touchSlop
                    val slopSquared = slop * slop
                    val span = (size.width * 0.55f).coerceAtLeast(1f)
                    var takeoverY: Float? = null
                    var commitDistance = 0f
                    var released = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            val moved = change.position - down.position
                            if (!change.pressed) {
                                released = true
                                if (takeoverY != null) {
                                    commitDistance = dampedDismiss((-moved.y - slop) / span)
                                    change.consume()
                                }
                                break
                            }
                            if (takeoverY == null) {
                                if (moved.getDistanceSquared() < slopSquared) continue
                                if (-moved.y < abs(moved.x) || !dragStart.value()) break
                                takeoverY = change.position.y
                            }
                            dragProgress.value(dampedDismiss((takeoverY - change.position.y) / span))
                            change.consume()
                        }
                    } finally {
                        if (takeoverY != null) dragRelease.value(released && commitDistance >= 0.18f)
                    }
                }
            }
    ) {
        if (song == null) {
            Column(
                Modifier.fillMaxSize().graphicsLayer { alpha = reveal.value.coerceIn(0f, 1f) }
                    .background(Color.Black),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = stringResource(R.string.player_nothing_playing),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp),
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Button(onClick = onClose, enabled = controlsEnabled, shape = LingerShapes.pill()) {
                    Text(stringResource(R.string.player_back))
                }
            }
            return@Box
        }

        val showFavorite = state.showFavorite
        val favoriteVisibility = animateFloatAsState(
            targetValue = if (showFavorite) 1f else 0f,
            animationSpec = FavoriteVisibilitySpring,
            label = "favorite-visibility",
        )
        val layoutDirection = LocalLayoutDirection.current
        val smallControlMotion = remember(density, layoutDirection) {
            val direction = if (layoutDirection == LayoutDirection.Ltr) 1f else -1f
            val inset = with(density) { (SmallControlSize.roundToPx() + SmallControlSpacing.roundToPx()) / 2f }
            SmallControlMotion(inset * direction)
        }
        val controlHoles = remember(frost, favoriteVisibility, smallControlMotion) {
            derivedStateOf { frost.controlShape(favoriteVisibility.value.coerceIn(0f, 1f), smallControlMotion) }
        }
        val frostTreatment = remember(controlsAlpha, controlsBlur, controlHoles) {
            Modifier.graphicsLayer {
                val shown = controlsAlpha.value
                val p = currentSubPageProgress.value().coerceIn(0f, 1f)
                compositingStrategy = CompositingStrategy.ModulateAlpha
                alpha = shown * (1f - p)
                if (shown <= 0f || p >= 1f) return@graphicsLayer
                val scale = 1f + 0.14f * p
                scaleX = scale
                scaleY = scale
                renderEffect = controlsBlur.at(p)
                clip = true
                shape = controlHoles.value
            }
        }

        Box(backdrop)

        val morph = remember(reveal) {
            Modifier.fillMaxSize().graphicsLayer {
                val shown = reveal.value
                val tucked = 1f - shown
                val bounds = if (tucked > 0f) currentCoverBounds.value() else null
                val startScale = bounds?.let { it.minDimension / size.minDimension.coerceAtLeast(1f) } ?: 0.62f
                val scale = shown + tucked * startScale
                scaleX = scale
                scaleY = scale
                translationX = bounds?.let { tucked * (it.center.x - size.width / 2f) } ?: 0f
                translationY = bounds?.let { tucked * (it.center.y - size.height / 2f) } ?: 0f
                clip = true
                shape = PlayerCoverCircle
                alpha = if (bounds != null) 1f else shown.coerceIn(0f, 1f)
            }
        }
        Box(morph) {
            NowPlayingCoverImage(
                artwork = artwork,
                modifier = Modifier.fillMaxSize().background(Color.Black),
                frostCache = frostCache,
                frostKind = PlayerFrost.SUB_PAGE,
                useCachedFrost = { staticBackdrop.value },
                liveBlur = { coverBlur.at(currentSubPageProgress.value().coerceIn(0f, 1f)) },
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .then(frostTreatment)
            ) {
                NowPlayingCoverImage(artwork, Modifier.fillMaxSize(), blur = PlayerFrostRadius,
                    drawArtwork = { frostVisible.value }, frostCache = frostCache)
            }
            Spacer(scrim)

            val duration = state.durationMs
            Box(
                Modifier
                    .fillMaxSize()
                    .then(controlsTreatment)
            ) {
                CircularPlayerRing(
                    progress = connection.progress,
                    visible = chromeVisible,
                    duration = duration,
                    onSeek = { fraction -> connection.seekTo((duration * fraction).toLong()) },
                    preview = seekFraction,
                    seeking = seeking,
                    onPreview = onSeekPreview,
                    inputEnabled = controlsEnabled,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = controlsAlpha.value },
                )

                val metaViewport = remember { mutableStateOf<LayoutCoordinates?>(null) }
                val titleMetrics = rememberBouncingLineMetrics(MaterialTheme.typography.titleSmall, 23.dp)
                val artistMetrics = rememberBouncingLineMetrics(MaterialTheme.typography.labelSmall, 17.dp)
                val metadataHeight = with(LocalDensity.current) { (titleMetrics.heightPx + artistMetrics.heightPx).toDp() }
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .onPlaced { metaViewport.value = it }
                        .padding(horizontal = 20.dp, vertical = 24.dp)
                        .wrapContentHeight(Alignment.CenterVertically)
                        .graphicsLayer { alpha = controlsAlpha.value },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        Modifier.fillMaxWidth().height(metadataHeight).offset(y = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val title = song.displayTitle()
                        val meta = remember(state.trackRevision, state.currentIndex, song.id, title, song.artist) {
                            SongMeta(state.trackRevision, state.currentIndex, song.id, title, song.artist)
                        }
                        val direction = state.trackDirection
                        RoundTextBand(viewport = { metaViewport.value }) {
                            FadingSongMeta(
                                meta = meta,
                                direction = direction,
                                titleMetrics = titleMetrics,
                                artistMetrics = artistMetrics,
                                seeking = seeking,
                                motionEnabled = chromeVisible,
                            )
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ControlButton(
                            onClick = { connection.previous() },
                            size = 44.dp,
                            iconRes = R.drawable.sym_skip_previous,
                            contentDescription = stringResource(R.string.player_previous_track),
                            iconSize = 24.dp,
                            boundsTag = "previous",
                            onBounds = reportControlBounds,
                            inputEnabled = controlsEnabled,
                        )
                        ControlButton(
                            onClick = { connection.toggle() },
                            size = 62.dp,
                            iconRes = if (state.showPause) R.drawable.sym_pause
                            else R.drawable.sym_play_arrow,
                            contentDescription = stringResource(
                                if (state.showPause) R.string.player_pause else R.string.player_play,
                            ),
                            iconSize = 35.dp,
                            boundsTag = "toggle",
                            onBounds = reportControlBounds,
                            inputEnabled = controlsEnabled,
                        )
                        ControlButton(
                            onClick = { connection.next() },
                            size = 44.dp,
                            iconRes = R.drawable.sym_skip_next,
                            contentDescription = stringResource(R.string.player_next_track),
                            iconSize = 24.dp,
                            boundsTag = "next",
                            onBounds = reportControlBounds,
                            inputEnabled = controlsEnabled,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.offset(y = (-5).dp),
                        horizontalArrangement = Arrangement.spacedBy(SmallControlSpacing),
                    ) {
                        MovingSmallControl(
                            tag = QueueControlTag,
                            visibility = favoriteVisibility,
                            motion = smallControlMotion,
                            onBounds = reportControlBounds,
                            icon = R.drawable.sym_queue_music,
                            description = stringResource(R.string.player_queue),
                            onClick = onOpenQueue,
                            inputEnabled = controlsEnabled,
                        )
                        PlayerFavoriteControl(
                            container, song, showFavorite, favoriteVisibility, scope, reportControlBounds, controlsEnabled,
                        )
                        MovingSmallControl(
                            tag = VolumeControlTag,
                            visibility = favoriteVisibility,
                            motion = smallControlMotion,
                            onBounds = reportControlBounds,
                            icon = R.drawable.sym_volume_up,
                            description = stringResource(R.string.player_volume),
                            onClick = onOpenVolume,
                            inputEnabled = controlsEnabled,
                        )
                    }
                }

                SeekTimeArc(fraction = seekFraction, seeking = seeking, totalMs = duration)
            }
        }
    }
}

@Composable
private fun MovingSmallControl(
    tag: String,
    visibility: State<Float>,
    motion: SmallControlMotion,
    onBounds: (String, LayoutCoordinates) -> Unit,
    icon: Int,
    description: String,
    onClick: () -> Unit,
    inputEnabled: Boolean,
) {
    val slot = remember(tag, onBounds) {
        Modifier.size(SmallControlSize).onGloballyPositioned { onBounds(tag, it) }
    }
    val slide = remember(tag, visibility, motion) {
        Modifier.graphicsLayer {
            translationX = motion.offsetX(tag, visibility.value.coerceIn(0f, 1f))
        }
    }
    Box(slot) {
        SmallControl(icon, description, onClick, modifier = slide, inputEnabled = inputEnabled)
    }
}

@Composable
private fun PlayerFavoriteControl(
    container: AppContainer,
    song: Song,
    visible: Boolean,
    visibility: State<Float>,
    scope: CoroutineScope,
    onBounds: (String, LayoutCoordinates) -> Unit,
    inputEnabled: Boolean,
) {
    val slot = remember(onBounds) {
        Modifier.size(SmallControlSize).onGloballyPositioned { onBounds(FavoriteControlTag, it) }
    }
    val maxBlurPx = with(LocalDensity.current) { FavoriteMaxBlur.toPx() }
    val motion = remember(visibility, maxBlurPx) {
        val blurLevels = arrayOfNulls<BlurEffect>(FavoriteBlurSteps + 1)
        Modifier.graphicsLayer {
            val shown = visibility.value.coerceIn(0f, 1f)
            alpha = shown
            scaleX = shown
            scaleY = shown
            val level = if (shown > 0f) {
                ((1f - shown) * 1.5f * FavoriteBlurSteps).roundToInt().coerceAtMost(FavoriteBlurSteps)
            } else 0
            clip = level != 0
            shape = CircleShape
            renderEffect = if (level == 0) null else blurLevels[level] ?: run {
                val radius = maxBlurPx * level / FavoriteBlurSteps
                BlurEffect(radius, radius, TileMode.Clamp).also { blurLevels[level] = it }
            }
        }
    }
    var lastEligibleSong by remember { mutableStateOf<Song?>(null) }
    if (visible) SideEffect { lastEligibleSong = song }
    val exiting by remember(visibility) { derivedStateOf { visibility.value > 0f } }
    val displayedSong = if (visible) song else if (exiting) lastEligibleSong else null
    Box(slot, contentAlignment = Alignment.Center) {
        if (displayedSong != null) {
            key(displayedSong.id) {
                FavoriteButton(
                    container = container,
                    song = displayedSong,
                    scope = scope,
                    modifier = if (visible) motion else motion.clearAndSetSemantics { hideFromAccessibility() },
                    inputEnabled = visible && inputEnabled,
                )
            }
        }
    }
}

@Composable
private fun FavoriteButton(
    container: AppContainer,
    song: Song,
    scope: CoroutineScope,
    modifier: Modifier,
    inputEnabled: Boolean,
) {
    val favoriteFlow = remember(container, song.id) {
        container.musicRepository.observeSong(song.id)
            .map { it?.starredAt != null }
            .distinctUntilChanged()
    }
    val isFavorite by favoriteFlow.collectAsStateWithLifecycle(initialValue = song.starredAt != null)
    var pendingFavorite by remember(song.id) { mutableStateOf<Boolean?>(null) }
    val shownFavorite = pendingFavorite ?: isFavorite
    LaunchedEffect(isFavorite, pendingFavorite) {
        if (pendingFavorite == isFavorite) pendingFavorite = null
    }

    val view = LocalView.current
    SmallControl(
        icon = R.drawable.sym_favorite_border,
        activeIconRes = R.drawable.sym_favorite,
        description = stringResource(
            if (shownFavorite) R.string.player_remove_favorite else R.string.player_add_favorite,
        ),
        onClick = {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            val target = !shownFavorite
            pendingFavorite = target
            scope.launch {
                val ok = container.musicRepository.setStarred(song, target)
                if (!ok) pendingFavorite = null
            }
        },
        modifier = modifier,
        active = shownFavorite,
        inputEnabled = inputEnabled,
    )
}

@Composable
private fun SeekTimeArc(fraction: State<Float?>, seeking: State<Boolean>, totalMs: Long) {
    val alpha = animateFloatAsState(
        targetValue = if (seeking.value) 1f else 0f,
        animationSpec = tween(160),
        label = "seek-arc-alpha",
    )
    val resources = LocalResources.current
    val locale = resources.configuration.locales[0]
    val template = remember(totalMs, resources, locale) {
        lazy(LazyThreadSafetyMode.NONE) {
            val text = resources.getString(R.string.player_seek_time, "\u0001", formatDuration(totalMs))
            text.substringBefore('\u0001') to text.substringAfter('\u0001')
        }
    }
    val playedSecond = remember(fraction, totalMs) {
        derivedStateOf(structuralEqualityPolicy()) {
            fraction.value?.let { (totalMs * it).toLong() / 1_000 } ?: -1L
        }
    }
    val textColor = MaterialTheme.colorScheme.onBackground
    val density = LocalDensity.current
    val style = MaterialTheme.typography.labelMedium
    val textSizePx = with(density) { style.fontSize.toPx() }
    val fade = remember(alpha, seeking) {
        Modifier.graphicsLayer {
            val shown = if (seeking.value) alpha.value else 0f
            this.alpha = if (shown > 0.01f) shown else 0f
        }
    }
    val drawing = remember(template, playedSecond, textColor, textSizePx) {
        Modifier.drawWithCache {
            val radius = size.minDimension / 2f - 26.dp.toPx()
            val center = Offset(size.width / 2f, size.height / 2f)
            val path by lazy(LazyThreadSafetyMode.NONE) {
                val rect = android.graphics.RectF(
                    center.x - radius, center.y - radius, center.x + radius, center.y + radius,
                )
                android.graphics.Path().apply { addArc(rect, 200f, 140f) }
            }
            val length by lazy(LazyThreadSafetyMode.NONE) { android.graphics.PathMeasure(path, false).length }
            val paint by lazy(LazyThreadSafetyMode.NONE) {
                android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    color = textColor.toArgb()
                    textSize = textSizePx
                }
            }
            var lastSecond = -1L
            var label = ""
            var offset = 0f
            onDrawBehind {
                val second = playedSecond.value
                if (second >= 0L) {
                    if (second != lastSecond) {
                        lastSecond = second
                        val (prefix, suffix) = template.value
                        label = prefix + formatDuration(second * 1_000) + suffix
                        offset = ((length - paint.measureText(label)) / 2f).coerceAtLeast(0f)
                    }
                    drawIntoCanvas { canvas ->
                        canvas.nativeCanvas.drawTextOnPath(label, path, offset, 0f, paint)
                    }
                }
            }
        }
    }
    Spacer(Modifier.fillMaxSize().then(fade).then(drawing))
}

private data class SongMeta(
    val revision: Long,
    val index: Int,
    val songId: String,
    val title: String,
    val artist: String,
) {
    fun sameTrackAs(other: SongMeta): Boolean = songId == other.songId &&
        (index == other.index || revision == other.revision)
}

private data class SongMetaSlot(val meta: SongMeta, val offset: Float = 0f, val id: Any = Any())

private class SongMetaRoll(val slots: List<SongMetaSlot>, val target: SongMetaSlot) {
    val shift = Animatable(0f)
    var velocity = 0f
}

@Composable
private fun FadingSongMeta(
    meta: SongMeta,
    direction: TrackDirection,
    titleMetrics: BouncingLineMetrics,
    artistMetrics: BouncingLineMetrics,
    seeking: State<Boolean>,
    motionEnabled: Boolean,
) {
    val alpha = animateFloatAsState(
        targetValue = if (seeking.value) 0f else 1f,
        animationSpec = tween(durationMillis = 180),
        label = "meta-fade",
    )
    var roll by remember {
        val initial = SongMetaSlot(meta)
        mutableStateOf(SongMetaRoll(listOf(initial), initial))
    }
    LaunchedEffect(meta, motionEnabled) {
        val previous = roll
        if (!motionEnabled) {
            if (previous.slots.size != 1 || previous.target.meta != meta || previous.target.offset != 0f) {
                val centered = SongMetaSlot(meta)
                roll = SongMetaRoll(listOf(centered), centered)
            }
            return@LaunchedEffect
        }
        if (previous.slots.size == 1 && previous.target.meta == meta) return@LaunchedEffect
        val shift = previous.shift.value
        val rebased = previous.slots.map { it.copy(offset = it.offset + shift) }
        val returning = rebased.firstOrNull { it.meta.sameTrackAs(meta) }
        val visible = rebased.filter { abs(it.offset) < 1f && it.id !== returning?.id }
        val target = returning?.copy(meta = meta) ?: SongMetaSlot(
            meta = meta,
            offset = if (direction == TrackDirection.BACKWARD) {
                (visible.minOfOrNull { it.offset } ?: 0f) - 1f
            } else {
                (visible.maxOfOrNull { it.offset } ?: 0f) + 1f
            },
        )
        val slots = visible + target
        val slide = SongMetaRoll(slots, target)
        roll = slide
        slide.shift.animateTo(
            targetValue = -target.offset,
            animationSpec = spring(dampingRatio = 0.9f, stiffness = 125f, visibilityThreshold = 0.01f),
            initialVelocity = previous.velocity.takeIf { it * target.offset < 0f } ?: 0f,
        ) { slide.velocity = velocity }
        val centered = target.copy(offset = 0f)
        roll = SongMetaRoll(listOf(centered), centered)
    }
    val slide = roll
    Box(Modifier.fillMaxWidth().clipToBounds().graphicsLayer { this.alpha = alpha.value }) {
        for (slot in slide.slots) {
            key(slot.id) {
                val motion = Modifier.graphicsLayer {
                    translationX = size.width * (slot.offset + slide.shift.value)
                }
                PlayerSongMetaLines(
                    meta = slot.meta,
                    modifier = if (slot.id === slide.target.id) motion else motion.semantics { hideFromAccessibility() },
                    titleMetrics = titleMetrics,
                    artistMetrics = artistMetrics,
                    motionEnabled = motionEnabled,
                )
            }
        }
    }
}

@Composable
private fun PlayerSongMetaLines(
    meta: SongMeta,
    modifier: Modifier,
    titleMetrics: BouncingLineMetrics,
    artistMetrics: BouncingLineMetrics,
    motionEnabled: Boolean,
) {
    Column(modifier.fillMaxWidth()) {
        BouncingLine(
            meta.title,
            MaterialTheme.typography.titleSmall,
            MaterialTheme.colorScheme.onSurface,
            metrics = titleMetrics,
            motionEnabled = motionEnabled,
        )
        BouncingLine(
            meta.artist,
            MaterialTheme.typography.labelSmall,
            MaterialTheme.colorScheme.onSurfaceVariant,
            metrics = artistMetrics,
            motionEnabled = motionEnabled,
        )
    }
}

@Composable
private fun CircularPlayerRing(
    progress: StateFlow<PlayerProgress>,
    visible: Boolean,
    duration: Long,
    onSeek: (Float) -> Unit,
    preview: MutableState<Float?>,
    seeking: State<Boolean>,
    onPreview: (Float?) -> Unit,
    inputEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val progressState = if (visible) progress.collectAsStateWithLifecycle() else null
    val currentProgressState = rememberUpdatedState(progressState)
    val currentDuration = rememberUpdatedState(duration)
    val currentProgress = remember(progress, currentDuration) {
        derivedStateOf(structuralEqualityPolicy()) {
            val position = currentProgressState.value?.value?.positionMs ?: progress.value.positionMs
            (position.toFloat() / currentDuration.value).coerceIn(0f, 1f)
        }
    }
    val seek = rememberUpdatedState(onSeek)
    val reportPreview = rememberUpdatedState(onPreview)
    val pendingState = remember { mutableStateOf<Float?>(null) }
    var pending by pendingState
    LaunchedEffect(pending) {
        val dropped = pending ?: return@LaunchedEffect
        withTimeoutOrNull(900L) {
            snapshotFlow { currentProgress.value }.first { abs(it - dropped) < 0.02f }
        }
        if (pending == dropped) pending = null
    }

    Box(
        modifier.pointerInput(inputEnabled) {
            if (!inputEnabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (down.isConsumed) return@awaitEachGesture
                if (down.position.y > size.height * 0.85f) {
                    return@awaitEachGesture
                }
                val center = Offset(size.width / 2f, size.height / 2f)

                fun angleAt(position: Offset): Float {
                    val vector = position - center
                    return Math.toDegrees(
                        atan2(vector.y.toDouble(), vector.x.toDouble())
                    ).toFloat()
                }

                val slop = viewConfiguration.touchSlop
                val slopSquared = slop * slop
                var firstPosition = down.position
                var downward = false
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed || change.isConsumed) return@awaitEachGesture
                    val moved = change.position - down.position
                    firstPosition = change.position
                    if (moved.getDistanceSquared() < slopSquared) continue
                    downward = moved.y > 0f && moved.y > abs(moved.x)
                    down.consume()
                    change.consume()
                    break
                }
                if (downward) return@awaitEachGesture

                val startProgress = currentProgress.value
                var lastAngle = angleAt(down.position)
                var turned = 0f
                var currentPreview = startProgress
                preview.value = currentPreview
                reportPreview.value(startProgress)
                down.consume()
                try {
                    run {
                        val angle = angleAt(firstPosition)
                        var delta = angle - lastAngle
                        if (delta > 180f) delta -= 360f
                        if (delta < -180f) delta += 360f
                        turned += delta
                        lastAngle = angle
                        currentPreview = (startProgress + turned / 360f).coerceIn(0f, 1f)
                        preview.value = currentPreview
                    }
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        val angle = angleAt(change.position)
                        var delta = angle - lastAngle
                        if (delta > 180f) delta -= 360f
                        if (delta < -180f) delta += 360f
                        turned += delta
                        lastAngle = angle
                        currentPreview = (startProgress + turned / 360f).coerceIn(0f, 1f)
                        preview.value = currentPreview
                        change.consume()
                    }
                } finally {
                    pending = currentPreview
                    seek.value(currentPreview)
                    preview.value = null
                    reportPreview.value(null)
                }
            }
        }
    ) {
        if (visible) RingGraphic(currentProgress, preview, seeking, pendingState)
    }
}

private val RingDragTween = tween<Float>(80)
private val RingPlaybackTween = tween<Float>(300)

@Composable
private fun RingGraphic(
    playback: State<Float>,
    preview: State<Float?>,
    seeking: State<Boolean>,
    pending: State<Float?>,
) {
    val thickness = animateDpAsState(
        targetValue = if (seeking.value) 6.dp else 3.dp,
        label = "ring-thickness",
    )
    val shown = remember(playback, preview, pending) {
        Animatable(Snapshot.withoutReadObservation { preview.value ?: pending.value ?: playback.value })
    }
    LaunchedEffect(shown) {
        snapshotFlow {
            val dragged = preview.value
            (dragged ?: pending.value ?: playback.value) to (dragged != null)
        }.collect { (fraction, dragging) ->
            launch {
                if (fraction != shown.targetValue) {
                    shown.animateTo(fraction, if (dragging) RingDragTween else RingPlaybackTween)
                }
            }
        }
    }
    val activeColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.20f)
    val drawing = remember(thickness, shown, activeColor, trackColor) {
        Modifier.fillMaxSize().drawWithCache {
            val halfSize = size.minDimension / 2f
            val center = Offset(size.width / 2f, size.height / 2f)
            var trackStyle = Stroke()
            var activeStyle = Stroke(cap = StrokeCap.Round)
            onDrawBehind {
                val stroke = thickness.value.toPx()
                if (stroke != trackStyle.width) {
                    trackStyle = Stroke(stroke)
                    activeStyle = Stroke(stroke, cap = StrokeCap.Round)
                }
                val radius = halfSize - stroke
                drawCircle(color = trackColor, radius = radius, style = trackStyle)
                val fraction = shown.value
                if (fraction > 0f) {
                    drawArc(
                        color = activeColor,
                        startAngle = -90f,
                        sweepAngle = 360f * fraction.coerceIn(0f, 1f),
                        useCenter = false,
                        topLeft = Offset(center.x - radius, center.y - radius),
                        size = Size(radius * 2f, radius * 2f),
                        style = activeStyle,
                    )
                }
            }
        }
    }
    Spacer(drawing)
}

@Composable
private fun ControlButton(
    onClick: () -> Unit,
    size: Dp,
    iconRes: Int,
    contentDescription: String,
    iconSize: Dp,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    boundsTag: String? = null,
    onBounds: ((String, LayoutCoordinates) -> Unit)? = null,
    activeIconRes: Int = iconRes,
    crossfadeIcon: Boolean = false,
    inputEnabled: Boolean = true,
) {
    val veilColor = if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.62f)
    else Color.White.copy(alpha = 0.12f)
    val veil = if (crossfadeIcon) {
        val animated = androidx.compose.animation.animateColorAsState(
            targetValue = veilColor,
            animationSpec = tween(260),
            label = "control-veil",
        )
        remember(animated) { Modifier.drawBehind { drawRect(animated.value) } }
    } else {
        remember(veilColor) { Modifier.drawBehind { drawRect(veilColor) } }
    }
    val reportBounds = remember(boundsTag, onBounds) {
        if (boundsTag != null && onBounds != null) {
            Modifier.onGloballyPositioned { onBounds(boundsTag, it) }
        } else Modifier
    }
    Box(
        modifier
            .size(size)
            .then(reportBounds)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.10f))
            .then(if (inputEnabled) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.matchParentSize().then(veil))
        if (crossfadeIcon) {
            androidx.compose.animation.Crossfade(
                targetState = active,
                animationSpec = tween(240),
                label = "control-icon",
            ) { on ->
                Icon(
                    painter = painterResource(if (on) activeIconRes else iconRes),
                    contentDescription = contentDescription,
                    modifier = Modifier.size(iconSize),
                    tint = if (on) MaterialTheme.colorScheme.onPrimary else Color.White,
                )
            }
        } else {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = contentDescription,
                modifier = Modifier.size(iconSize),
                tint = if (active) MaterialTheme.colorScheme.onPrimary else Color.White,
            )
        }
    }
}

@Composable
private fun SmallControl(
    icon: Int,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    activeIconRes: Int = icon,
    inputEnabled: Boolean = true,
) {
    ControlButton(
        onClick = onClick,
        size = SmallControlSize,
        iconRes = icon,
        contentDescription = description,
        iconSize = 17.dp,
        modifier = modifier,
        active = active,
        activeIconRes = activeIconRes,
        crossfadeIcon = activeIconRes != icon,
        inputEnabled = inputEnabled,
    )
}

private data class QueueScreenState(
    val queue: List<Song>,
    val queueEntries: List<PlaybackEntry>,
    val playbackOrder: List<Int>,
    val currentIndex: Int,
    val hasPreview: Boolean,
    val playMode: PlayMode,
    val listLoop: Boolean,
    val timerRunning: Boolean,
)

private fun PlayerUiState.forQueue() = QueueScreenState(
    queue, queueEntries, playbackOrder, currentIndex, currentItemPreview != null,
    playMode, listLoop, sleepEndsAtMs > 0L,
)

@Composable
internal fun QueueScreen(
    container: AppContainer,
    pageProgress: () -> Float,
    onPageProgress: (Float) -> Unit,
    onPageRelease: (finishClose: Boolean) -> Unit,
) {
    val connection = container.playerConnection
    val queueFlow = remember(connection) { connection.state.map { it.forQueue() }.distinctUntilChanged() }
    val state by queueFlow.collectAsStateWithLifecycle(initialValue = remember(connection) { connection.state.value.forQueue() })
    val listState = rememberTransformingLazyColumnState()
    val artworkGate = rememberListArtworkGate(listState)
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    var actionIndex by remember { mutableStateOf<Int?>(null) }
    var editing by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }
    var fadeLastThirty by remember { mutableStateOf(connection.state.value.sleepFadeLastThirty) }
    val modeChanges = remember { Mutex() }
    var titleHint by remember { mutableStateOf<Int?>(null) }
    var titleReset by remember { mutableStateOf<Job?>(null) }

    fun showTitleHint(label: Int) {
        titleReset?.cancel()
        titleHint = label
        titleReset = scope.launch {
            delay(2_000L + LIST_TITLE_FADE_OUT_MS + LIST_TITLE_FADE_IN_MS)
            titleHint = null
        }
    }

    val reorder = remember { ReorderState() }
    val editAlpha = animateFloatAsState(
        targetValue = if (editing) 1f else 0f,
        animationSpec = tween(180),
        label = "queue-edit-alpha",
    )

    LaunchedEffect(showSleep) {
        if (!showSleep) {
            listState.scrollToItem(0)
            withFrameNanos { }
            listState.requestScrollToItem(0)
        }
    }

    val rawKeys = remember(state.queue) {
        val seen = HashMap<String, Int>()
        state.queue.map { item ->
            val occurrence = seen[item.id] ?: 0
            seen[item.id] = occurrence + 1
            "${item.id}#$occurrence"
        }
    }
    val songByKey = remember(state.queue, rawKeys) {
        rawKeys.indices.associate { rawKeys[it] to state.queue[it] }
    }
    val rawIndexByKey = remember(state.queue, rawKeys) {
        rawKeys.indices.associate { rawKeys[it] to it }
    }
    val playOrder = remember(state.queue, state.playbackOrder) {
        state.playbackOrder
            .takeIf { it.size == state.queue.size && it.distinct().size == state.queue.size }
            ?: state.queue.indices.toList()
    }
    val startAt = remember(playOrder, state.currentIndex) {
        playOrder.indexOf(state.currentIndex).coerceAtLeast(0)
    }
    val baseKeys = remember(playOrder, startAt, rawKeys) {
        playOrder.subList(startAt, playOrder.size).map { rawKeys[it] }
    }

    var manualKeys by remember { mutableStateOf<List<String>?>(null) }
    var editKeys by remember { mutableStateOf<List<String>?>(null) }
    val displayKeys = editKeys ?: manualKeys ?: baseKeys
    LaunchedEffect(baseKeys) {
        val manual = manualKeys ?: return@LaunchedEffect
        if (baseKeys == manual) manualKeys = null
    }
    val (songCount, totalDuration) = remember(displayKeys, songByKey) {
        var count = 0
        var duration = 0L
        for (key in displayKeys) {
            val song = songByKey[key] ?: continue
            count++
            duration += song.durationMs
        }
        count to formatTotalDuration(duration)
    }

    val orderNow = remember { java.util.concurrent.atomic.AtomicReference<List<String>>(emptyList()) }
    androidx.compose.runtime.SideEffect { orderNow.set(displayKeys) }

    fun moveLocal(from: Int, to: Int) {
        if (from <= 0 || to <= 0 || from == to) return
        val current = orderNow.get().ifEmpty { displayKeys }
        if (from !in current.indices || to !in current.indices) return
        val next = current.toMutableList()
        next.add(to, next.removeAt(from))
        editKeys = next
        manualKeys = next
        orderNow.set(next)
    }

    fun pushOrder() {
        val keys = orderNow.get()
        val suffix = keys.mapNotNull { rawIndexByKey[it] }
        if (suffix.size != keys.size) return
        val prefix = playOrder.take(startAt)
        val full = prefix + suffix
        if (full.size != state.queue.size || full.distinct().size != full.size) return
        if (full == playOrder) return
        scope.launch {
            container.playerConnection.reorderQueueTo(full, startIndex = prefix.size)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.42f))
            .predictiveSwipeBack(
                progress = pageProgress,
                onProgress = onPageProgress,
                onRelease = onPageRelease,
            ),
    ) {
        ClockScreenScaffold(scrollState = listState) { padding ->
            ArtworkLazyColumn(
                state = listState,
                gate = artworkGate,
                contentPadding = padding.roundScrollPadding(),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "top", contentType = "top") {
                    ListTopBar(
                        title = stringResource(titleHint ?: R.string.player_queue),
                        animateTitle = true,
                        subtitle = stringResource(
                            R.string.player_queue_summary,
                            pluralStringResource(R.plurals.player_track_count, songCount, songCount),
                            totalDuration,
                        ),
                    )
                }
                if (state.timerRunning) {
                    item(key = "timer", contentType = "status") {
                        QueueTimerLine(container = container)
                    }
                }
                item(key = "modes", contentType = "top") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(
                            6.dp,
                            Alignment.CenterHorizontally,
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconPillButton(
                            iconRes = when (state.playMode) {
                                PlayMode.REPEAT_ONE -> R.drawable.sym_repeat_one
                                PlayMode.SHUFFLE -> R.drawable.sym_shuffle
                                PlayMode.SEQUENTIAL -> R.drawable.sym_arrow_right_alt
                            },
                            contentDescription = when (state.playMode) {
                                PlayMode.REPEAT_ONE -> stringResource(R.string.player_order_repeat_one)
                                PlayMode.SHUFFLE -> stringResource(R.string.player_order_shuffle)
                                PlayMode.SEQUENTIAL -> stringResource(R.string.player_order_sequential)
                            },
                            active = false,
                            tint = MaterialTheme.colorScheme.primary,
                            onClick = {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                scope.launch {
                                    modeChanges.withLock {
                                        val next = when (connection.state.value.playMode) {
                                            PlayMode.REPEAT_ONE -> PlayMode.SHUFFLE
                                            PlayMode.SHUFFLE -> PlayMode.SEQUENTIAL
                                            PlayMode.SEQUENTIAL -> PlayMode.REPEAT_ONE
                                        }
                                        if (connection.setPlayMode(next)) {
                                            showTitleHint(when (next) {
                                                PlayMode.REPEAT_ONE -> R.string.player_mode_repeat_one
                                                PlayMode.SHUFFLE -> R.string.player_mode_shuffle
                                                PlayMode.SEQUENTIAL -> R.string.player_mode_sequential
                                            })
                                        }
                                    }
                                }
                            },
                        )
                        IconPillButton(
                            iconRes = R.drawable.sym_repeat,
                            contentDescription = stringResource(
                                if (state.listLoop) R.string.player_repeat_queue else R.string.player_play_once,
                            ),
                            active = state.listLoop,
                            onClick = {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                scope.launch {
                                    modeChanges.withLock {
                                        val enabled = !connection.state.value.listLoop
                                        if (connection.setListLoop(enabled)) {
                                            showTitleHint(
                                                if (enabled) R.string.player_list_loop_on else R.string.player_list_loop_off,
                                            )
                                        }
                                    }
                                }
                            },
                        )
                        SortPillButton(
                            editing = editing,
                            onClick = {
                                if (state.hasPreview) return@SortPillButton
                                if (editing) {
                                    editing = false
                                    editKeys = null
                                    pushOrder()
                                } else {
                                    editKeys = displayKeys
                                    editing = true
                                }
                            },
                        )
                        IconPillButton(
                            iconRes = R.drawable.sym_timer,
                            contentDescription = stringResource(
                                if (state.timerRunning) R.string.player_timer_running else R.string.player_timer,
                            ),
                            active = state.timerRunning,
                            onClick = { showSleep = true },
                        )
                    }
                }
                if (displayKeys.isEmpty() && !state.hasPreview) {
                    item(key = "empty", contentType = "status") {
                        Text(
                            text = stringResource(R.string.player_empty_queue),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                items(
                    count = displayKeys.size,
                    key = { index -> displayKeys[index] },
                    contentType = { "queue" },
                ) { index ->
                    val key = displayKeys[index]
                    val item = songByKey[key] ?: return@items
                    val current = index == 0
                    val rawIndex = rawIndexByKey[key] ?: -1
                    val rowModifier = if (editing) {
                        Modifier
                            .fillMaxWidth()
                            .reorderItem(
                                key = key,
                                index = index,
                                state = reorder,
                                listState = listState,
                                leadingItems = if (state.timerRunning) 3 else 2,
                                itemCount = { displayKeys.size },
                                enabled = index > 0,
                                minIndex = 1,
                                onCommit = { from, to -> moveLocal(from, to) },
                                onCommitEnd = { pushOrder() },
                            )
                    } else Modifier.fillMaxWidth()
                    Box(rowModifier) {
                        val coverSource = remember(item, state.queueEntries, rawIndex, container.artworkRepository) {
                            state.queueEntries.getOrNull(rawIndex)?.let { entry ->
                                val local = entry.localUri?.let(Uri::parse)
                                if (local != null && entry.origin == PlaybackOrigin.SAVED) {
                                    ArtworkSource.Embedded(local)
                                } else container.artworkRepository.song(item)
                            } ?: container.artworkRepository.song(item)
                        }
                        LingerListRow(
                            title = item.displayTitle(),
                            subtitle = remember(item.artist, item.album) {
                                listOf(item.artist, item.album).filter { it.isNotBlank() }.joinToString(" · ")
                            },
                            onClick = {
                                if (!editing && rawIndex >= 0) {
                                    container.playerConnection.playAt(rawIndex)
                                }
                            },
                            onLongClick = if (editing) null else ({ actionIndex = index }),
                            coverSource = coverSource,
                            artwork = container.artworkRepository,
                            trailingText = remember(item.durationMs) { formatDuration(item.durationMs) },
                            trailingIconRes = if (editing) R.drawable.sym_drag_handle else null,
                            trailingAlpha = { if (editing) editAlpha.value else 1f - editAlpha.value },
                            accent = if (current) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface,
                            playing = current,
                        )
                    }
                }
            }
        }
        Dialog(visible = showSleep, onDismissRequest = { showSleep = false }) {
            val timerState by connection.state.collectAsStateWithLifecycle()
            SleepTimerDialog(
                state = timerState,
                fadeLastThirty = fadeLastThirty,
                onToggleFadeLastThirty = { enabled ->
                    fadeLastThirty = enabled
                    val remaining = if (timerState.sleepEndsAtMs > 0) {
                        ((timerState.sleepEndsAtMs - System.currentTimeMillis()) / 60_000L)
                            .toInt().coerceAtLeast(1)
                    } else 0
                    if (timerState.sleepEndsAtMs > 0) {
                        connection.setSleepTimer(remaining, timerState.sleepFinishSong, enabled)
                    }
                },
                onPick = { minutes ->
                    showSleep = false
                    connection.setSleepTimer(minutes, timerState.sleepFinishSong, fadeLastThirty)
                },
                onToggleFinishSong = { enabled ->
                    val remaining = if (timerState.sleepEndsAtMs > 0) {
                        ((timerState.sleepEndsAtMs - System.currentTimeMillis()) / 60_000L)
                            .toInt().coerceAtLeast(1)
                    } else {
                        0
                    }
                    container.playerConnection.setSleepTimer(remaining, enabled, fadeLastThirty)
                },
                onCancelTimer = {
                    showSleep = false
                    connection.setSleepTimer(0, timerState.sleepFinishSong, false)
                },
                onDismiss = { showSleep = false },
            )
        }
        Dialog(visible = actionIndex != null, onDismissRequest = { actionIndex = null }) {
            val index = actionIndex ?: return@Dialog
            Column(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp)
                    .padding(top = 26.dp, bottom = 40.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BouncingLine(
                    text = displayKeys.getOrNull(index)?.let(songByKey::get)?.displayTitle().orEmpty(),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.width(120.dp),
                )
                if (index > 0) {
                    QueueAction(stringResource(R.string.player_move_to_top)) {
                        if (index > 1) {
                            moveLocal(index, 1)
                            pushOrder()
                        }
                        actionIndex = null
                    }
                }
                QueueAction(stringResource(R.string.player_remove_from_queue)) {
                    val raw = displayKeys.getOrNull(index)?.let { rawIndexByKey[it] } ?: -1
                    if (raw >= 0) container.playerConnection.removeQueueItem(raw)
                    actionIndex = null
                }
                QueueAction(stringResource(R.string.player_cancel)) { actionIndex = null }
            }
        }
    }
}

private val SLEEP_OPTIONS = listOf(1, 5, 10, 15, 20, 30, 45, 60, 120)

@Composable
private fun timerRemainingText(totalSeconds: Long): String {
    val hours = (totalSeconds / 3_600L).toInt()
    val minutes = (totalSeconds % 3_600L / 60L).toInt()
    val seconds = (totalSeconds % 60L).toInt()
    return when {
        hours > 0 -> stringResource(
            R.string.player_timer_duration_pair,
            pluralStringResource(R.plurals.player_timer_hours, hours, hours),
            pluralStringResource(R.plurals.player_timer_minutes, minutes, minutes),
        )
        minutes > 0 -> stringResource(
            R.string.player_timer_duration_pair,
            pluralStringResource(R.plurals.player_timer_minutes, minutes, minutes),
            pluralStringResource(R.plurals.player_timer_seconds, seconds, seconds),
        )
        else -> pluralStringResource(R.plurals.player_timer_seconds, seconds, seconds)
    }
}

@Composable
private fun timerClockText(minute: Long): String {
    val locale = LocalResources.current.configuration.locales[0]
    val context = LocalContext.current
    val formatter = remember(locale, context) {
        val skeleton = if (DateFormat.is24HourFormat(context)) "Hm" else "hm"
        SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
    }
    return remember(formatter, minute) { formatter.format(Date(minute * 60_000L)) }
}

@Composable
private fun QueueTimerLine(container: AppContainer) {
    val state by container.playerConnection.state.collectAsStateWithLifecycle()
    val progress = if (state.sleepFinishSong && state.isPlaying) {
        container.playerConnection.progress.collectAsStateWithLifecycle()
    } else null
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.sleepEndsAtMs, state.sleepFinishSong) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val label = remember(progress, state.durationMs, state.sleepEndsAtMs) {
        derivedStateOf(structuralEqualityPolicy()) {
            val currentTime = now
            val songLeftMs = progress?.let { (state.durationMs - it.value.positionMs).coerceAtLeast(0L) } ?: 0L
            val stopAt = maxOf(state.sleepEndsAtMs, currentTime + songLeftMs)
            val remainingSeconds = ((stopAt - currentTime).coerceAtLeast(0L) + 999L) / 1_000L
            remainingSeconds to (stopAt / 60_000L)
        }
    }
    val (remainingSeconds, endMinute) = label.value
    BouncingLine(
        text = stringResource(
            R.string.player_timer_status,
            timerRemainingText(remainingSeconds),
            timerClockText(endMinute),
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        restartOnTextChange = false,
    )
}

@Composable
private fun SleepTimerDialog(
    state: PlayerUiState,
    onPick: (Int) -> Unit,
    onToggleFinishSong: (Boolean) -> Unit,
    fadeLastThirty: Boolean,
    onToggleFadeLastThirty: (Boolean) -> Unit,
    onCancelTimer: () -> Unit,
    onDismiss: () -> Unit,
) {
    val running = state.sleepEndsAtMs > 0
    val remainingMin = if (running) {
        ((state.sleepEndsAtMs - System.currentTimeMillis() + 59_999L) / 60_000L)
            .toInt().coerceAtLeast(1)
    } else {
        0
    }
    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 10.dp)
            .padding(top = 20.dp, bottom = 44.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(stringResource(R.string.player_timer), style = MaterialTheme.typography.titleSmall)
        SwitchButton(
            checked = fadeLastThirty,
            onCheckedChange = onToggleFadeLastThirty,
            modifier = Modifier.fillMaxWidth(),
            shape = LingerShapes.pill(),
        ) {
            Text(
                stringResource(R.string.player_timer_fade_last_thirty),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        SwitchButton(
            checked = state.sleepFinishSong,
            onCheckedChange = onToggleFinishSong,
            modifier = Modifier.fillMaxWidth(),
            shape = LingerShapes.pill(),
        ) {
            Text(
                stringResource(R.string.player_timer_finish_track),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(2.dp))
        if (running) {
            Button(
                onClick = onCancelTimer,
                modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
                shape = LingerShapes.pill(),
                colors = ButtonDefaults.filledTonalButtonColors(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Text(
                    stringResource(R.string.player_timer_turn_off),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        SLEEP_OPTIONS.forEach { minutes ->
            val label = if (minutes < 60) {
                pluralStringResource(R.plurals.player_timer_minutes, minutes, minutes)
            } else {
                val hours = minutes / 60
                pluralStringResource(R.plurals.player_timer_hours, hours, hours)
            }
            val selected = running && remainingMin == minutes
            Button(
                onClick = { onPick(minutes) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
                shape = LingerShapes.pill(),
                colors = if (selected) ButtonDefaults.buttonColors()
                else ButtonDefaults.filledTonalButtonColors(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Button(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
            shape = LingerShapes.pill(),
            colors = ButtonDefaults.filledTonalButtonColors(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Text(stringResource(R.string.player_cancel), maxLines = 1)
        }
    }
}

@Composable
private fun QueueAction(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
        shape = LingerShapes.pill(),
        colors = ButtonDefaults.filledTonalButtonColors(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Text(text, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

private const val VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION"
private const val EXTRA_VOLUME_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"

private const val ARC_START = 150f
private const val ARC_SWEEP = 240f
private val VolumeArcInset = 40.dp
private val VolumeArcTouchRadius = 18.dp

private fun volumeAngle(vector: Offset): Float =
    Math.toDegrees(atan2(vector.y.toDouble(), vector.x.toDouble())).toFloat()

private fun volumeArcHitAngle(vector: Offset, radius: Float, touchRadius: Float): Float? {
    if (radius <= 0f || abs(vector.getDistance() - radius) > touchRadius) return null
    val angle = volumeAngle(vector)
    val fromStart = (angle - ARC_START + 360f) % 360f
    val endSlop = (57.3f * touchRadius / radius).coerceAtMost(25f)
    return angle.takeIf { fromStart <= ARC_SWEEP + endSlop || fromStart >= 360f - endSlop }
}

@Composable
fun VolumeScreen(
    container: AppContainer,
    pageProgress: () -> Float,
    onPageProgress: (Float) -> Unit,
    onPageRelease: (finishClose: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val audioManager = remember {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    val maxVolume = remember {
        audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    }

    fun systemStep(): Int =
        audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVolume)

    val initialStep = remember(audioManager, maxVolume) { systemStep() }
    val stepState = remember { mutableIntStateOf(initialStep) }
    var step by stepState
    var appliedStep by remember { mutableIntStateOf(initialStep) }
    val touchingArcState = remember { mutableStateOf(false) }
    val draggingState = remember { mutableStateOf(false) }
    var touchingArc by touchingArcState
    var dragging by draggingState
    val view = LocalView.current
    val density = LocalDensity.current
    val arcInsetPx = with(density) { VolumeArcInset.toPx() }
    val touchRadiusPx = with(density) { VolumeArcTouchRadius.toPx() }
    LaunchedEffect(Unit) { container.playerConnection.setVolume(1f) }

    DisposableEffect(audioManager) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (dragging) return
                val stream = intent?.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, -1) ?: -1
                if (stream == AudioManager.STREAM_MUSIC) {
                    val current = systemStep()
                    step = current
                    appliedStep = current
                }
            }
        }
        context.registerReceiver(
            receiver,
            IntentFilter(VOLUME_CHANGED_ACTION),
            Context.RECEIVER_NOT_EXPORTED,
        )
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    fun applyStep(target: Int) {
        val next = target.coerceIn(0, maxVolume)
        if (next == step) return
        step = next
        if (next == appliedStep) return
        appliedStep = next
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.35f))
            .predictiveSwipeBack(
                progress = pageProgress,
                onProgress = onPageProgress,
                onRelease = onPageRelease,
                canStart = { down, size ->
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val radius = minOf(size.width, size.height) / 2f - arcInsetPx
                    volumeArcHitAngle(down - center, radius, touchRadiusPx) == null
                },
            )
    ) {
        val highlighted = remember {
            derivedStateOf(structuralEqualityPolicy()) { touchingArc || dragging }
        }
        VolumeArcGraphic(
            step = stepState,
            maxVolume = maxVolume,
            highlighted = highlighted,
            insetPx = arcInsetPx,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(arcInsetPx, touchRadiusPx) {
                    val deadZone = 16.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val radius = minOf(size.width, size.height) / 2f - arcInsetPx
                        val startAngle = volumeArcHitAngle(down.position - center, radius, touchRadiusPx)
                        val slop = viewConfiguration.touchSlop
                        val slopSquared = slop * slop
                        var lastAngle = startAngle ?: 0f
                        var position = 0f
                        var canShowEnteredArc = false
                        touchingArc = startAngle != null && !down.isConsumed
                        try {
                            if (down.isConsumed) return@awaitEachGesture
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed || change.isConsumed) break
                                if (startAngle == null) {
                                    if (!canShowEnteredArc) {
                                        val moved = change.position - down.position
                                        if (moved.getDistanceSquared() <= slopSquared) continue
                                        awaitPointerEvent(PointerEventPass.Final)
                                        if (change.isConsumed || moved.x > abs(moved.y)) break
                                        canShowEnteredArc = true
                                    }
                                    touchingArc = volumeArcHitAngle(change.position - center, radius, touchRadiusPx) != null
                                    continue
                                }
                                if (!dragging) {
                                    val moved = change.position - down.position
                                    if (moved.getDistanceSquared() < slopSquared) {
                                        touchingArc = volumeArcHitAngle(change.position - center, radius, touchRadiusPx) != null
                                        continue
                                    }
                                    dragging = true
                                    position = step.toFloat()
                                }
                                val vector = change.position - center
                                if (vector.getDistance() >= deadZone) {
                                    val angle = volumeAngle(vector)
                                    var delta = angle - lastAngle
                                    if (delta > 180f) delta -= 360f
                                    if (delta < -180f) delta += 360f
                                    lastAngle = angle
                                    position = (position + delta / ARC_SWEEP * maxVolume)
                                        .coerceIn(0f, maxVolume.toFloat())
                                    applyStep(position.roundToInt())
                                }
                                change.consume()
                            }
                        } finally {
                            touchingArc = false
                            dragging = false
                        }
                    }
                },
        )

        val muted by remember { derivedStateOf(structuralEqualityPolicy()) { step == 0 } }
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                painter = painterResource(
                    if (muted) R.drawable.sym_volume_off
                    else R.drawable.sym_volume_up
                ),
                contentDescription = stringResource(R.string.player_volume),
                modifier = Modifier.size(30.dp),
                tint = Color.White,
            )
        }
    }
}

@Composable
private fun VolumeArcGraphic(
    step: IntState,
    maxVolume: Int,
    highlighted: State<Boolean>,
    insetPx: Float,
    modifier: Modifier,
) {
    val accent = MaterialTheme.colorScheme.primary
    val shownVolume = animateFloatAsState(
        targetValue = step.intValue / maxVolume.toFloat(),
        animationSpec = VolumeArcTween,
        label = "volume-arc",
    )
    val strokeWidth = animateDpAsState(
        targetValue = if (highlighted.value) 15.dp else 11.dp,
        animationSpec = VolumeStrokeTween,
        label = "volume-stroke",
    )
    val drawing = remember(shownVolume, strokeWidth, accent, insetPx) {
        Modifier.graphicsLayer().drawWithCache {
            val radius = size.minDimension / 2f - insetPx
            val topLeft = Offset(size.width / 2f - radius, size.height / 2f - radius)
            val arcSize = Size(radius * 2f, radius * 2f)
            val fill = Brush.linearGradient(
                colors = listOf(accent.copy(alpha = 0.85f), accent),
                start = Offset(0f, size.height),
                end = Offset(size.width * 0.6f, 0f),
            )
            val track = Color.White.copy(alpha = 0.55f)
            var style = Stroke(cap = StrokeCap.Round)
            onDrawBehind {
                val width = strokeWidth.value.toPx()
                if (style.width != width) style = Stroke(width, cap = StrokeCap.Round)
                val shown = shownVolume.value
                drawArc(track, ARC_START, ARC_SWEEP, false, topLeft, arcSize, style = style)
                if (shown > 0.002f) {
                    drawArc(fill, ARC_START, ARC_SWEEP * shown, false, topLeft, arcSize, style = style)
                }
            }
        }
    }
    Spacer(modifier.then(drawing))
}

private val VolumeArcTween = tween<Float>(160, easing = FastOutSlowInEasing)
private val VolumeStrokeTween = tween<Dp>(150)
