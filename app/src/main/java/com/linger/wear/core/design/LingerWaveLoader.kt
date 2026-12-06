package com.linger.wear.core.design

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

object LogoSpec {
    const val START_X = 0.06f
    const val END_X = 0.94f
    const val FREQUENCY = 2.0f
    const val AMPLITUDE = 0.16f
    const val MIN_ENVELOPE = 0.35f
    const val STROKE_WIDTH_DP = 4.4f
    const val START_COLOR = 0xFF2B3A67

    const val FADE_MS = 2_400L
    const val DISSOLVE_TAIL = 1.2f
    const val SWEEP_REACH = 1f + DISSOLVE_TAIL
}

sealed interface LingerWaveState {
    data object Loading : LingerWaveState
    data object Finishing : LingerWaveState
}

@Composable
fun LingerWaveLoader(
    modifier: Modifier = Modifier,
    state: LingerWaveState = LingerWaveState.Loading,
    color: Color = MaterialTheme.colorScheme.primary,
    onFinished: (() -> Unit)? = null,
) {
    val infinite = rememberInfiniteTransition(label = "linger-wave")
    val phase = infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )
    var dissolve by remember { mutableFloatStateOf(0f) }
    var frozenPhase by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(state) {
        if (state is LingerWaveState.Finishing) {
            frozenPhase = phase.value
            var startNs = 0L
            val fadeNs = LogoSpec.FADE_MS * 1_000_000f
            while (true) {
                val frameNs = withFrameNanos { it }
                if (startNs == 0L) startNs = frameNs
                val progress = ((frameNs - startNs) / fadeNs).coerceIn(0f, 1f)
                dissolve = progress
                if (progress >= 1f) break
            }
            onFinished?.invoke()
        } else {
            dissolve = 0f
        }
    }

    Box(modifier.drawWithCache {
        val startX = size.width * LogoSpec.START_X
        val endX = size.width * LogoSpec.END_X
        val centerY = size.height / 2f
        val amplitude = size.height * LogoSpec.AMPLITUDE
        val stroke = LogoSpec.STROKE_WIDTH_DP.dp.toPx()
        val segments = 72
        val samples = FloatArray(segments + 1) { it / segments.toFloat() }
        val xs = FloatArray(segments + 1) { startX + (endX - startX) * samples[it] }
        val amplitudes = FloatArray(segments + 1) {
            amplitude * (LogoSpec.MIN_ENVELOPE + (1f - LogoSpec.MIN_ENVELOPE) * sin(PI.toFloat() * samples[it]))
        }
        val angles = FloatArray(segments + 1) { 2f * PI.toFloat() * LogoSpec.FREQUENCY * samples[it] }
        val clarityBySegment = FloatArray(segments + 1) { 0.06f + 0.9f * samples[it] }
        onDrawBehind {
            val p = if (state is LingerWaveState.Loading) phase.value else frozenPhase
            val finish = dissolve
            fun pointAt(index: Int): Offset =
                Offset(xs[index], centerY + amplitudes[index] * sin(angles[index] + p))

            var previous = pointAt(0)
            for (i in 1..segments) {
                val next = pointAt(i)
                val t = samples[i]
                val clarity = clarityBySegment[i]
                val dissolveAt = ((finish * LogoSpec.SWEEP_REACH - t) / LogoSpec.DISSOLVE_TAIL)
                    .coerceIn(0f, 1f)
                val visible = 1f - dissolveAt
                val haze = dissolveAt * visible * 4f
                if (clarity * visible > 0.002f) {
                    drawLine(
                        color = color.copy(
                            alpha = (clarity * (0.06f * visible + 0.50f * haze)).coerceIn(0f, 1f)
                        ),
                        start = previous,
                        end = next,
                        strokeWidth = stroke * 4.5f,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = color.copy(
                            alpha = (clarity * (0.12f * visible + 0.62f * haze)).coerceIn(0f, 1f)
                        ),
                        start = previous,
                        end = next,
                        strokeWidth = stroke * 2.2f,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = color.copy(
                            alpha = (clarity * visible * (1f - 0.55f * haze)).coerceIn(0f, 1f)
                        ),
                        start = previous,
                        end = next,
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                }
                previous = next
            }
        }
    })
}

@Composable
fun LingerLoadingSwap(
    loading: Boolean,
    modifier: Modifier = Modifier,
    label: String? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    var showContent by remember { mutableStateOf(false) }
    var contentTarget by remember { mutableFloatStateOf(0f) }
    val loaderAlpha = animateFloatAsState(
        targetValue = if (loading) 1f else 0f,
        animationSpec = tween(130, easing = LinearEasing),
        label = "loader-alpha",
    )
    LaunchedEffect(loading) {
        if (loading) {
            showContent = false
            contentTarget = 0f
            return@LaunchedEffect
        }
        delay(120)
        showContent = true
        contentTarget = 1f
    }
    val contentAlpha = animateFloatAsState(
        targetValue = contentTarget,
        animationSpec = tween(150, easing = FastOutSlowInEasing),
        label = "content-alpha",
    )
    val loaderVisible by remember(loaderAlpha) {
        derivedStateOf(structuralEqualityPolicy()) { loaderAlpha.value > 0.01f }
    }
    val loaderFading by remember(loaderAlpha) {
        derivedStateOf(structuralEqualityPolicy()) { loaderAlpha.value < 1f }
    }
    val contentFading by remember(contentAlpha) {
        derivedStateOf(structuralEqualityPolicy()) { contentAlpha.value < 1f }
    }
    Box(modifier.fillMaxSize()) {
        if (loading || loaderVisible) {
            val fade = if (loaderFading) Modifier.graphicsLayer { alpha = loaderAlpha.value } else Modifier
            LingerLoadingScreen(modifier = Modifier.fillMaxSize().then(fade), label = label)
        }
        if (showContent) {
            val fade = if (contentFading) Modifier.graphicsLayer { alpha = contentAlpha.value } else Modifier
            Box(Modifier.fillMaxSize().then(fade), content = content)
        }
    }
}

@Composable
fun LingerLoadingScreen(modifier: Modifier = Modifier, label: String? = null) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            LingerWaveLoader(Modifier.fillMaxWidth(0.86f).height(72.dp))
            if (label != null) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = label,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
