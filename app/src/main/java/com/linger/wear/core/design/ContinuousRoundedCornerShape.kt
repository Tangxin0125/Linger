package com.linger.wear.core.design

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.min

@Immutable
class ContinuousRoundedCornerShape(
    private val cornerRadius: Dp,
    private val smoothing: Float = 0.6f,
) : Shape {

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        if (size.width <= 0f || size.height <= 0f) return Outline.Generic(Path())
        val radiusPx = with(density) { cornerRadius.toPx() }
            .coerceIn(0f, min(size.width, size.height) / 2f)
        return continuousOutline(size, radiusPx, smoothing)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ContinuousRoundedCornerShape) return false
        return cornerRadius == other.cornerRadius && smoothing == other.smoothing
    }

    override fun hashCode(): Int = 31 * cornerRadius.hashCode() + smoothing.hashCode()

}

@Immutable
class ContinuousPillShape(private val smoothing: Float = 0.6f) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        continuousOutline(size, min(size.width, size.height) / 2f, smoothing)

    override fun equals(other: Any?): Boolean =
        other is ContinuousPillShape && smoothing == other.smoothing

    override fun hashCode(): Int = smoothing.hashCode()
}

private data class OutlineKey(val size: Size, val radius: Float, val smoothing: Float)

private const val MAX_OUTLINES = 96
private val outlines = object : LinkedHashMap<OutlineKey, Outline>(MAX_OUTLINES, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<OutlineKey, Outline>?): Boolean =
        size > MAX_OUTLINES
}

private fun continuousOutline(size: Size, radius: Float, smoothing: Float): Outline {
    val key = OutlineKey(size, radius, smoothing)
    return synchronized(outlines) {
        outlines.getOrPut(key) { Outline.Generic(continuousPath(size, radius, smoothing)) }
    }
}

private fun continuousPath(size: Size, radius: Float, smoothing: Float): Path {
    val path = Path()
    if (radius <= 0.01f) {
        path.addRect(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
        return path
    }

    val handle = radius * (0.5522848f + 0.13f * smoothing.coerceIn(0f, 1f))
    val right = size.width
    val bottom = size.height
    path.moveTo(radius, 0f)
    path.lineTo(right - radius, 0f)
    path.cubicTo(right - radius + handle, 0f, right, radius - handle, right, radius)
    path.lineTo(right, bottom - radius)
    path.cubicTo(right, bottom - radius + handle, right - radius + handle, bottom, right - radius, bottom)
    path.lineTo(radius, bottom)
    path.cubicTo(radius - handle, bottom, 0f, bottom - radius + handle, 0f, bottom - radius)
    path.lineTo(0f, radius)
    path.cubicTo(0f, radius - handle, radius - handle, 0f, radius, 0f)
    path.close()
    return path
}

object LingerShapes {
    const val Smoothing = 0.6f

    fun rounded(radius: Dp): ContinuousRoundedCornerShape =
        ContinuousRoundedCornerShape(radius, Smoothing)

    private val pillShape = ContinuousPillShape(Smoothing)

    fun pill(): ContinuousPillShape = pillShape
}
