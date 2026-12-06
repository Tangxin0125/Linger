package com.linger.wear.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.sqrt

@Composable
internal fun RoundTextBand(
    viewport: () -> LayoutCoordinates?,
    content: @Composable () -> Unit,
) {
    val round = LocalConfiguration.current.isScreenRound
    val density = LocalDensity.current
    var maxWidth by remember(density) { mutableStateOf(0.dp) }
    val position = remember(round, density, viewport) {
        if (round) {
            Modifier.onGloballyPositioned { band ->
                val screen = viewport()?.takeIf { it.isAttached } ?: return@onGloballyPositioned
                val bounds = screen.localBoundingBoxOf(band, clipBounds = false)
                val centerY = screen.size.height / 2f
                val farY = maxOf(abs(bounds.top - centerY), abs(bounds.bottom - centerY))
                with(density) {
                    val radius = (minOf(screen.size.width, screen.size.height) / 2f - 6.dp.toPx())
                        .coerceAtLeast(0f)
                    val halfWidth = sqrt((radius * radius - farY * farY).coerceAtLeast(0f))
                    maxWidth = (2f * halfWidth).toDp()
                }
            }
        } else Modifier
    }
    Box(
        modifier = Modifier.fillMaxWidth().then(position),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .then(if (round && maxWidth > 0.dp) Modifier.widthIn(max = maxWidth) else Modifier)
                .fillMaxWidth(),
        ) {
            content()
        }
    }
}

internal data class BouncingLineMetrics(val heightPx: Int, val baselinePx: Float)

@Composable
internal fun rememberBouncingLineMetrics(style: TextStyle, minHeight: Dp): BouncingLineMetrics {
    val measurer = rememberTextMeasurer()
    val minHeightPx = with(LocalDensity.current) { minHeight.roundToPx() }
    return remember(measurer, style, minHeightPx) {
        val reference = measurer.measure("Hg", style, maxLines = 1, softWrap = false)
        val height = maxOf(minHeightPx, reference.size.height)
        BouncingLineMetrics(height, reference.firstBaseline + (height - reference.size.height) / 2f)
    }
}

@Composable
internal fun BouncingLine(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    restartOnTextChange: Boolean = true,
    metrics: BouncingLineMetrics? = null,
    motionEnabled: Boolean = true,
) {
    val measurer = rememberTextMeasurer()
    val label = remember(text) { AnnotatedString(text.replace('\r', ' ').replace('\n', ' ')) }
    val layout = remember(measurer, label, style) {
        measurer.measure(
            text = label,
            style = style,
            maxLines = 1,
            softWrap = false,
            constraints = Constraints(maxWidth = Constraints.Infinity),
        )
    }
    var boxWidth by remember { mutableIntStateOf(0) }
    val overflowPx = (layout.size.width - boxWidth).coerceAtLeast(0)
    val density = LocalDensity.current
    val edgeFadePx = with(density) { 12.dp.toPx() }.coerceAtMost(boxWidth * 0.45f)
    val travel = overflowPx + 2f * edgeFadePx
    val speedPxPerSecond = with(density) { 24.dp.toPx() }
    val phase = remember(if (restartOnTextChange) label else null) { Animatable(0f) }
    val travelNow = rememberUpdatedState(travel)
    val hasOverflow = boxWidth > 0 && overflowPx > 0
    LaunchedEffect(phase, hasOverflow, speedPxPerSecond, motionEnabled) {
        if (!hasOverflow || !motionEnabled) return@LaunchedEffect
        phase.snapTo(0f)
        delay(1_200)
        while (true) {
            val duration = (travelNow.value * 1_000f / speedPxPerSecond).toInt().coerceAtLeast(1)
            phase.animateTo(1f, tween(duration, easing = LinearEasing))
            delay(1_200)
            phase.animateTo(0f, tween(duration, easing = LinearEasing))
            delay(1_200)
        }
    }
    Canvas(
        modifier
            .fillMaxWidth()
            .height(with(density) { (metrics?.heightPx ?: layout.size.height).toDp() })
            .onSizeChanged { boxWidth = it.width }
            .semantics { this.text = label }
            .clipToBounds()
            .then(
                if (hasOverflow) {
                    Modifier
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithCache {
                            val fade = (edgeFadePx / size.width.coerceAtLeast(1f)).coerceIn(0f, 0.45f)
                            val mask = Brush.horizontalGradient(
                                0f to Color.Transparent,
                                fade to Color.Black,
                                1f - fade to Color.Black,
                                1f to Color.Transparent,
                            )
                            onDrawWithContent {
                                drawContent()
                                drawRect(brush = mask, blendMode = BlendMode.DstIn)
                            }
                        }
                } else Modifier,
            ),
    ) {
        if (size.width <= 0f) return@Canvas
        val over = layout.size.width - size.width
        val x = if (over <= 0f) -over / 2f else edgeFadePx - phase.value * (over + 2f * edgeFadePx)
        val y = metrics?.let { it.baselinePx - layout.firstBaseline } ?: 0f
        drawText(layout, color = color, topLeft = Offset(x, y))
    }
}
