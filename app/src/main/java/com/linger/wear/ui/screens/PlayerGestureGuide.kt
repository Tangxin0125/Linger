package com.linger.wear.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import com.linger.wear.R
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

private enum class GuideStep { SEEK, EXIT }
private val GuideBlue = Color(0xFF76B6FF)
private const val InwardMillis = 820
private const val ClockwiseMillis = 1320
private const val ReverseStartMillis = InwardMillis + ClockwiseMillis + 140
private const val ReverseMillis = 1540
private const val SideMillis = ReverseStartMillis + ReverseMillis + 180
private const val ExitMillis = 1180
private const val SweepDegrees = 220f
private const val TurnDegrees = 9f
private const val SeekRadius = 0.45f

@Composable
internal fun PlayerGestureGuide(onConfirmed: () -> Unit, onDismissed: () -> Unit) {
    var step by remember { mutableStateOf(GuideStep.SEEK) }
    var transitioning by remember { mutableStateOf(true) }
    var holdScrim by remember { mutableStateOf(false) }
    val opacity = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        opacity.animateTo(1f, tween(240))
        holdScrim = true
        transitioning = false
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(Color.Black, alpha = 0.76f * if (holdScrim) 1f else opacity.value) }
            .pointerInput(Unit) {
                awaitPointerEventScope { while (true) awaitPointerEvent() }
            },
        contentAlignment = Alignment.Center,
    ) {
        val diameter = minOf(maxWidth, maxHeight)
        val seeking = step == GuideStep.SEEK
        val textWidth = diameter * if (seeking) 0.64f else 0.72f
        val textHeight = diameter * if (seeking) 0.36f else 0.28f
        val textCenter = diameter * if (seeking) -0.06f else -0.21f
        val buttonCenter = diameter * if (seeking) 0.28f else 0.07f
        val style = MaterialTheme.typography.bodyMedium.copy(
            color = Color.White,
            textAlign = TextAlign.Center,
            lineHeight = 1.22.em,
        )
        val autoSize = remember(style.fontSize) {
            TextAutoSize.StepBased(minFontSize = style.fontSize * 0.70f, maxFontSize = style.fontSize)
        }
        GuideArrow(step, opacity)
        BasicText(
            text = stringResource(if (seeking) R.string.player_guide_seek else R.string.player_guide_exit),
            modifier = Modifier
                .offset(y = textCenter)
                .width(textWidth)
                .heightIn(max = textHeight)
                .graphicsLayer { alpha = opacity.value }
                .semantics { liveRegion = LiveRegionMode.Polite },
            style = style,
            autoSize = autoSize,
        )
        FilledIconButton(
            enabled = !transitioning,
            onClick = {
                if (!transitioning) {
                    transitioning = true
                    scope.launch {
                        if (seeking) {
                            opacity.animateTo(0f, tween(180))
                            step = GuideStep.EXIT
                            opacity.animateTo(1f, tween(220))
                            transitioning = false
                        } else {
                            onConfirmed()
                            holdScrim = false
                            opacity.animateTo(0f, tween(240))
                            onDismissed()
                        }
                    }
                }
            },
            modifier = Modifier.offset(y = buttonCenter).size(48.dp)
                .graphicsLayer { alpha = opacity.value },
        ) {
            Icon(
                painter = painterResource(R.drawable.sym_check),
                contentDescription = stringResource(R.string.action_confirm),
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun GuideArrow(step: GuideStep, opacity: Animatable<Float, AnimationVector1D>) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val elapsed = remember(step) { Animatable(0f) }
    LaunchedEffect(step, lifecycle) {
        val motionScale = currentCoroutineContext()[MotionDurationScale]
        val duration = if (step == GuideStep.SEEK) 2 * SideMillis else ExitMillis
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow { motionScale?.scaleFactor == 0f }.collectLatest { reducedMotion ->
                if (reducedMotion) {
                    elapsed.snapTo(if (step == GuideStep.SEEK) 260f else 300f)
                } else {
                    while (true) {
                        elapsed.snapTo(0f)
                        elapsed.animateTo(duration.toFloat(), tween(duration, easing = LinearEasing))
                        delay(240)
                    }
                }
            }
        }
    }
    Spacer(Modifier.fillMaxSize().drawWithCache {
        val diameter = size.minDimension
        val center = Offset(size.width / 2f, size.height / 2f)
        val headLength = minOf(9.dp.toPx(), diameter * 0.046f)
        val arrow = Path()
        val stroke = Stroke(width = 3.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        if (step == GuideStep.SEEK) {
            val geometry = SeekArrowPaths(center, diameter)
            onDrawBehind {
                val time = elapsed.value
                val mirror = time >= SideMillis
                val localTime = if (mirror) time - SideMillis else time
                val alpha = opacity.value
                if (alpha > 0f && localTime < ReverseStartMillis + ReverseMillis) {
                    scale(scaleX = if (mirror) -1f else 1f, scaleY = 1f, pivot = center) {
                        drawSeekArrow(localTime, alpha, geometry, arrow, stroke, headLength)
                    }
                }
            }
        } else {
            onDrawBehind {
                val time = elapsed.value
                val alpha = opacity.value * fadeIn(time, 250f) * (1f - fadeIn(time - 700f, 390f))
                if (alpha > 0f) {
                    val travel = smooth((time - 140f) / 950f)
                    val tip = Offset(center.x, size.height - diameter * (0.082f + 0.145f * travel))
                    arrow.rewind()
                    arrow.moveTo(tip.x, tip.y + diameter * 0.076f)
                    arrow.lineTo(tip.x, tip.y)
                    arrow.addArrowHead(tip, Offset(0f, -1f), headLength)
                    drawPath(arrow, GuideBlue, alpha = alpha, style = stroke)
                }
            }
        }
    })
}

private class SeekArrowPaths(center: Offset, val diameter: Float) {
    val clockwise = PathMeasure()
    val inwardEnd: Float
    val counterclockwise = PathMeasure()
    val reverseStart: Float

    init {
        val radius = diameter * SeekRadius
        val oval = Rect(center = center, radius = radius)
        val radians = TurnDegrees * (Math.PI / 180.0)
        val join = center + Offset(radius * cos(radians).toFloat(), radius * sin(radians).toFloat())
        val lead = Path().apply {
            moveTo(center.x + diameter * 0.489f, center.y)
            lineTo(center.x + diameter * 0.463f, center.y)
            cubicTo(
                center.x + diameter * 0.447f, center.y,
                join.x + diameter * 0.004f, join.y - diameter * 0.025f,
                join.x, join.y,
            )
        }
        clockwise.setPath(lead, forceClosed = false)
        inwardEnd = clockwise.length
        lead.arcTo(oval, TurnDegrees, SweepDegrees, forceMoveTo = false)
        clockwise.setPath(lead, forceClosed = false)

        val reverseTailDegrees = 27f
        val returnAngle = TurnDegrees + SweepDegrees
        val reverse = Path().apply { addArc(oval, returnAngle + reverseTailDegrees, -reverseTailDegrees) }
        counterclockwise.setPath(reverse, forceClosed = false)
        reverseStart = counterclockwise.length
        reverse.arcTo(oval, returnAngle, -SweepDegrees, forceMoveTo = false)
        counterclockwise.setPath(reverse, forceClosed = false)
    }
}

private fun DrawScope.drawSeekArrow(
    time: Float,
    opacity: Float,
    paths: SeekArrowPaths,
    arrow: Path,
    stroke: Stroke,
    headLength: Float,
) {
    val path: PathMeasure
    val distance: Float
    val length: Float
    val alpha: Float
    when {
        time < InwardMillis -> {
            val travel = smooth((time - 200f) / (InwardMillis - 200f))
            val start = paths.diameter * 0.025f
            path = paths.clockwise
            distance = start + (paths.inwardEnd - start) * travel
            length = paths.diameter * (0.059f + 0.071f * travel)
            alpha = fadeIn(time, 220f)
        }
        time < InwardMillis + ClockwiseMillis -> {
            val turning = time - InwardMillis
            path = paths.clockwise
            distance = paths.inwardEnd + (path.length - paths.inwardEnd) * smooth(turning / ClockwiseMillis)
            length = paths.diameter * 0.13f
            alpha = 1f - fadeIn(turning - 820f, 500f)
        }
        time >= ReverseStartMillis -> {
            val turning = time - ReverseStartMillis
            path = paths.counterclockwise
            distance = paths.reverseStart + (path.length - paths.reverseStart) * smooth((turning - 180f) / (ReverseMillis - 180f))
            length = paths.diameter * 0.13f
            alpha = fadeIn(turning, 240f) * (1f - fadeIn(turning - 1040f, 500f))
        }
        else -> return
    }
    if (alpha <= 0f) return
    arrow.rewind()
    path.getSegment((distance - length).coerceAtLeast(0f), distance, arrow, startWithMoveTo = true)
    arrow.addArrowHead(path.getPosition(distance), path.getTangent(distance), headLength)
    drawPath(arrow, GuideBlue, alpha = opacity * alpha, style = stroke)
}

private fun Path.addArrowHead(tip: Offset, direction: Offset, length: Float) {
    val base = tip - direction * length
    val side = Offset(-direction.y, direction.x) * (length * 0.60f)
    moveTo(base.x + side.x, base.y + side.y)
    lineTo(tip.x, tip.y)
    lineTo(base.x - side.x, base.y - side.y)
}

private fun fadeIn(time: Float, duration: Float): Float = smooth(time / duration)

private fun smooth(fraction: Float): Float {
    val t = fraction.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
