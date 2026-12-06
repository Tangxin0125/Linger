package com.linger.wear.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

internal const val CoverBackdropOpaqueAt = 0.97f
internal val PlayerFrostRadius = 7.5.dp
internal val PlayerSubPageChromeBlurRadius = 6.dp
internal val PlayerSubPageCoverBlurRadius = 15.dp
private const val CoverBlurBuckets = 10
private val CoverBlurStep = 0.36.dp

internal fun coverBackdropAlpha(reveal: Float): Float {
    val shown = (reveal / CoverBackdropOpaqueAt).coerceIn(0f, 1f)
    return shown * shown
}

internal fun coverBackdropScale(reveal: Float): Float =
    1f - 0.06f * (reveal / CoverBackdropOpaqueAt).coerceIn(0f, 1f)

internal fun Modifier.coverBackdropBlur(
    enabled: Boolean = true,
    scaleBackdrop: Boolean = false,
    progress: () -> Float,
): Modifier = composed {
    if (!enabled) return@composed Modifier
    val currentProgress = rememberUpdatedState(progress)
    val level = remember {
        derivedStateOf(structuralEqualityPolicy()) {
            val reveal = currentProgress.value()
            if (reveal <= 0f || reveal >= CoverBackdropOpaqueAt) 0 else {
                val phase = reveal / CoverBackdropOpaqueAt
                (phase * (0.6f + 0.4f * phase) * CoverBlurBuckets).roundToInt()
            }
        }
    }
    val blurLevels = remember(LocalDensity.current.density) { arrayOfNulls<BlurEffect>(CoverBlurBuckets + 1) }
    graphicsLayer {
        if (scaleBackdrop) {
            val scale = coverBackdropScale(currentProgress.value())
            scaleX = scale
            scaleY = scale
        }
        val bucket = level.value
        renderEffect = if (bucket == 0) null else blurLevels[bucket] ?: run {
            val radius = (CoverBlurStep * bucket).toPx()
            BlurEffect(radius, radius, TileMode.Clamp).also { blurLevels[bucket] = it }
        }
    }
}

private val CoverSettleSpring = spring<Float>(
    dampingRatio = 1f,
    stiffness = 185f,
    visibilityThreshold = 0.0015f,
)

internal suspend fun animateCoverReveal(
    start: Float,
    target: Float,
    releaseVelocity: Float = 0f,
    onValue: (Float) -> Unit,
) {
    if (start == target) return
    val distance = target - start
    val direction = sign(distance)
    val speed = (direction * releaseVelocity).coerceIn(0f, abs(distance) * 12f)
    animate(start, target, initialVelocity = direction * speed, animationSpec = CoverSettleSpring) { value, _ ->
        onValue(value.coerceIn(0f, 1f))
    }
}

internal class CoverDragVelocity {
    private var lastTime = 0L
    private var lastPosition = 0f
    private var velocity = 0f

    fun reset() {
        lastTime = 0L
        velocity = 0f
    }

    fun add(position: Float) {
        val now = SystemClock.uptimeMillis()
        val elapsed = now - lastTime
        if (lastTime != 0L && elapsed == 0L) return
        velocity = if (elapsed in 1L..80L) {
            val sample = (position - lastPosition) * (1000f / elapsed)
            (velocity + 0.55f * (sample - velocity)).coerceIn(-8f, 8f)
        } else {
            0f
        }
        lastPosition = position
        lastTime = now
    }

    fun release(): Float = if (SystemClock.uptimeMillis() - lastTime <= 64L) velocity else 0f
}
