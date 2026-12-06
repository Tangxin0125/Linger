package com.linger.wear.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.LocalScreenIsActive
import androidx.wear.compose.foundation.ScrollInfoProvider
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.ScrollIndicator
import androidx.wear.compose.material3.TimeText
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

internal class ClockScrolls {
    internal val active = mutableStateListOf<ClockScroll>()

    fun returnClockFromPlayer() {
        active.lastOrNull()?.returnFromPlayer()
    }
}

private val ClockTravel = 40.dp

internal class ClockScroll(
    private val state: ScrollableState,
    val info: ScrollInfoProvider,
    val travelPx: Float,
) : NestedScrollConnection {
    val atTop: Boolean get() = !state.canScrollBackward
    var distancePx by mutableFloatStateOf(0f)
    var sliding by mutableStateOf(false)
        private set
    private var dragging = false
    private var scrolledPx = 0f
    var returnedFromPlayer by mutableStateOf(false)
        private set

    fun returnFromPlayer() {
        returnedFromPlayer = true
        sliding = false
        distancePx = 0f
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && available.y != 0f) {
            val freshGesture = !dragging || returnedFromPlayer
            if (freshGesture && returnedFromPlayer) returnedFromPlayer = false
            if (atTop && available.y < 0f && state.canScrollForward) {
                scrolledPx = 0f
                distancePx = 0f
                sliding = true
            } else if (freshGesture) {
                sliding = false
            }
            dragging = true
        }
        return Offset.Zero
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (sliding) {
            scrolledPx = if (atTop) 0f else (scrolledPx - consumed.y).coerceAtLeast(0f)
            distancePx = scrolledPx.coerceAtMost(travelPx)
        }
        return Offset.Zero
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        dragging = false
        return Velocity.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        if (!dragging) sliding = false
        return Velocity.Zero
    }

    fun reset() {
        dragging = false
        sliding = false
        distancePx = 0f
        returnedFromPlayer = false
    }
}

private val LocalClockScrolls = staticCompositionLocalOf<ClockScrolls?> { null }

@Composable
internal fun ClockAppScaffold(
    modifier: Modifier = Modifier,
    containerColor: Color = androidx.wear.compose.material3.MaterialTheme.colorScheme.background,
    scrolls: ClockScrolls = remember { ClockScrolls() },
    listClockFraction: () -> Float = { 1f },
    timeText: @Composable (Modifier) -> Unit = { TimeText(it) },
    content: @Composable BoxScope.() -> Unit,
) {
    AppScaffold(modifier = modifier, containerColor = containerColor, timeText = {
        val clockScroll = scrolls.active.lastOrNull()
        val threshold = with(LocalDensity.current) { 2.dp.toPx() }
        val alpha = remember { Animatable(1f) }
        LaunchedEffect(clockScroll, threshold) {
            if (clockScroll == null) {
                alpha.animateTo(1f, tween(180))
                return@LaunchedEffect
            }
            val scroll = clockScroll.info
            snapshotFlow {
                when {
                    clockScroll.returnedFromPlayer -> ClockStage.RETURNED
                    clockScroll.sliding -> ClockStage.SLIDING
                    clockScroll.atTop || !scroll.isScrollAwayValid || scroll.anchorItemOffset <= threshold -> ClockStage.TOP
                    scroll.isScrollInProgress -> ClockStage.SCROLLING
                    else -> ClockStage.IDLE_AWAY
                }
            }.collectLatest { stage ->
                if (stage == ClockStage.SLIDING || stage == ClockStage.RETURNED) {
                    if (alpha.value != 1f) alpha.snapTo(1f)
                    return@collectLatest
                }

                val distance = clockScroll.distancePx
                if (distance > 0f) {
                    if (distance >= clockScroll.travelPx || stage == ClockStage.SCROLLING) {
                        if (distance >= clockScroll.travelPx) alpha.snapTo(0f)
                        else alpha.animateTo(0f, tween(220))
                        clockScroll.distancePx = 0f
                    } else {
                        animate(distance, 0f, animationSpec = tween(180)) { value, _ ->
                            clockScroll.distancePx = value
                        }
                    }
                }

                if (stage == ClockStage.IDLE_AWAY) delay(2_000)
                val target = if (stage == ClockStage.SCROLLING) 0f else 1f
                if (alpha.value != target) alpha.animateTo(target, tween(if (target == 0f) 220 else 180))
            }
        }
        val fraction = rememberUpdatedState(listClockFraction)
        val clockMotion = remember(clockScroll, alpha) {
            Modifier.graphicsLayer {
                val fromList = fraction.value().coerceIn(0f, 1f)
                val listAlpha = if (clockScroll?.let { it.sliding || it.returnedFromPlayer } == true) 1f else alpha.value
                val listContribution = listAlpha * fromList
                val visible = listContribution + (1f - fromList)
                translationY = if (visible > 0f) {
                    -(clockScroll?.distancePx ?: 0f) * (listContribution / visible)
                } else 0f
                this.alpha = visible
            }
        }
        timeText(clockMotion)
    }) {
        CompositionLocalProvider(LocalClockScrolls provides scrolls) { content() }
    }
}

private enum class ClockStage { TOP, SLIDING, SCROLLING, IDLE_AWAY, RETURNED }

@Composable
internal fun ClockScreenScaffold(
    scrollState: TransformingLazyColumnState,
    content: @Composable BoxScope.(PaddingValues) -> Unit,
) {
    ClockScreenScaffold(
        scrollState = scrollState,
        scrollInfo = remember(scrollState) { ScrollInfoProvider(scrollState) },
        scrollIndicator = { ScrollIndicator(scrollState) },
        content = content,
    )
}

@Composable
internal fun ClockScreenScaffold(
    scrollState: LazyListState,
    content: @Composable BoxScope.(PaddingValues) -> Unit,
) {
    ClockScreenScaffold(
        scrollState = scrollState,
        scrollInfo = remember(scrollState) { ScrollInfoProvider(scrollState) },
        scrollIndicator = { ScrollIndicator(scrollState) },
        content = content,
    )
}

@Composable
private fun ClockScreenScaffold(
    scrollState: ScrollableState,
    scrollInfo: ScrollInfoProvider,
    scrollIndicator: @Composable BoxScope.() -> Unit,
    content: @Composable BoxScope.(PaddingValues) -> Unit,
) {
    val scrolls = LocalClockScrolls.current
    if (scrolls == null) {
        ScreenScaffold(
            scrollInfoProvider = scrollInfo,
            overscrollEffect = null,
            scrollIndicator = scrollIndicator,
            content = content,
        )
        return
    }
    val travelPx = with(LocalDensity.current) { ClockTravel.toPx() }
    val clockScroll = remember(scrollState, scrollInfo, travelPx) {
        ClockScroll(scrollState, scrollInfo, travelPx)
    }
    val active = LocalScreenIsActive.current
    if (active) {
        DisposableEffect(scrolls, clockScroll) {
            scrolls.active.add(clockScroll)
            onDispose {
                scrolls.active.remove(clockScroll)
                clockScroll.reset()
            }
        }
    }
    val indicatorOnly = remember(clockScroll) {
        object : ScrollInfoProvider by clockScroll.info {
            override val isScrollAwayValid: Boolean get() = false
            override val anchorItemOffset: Float get() = 0f
            override val isScrollable: Boolean
                get() = if (scrollState is TransformingLazyColumnState) {
                    scrollState.canScrollBackward || scrollState.canScrollForward
                } else clockScroll.info.isScrollable
        }
    }
    ScreenScaffold(
        modifier = if (active) Modifier.nestedScroll(clockScroll) else Modifier,
        scrollInfoProvider = indicatorOnly,
        overscrollEffect = null,
        scrollIndicator = scrollIndicator,
        content = content,
    )
}
