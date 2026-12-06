package com.linger.wear.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.wear.compose.foundation.LocalScreenIsActive
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs

internal class ListArtworkGate {
    private val admission = MutableStateFlow(false)
    val allowed = admission.asStateFlow()
    var active = false
        set(value) {
            field = value
            updateAdmission()
        }
    var visible = true
        set(value) {
            field = value
            updateAdmission()
        }
    var jumping = false
        set(value) {
            field = value
            updateAdmission()
        }
    var fast = false
        set(value) {
            field = value
            updateAdmission()
        }

    private fun updateAdmission() { admission.value = active && visible && !jumping && !fast }
}

internal val LocalListArtworkGate = staticCompositionLocalOf<ListArtworkGate?> { null }

@Composable
internal fun rememberListArtworkGate(state: TransformingLazyColumnState): ListArtworkGate =
    remember(state) { ListArtworkGate() }

@Composable
internal fun ArtworkLazyColumn(
    state: TransformingLazyColumnState,
    gate: ListArtworkGate,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    content: TransformingLazyColumnScope.() -> Unit,
) {
    val screenActive = LocalScreenIsActive.current
    val catalogueVisible = LocalCatalogueArtworkVisible.current
    DisposableEffect(gate, screenActive, catalogueVisible) {
        gate.visible = catalogueVisible?.value != false
        gate.active = screenActive
        onDispose { gate.active = false }
    }
    LaunchedEffect(gate, screenActive, catalogueVisible) {
        if (screenActive && catalogueVisible != null) {
            snapshotFlow { catalogueVisible.value }.collect { gate.visible = it }
        }
    }
    LaunchedEffect(state, gate, screenActive, catalogueVisible) {
        if (!screenActive) return@LaunchedEffect
        snapshotFlow { catalogueVisible?.value != false && state.isScrollInProgress }.collectLatest { scrolling ->
            if (!scrolling) return@collectLatest
            gate.fast = true
            try {
                var previous = state.layoutInfo.visibleItems.firstOrNull()
                var time = System.nanoTime()
                var quietSamples = 0
                while (true) {
                    delay(32)
                    val layout = state.layoutInfo
                    val next = layout.visibleItems.firstOrNull()
                    val now = System.nanoTime()
                    val viewport = layout.viewportSize.height
                    val elapsed = (now - time).coerceAtLeast(1L) / 1_000_000_000f
                    val speed = if (viewport <= 0 || previous == null || next == null) {
                        0f
                    } else {
                        val delta = if (next.key == previous.key) {
                            next.offset - previous.offset
                        } else {
                            (next.index - previous.index) * previous.measuredHeight +
                                next.offset - previous.offset
                        }
                        abs(delta) / (viewport * elapsed)
                    }
                    if (speed > 1.8f) {
                        gate.fast = true
                        quietSamples = 0
                    } else if (speed < 0.85f && ++quietSamples >= 2) {
                        gate.fast = false
                    } else if (speed >= 0.85f) {
                        quietSamples = 0
                    }
                    previous = next
                    time = now
                }
            } finally {
                gate.fast = false
            }
        }
    }
    CompositionLocalProvider(LocalListArtworkGate provides gate) {
        TransformingLazyColumn(state = state, contentPadding = contentPadding, modifier = modifier, content = content)
    }
}

internal class BackToTopScroll(
    private val state: TransformingLazyColumnState,
    initialDistance: Float = 0f,
) : NestedScrollConnection {
    private var distancePx = initialDistance
    private var revealPx by mutableFloatStateOf(0f)
    private var exitOffset by mutableFloatStateOf(Float.NaN)

    private var viewportHeight = 0
    private var travelPx by mutableFloatStateOf(0f)
    val listModifier: Modifier = Modifier.fillMaxSize().nestedScroll(this)

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (consumed.y != 0f) record(-consumed.y)
        return Offset.Zero
    }

    private fun record(delta: Float) {
        distancePx = if (state.canScrollBackward) (distancePx + delta).coerceAtLeast(0f) else 0f
        updateReveal()
    }

    fun updateViewport(height: Int, travel: Float) {
        viewportHeight = height
        travelPx = travel
        if (height > 0 && !state.canScrollBackward) distancePx = 0f
        updateReveal()
    }

    private fun updateReveal() {
        revealPx = if (viewportHeight > 0) (distancePx - viewportHeight * 1.5f).coerceIn(0f, travelPx) else 0f
    }

    fun offset(): Float = if (exitOffset.isNaN()) {
        if (state.canScrollBackward) travelPx - revealPx else travelPx
    } else exitOffset

    fun isVisible(): Boolean = offset() < travelPx

    fun beginReturn() {
        exitOffset = offset()
    }

    suspend fun animateExit() {
        val start = exitOffset
        val target = travelPx
        if (start >= target) return
        animate(
            initialValue = start,
            targetValue = target,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMedium,
                visibilityThreshold = 0.5f,
            ),
        ) { value, _ -> exitOffset = value }
        exitOffset = travelPx
    }

    fun recordReturnScroll(moved: Float) = record(-moved)

    fun endReturn() {
        if (!state.canScrollBackward) record(0f)
        exitOffset = Float.NaN
    }

    fun rebaseAfterJump() {
        val remaining = state.estimatedDistanceToTop()
        distancePx = if (remaining.isNaN()) 0f else remaining.coerceAtLeast(0f)
        record(0f)
    }

    fun savedDistance(): Float = distancePx
}

@Composable
internal fun BackToTopHost(
    state: TransformingLazyColumnState,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.(BackToTopScroll) -> Unit,
) {
    val saver = remember(state) {
        Saver<BackToTopScroll, Float>(save = { it.savedDistance() }, restore = { BackToTopScroll(state, it) })
    }
    val motion = rememberSaveable(state, saver = saver) { BackToTopScroll(state) }
    val travelPx = with(LocalDensity.current) { (BackToTopHeight.roundToPx() + BackToTopBottomInset.roundToPx()).toFloat() }
    LaunchedEffect(state, motion, travelPx) {
        snapshotFlow {
            val height = state.layoutInfo.viewportSize.height
            if (state.canScrollBackward) height else -height
        }.collect { motion.updateViewport(abs(it), travelPx) }
    }
    Box(modifier.fillMaxSize()) { content(motion) }
}

private const val kToTopDecay = 0.24f

private fun TransformingLazyColumnState.estimatedDistanceToTop(): Float {
    val layout = layoutInfo
    val start = layout.visibleItems.firstOrNull() ?: return Float.NaN
    if (layout.viewportSize.height <= 0) return Float.NaN
    if (start.index == 0) return (layout.beforeContentPadding - start.offset).toFloat()
    val pitch = if (layout.visibleItems.size > 1) {
        val last = layout.visibleItems.last()
        (last.offset - start.offset).toFloat() / (last.index - start.index).coerceAtLeast(1)
    } else {
        start.measuredHeight.toFloat().coerceAtLeast(1f)
    }
    return start.index * pitch + layout.beforeContentPadding - start.offset
}

internal suspend fun TransformingLazyColumnState.returnToTop(motion: BackToTopScroll) {
    if (!canScrollBackward) return
    val initial = layoutInfo
    val height = initial.viewportSize.height
    if (height <= 0) return
    val initialTop = initial.visibleItems.firstOrNull() ?: return

    if (initialTop.index > 5 && initial.totalItemsCount > 8) {
        withFrameNanos { }
        scrollToItem(3)
        motion.rebaseAfterJump()
    }
    withFrameNanos { }

    val maxStepPx = (height * 0.45f).coerceAtLeast(1f)
    scroll {
        var guard = 0
        while (canScrollBackward && guard++ < 200) {
            val remaining = estimatedDistanceToTop()
            if (remaining.isNaN()) break
            val wanted = (remaining * kToTopDecay).coerceIn(1f, maxStepPx)
            val moved = -scrollBy(-wanted)
            motion.recordReturnScroll(moved)
            if (moved <= 0.05f || !canScrollBackward) break
            withFrameNanos { }
        }
    }
    if (canScrollBackward && layoutInfo.totalItemsCount > 0) {
        withFrameNanos { }
        scrollToItem(0, -(height / 2))
    }
}
