package com.linger.wear.ui.components

internal object PlayerDismissMotion {
    private const val TakeoverKnee = 0.14f
    private const val InitialGainReduction = 0.55f
    private const val MaxReleaseSpeed = 2.4f

    fun revealAt(start: Float, dismissed: Float, interrupted: Boolean): Float {
        val distance = dismissed.coerceIn(0f, 1f)
        val travel = if (interrupted) {
            distance * (1f - InitialGainReduction * TakeoverKnee / (distance + TakeoverKnee))
        } else {
            distance
        }
        return start * (1f - travel)
    }

    fun closeVelocity(velocity: Float, interrupted: Boolean): Float =
        if (interrupted) velocity.coerceIn(-MaxReleaseSpeed, 0f) else velocity
}
