package com.linger.wear.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

internal enum class PlayerFrost { CONTROLS, SUB_PAGE }

internal class PlayerFrostCache(val radiusPx: Float, val subPageRadiusPx: Float) {
    private class Entry(val source: Bitmap, val size: IntSize, val controls: ImageBitmap?, val subPage: ImageBitmap?)
    private val entry = mutableStateOf<Entry?>(null)

    internal fun get(source: Bitmap, size: IntSize, kind: PlayerFrost = PlayerFrost.CONTROLS): ImageBitmap? {
        val current = entry.value ?: return null
        if (current.source !== source || current.size != size) return null
        return if (kind == PlayerFrost.CONTROLS) current.controls else current.subPage
    }

    internal fun getForDraw(source: Bitmap, drawSize: IntSize, kind: PlayerFrost): ImageBitmap? {
        val current = entry.value ?: return null
        if (current.source !== source) return null
        val image = if (kind == PlayerFrost.CONTROLS) current.controls else current.subPage
        return image?.takeIf { it.width == drawSize.width && it.height == drawSize.height }
    }

    internal fun set(source: Bitmap, size: IntSize, kind: PlayerFrost, image: ImageBitmap) {
        val controls = if (kind == PlayerFrost.CONTROLS) image else get(source, size, PlayerFrost.CONTROLS)
        val subPage = if (kind == PlayerFrost.SUB_PAGE) image else get(source, size, PlayerFrost.SUB_PAGE)
        entry.value = Entry(source, size, controls, subPage)
    }

    internal fun clear() { entry.value = null }
}

private data class FrostRequest(val source: Bitmap, val size: IntSize, val kind: PlayerFrost)
private val FrostWorker = Dispatchers.Default.limitedParallelism(1)

@Composable
internal fun PreparePlayerFrost(
    artwork: NowPlayingArtwork,
    viewport: State<IntSize>,
    cache: PlayerFrostCache,
    demand: () -> PlayerFrost?,
    awaitQuiet: suspend () -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentDemand = rememberUpdatedState(demand)
    val currentQuiet = rememberUpdatedState(awaitQuiet)
    LaunchedEffect(artwork, viewport, cache, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                snapshotFlow {
                    val kind = currentDemand.value() ?: return@snapshotFlow null
                    val size = viewport.value
                    val blend = artwork.blend
                    val source = blend.target?.asAndroidBitmap()
                    if (source != null && blend.layers.isEmpty() && size.width in 1..512 &&
                        size.height in 1..512
                    ) FrostRequest(source, size, kind) else null
                }.collectLatest { request ->
                    if (request == null || cache.get(request.source, request.size, request.kind) != null) {
                        return@collectLatest
                    }
                    delay(700)
                    currentQuiet.value()
                    if (currentDemand.value() != request.kind) return@collectLatest
                    val controls = request.kind == PlayerFrost.CONTROLS
                    val renderSize = if (controls) controlFrostSize(request.size) else request.size
                    val radius = if (controls) cache.radiusPx / 2f else cache.subPageRadiusPx
                    val image = withContext(FrostWorker) {
                        try {
                            renderFrost(request.source, renderSize, radius, request.kind)
                        } catch (_: RuntimeException) {
                            null
                        }
                    }
                    if (image != null) cache.set(request.source, request.size, request.kind, image)
                }
            } finally {
                cache.clear()
            }
        }
    }
}

private fun renderFrost(source: Bitmap, size: IntSize, radius: Float, kind: PlayerFrost): ImageBitmap {
    val width = size.width
    val height = size.height
    val crop = coverCrop(source.width, source.height, Size(width.toFloat(), height.toFloat()))
    val node = RenderNode("Linger player frost")
    node.setPosition(0, 0, width, height)
    node.setClipToBounds(true)
    node.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
    val canvas = node.beginRecording()
    try {
        canvas.drawColor(android.graphics.Color.BLACK)
        val src = Rect(crop.left, crop.top, crop.right, crop.bottom)
        val dst = Rect(0, 0, width, height)
        if (kind == PlayerFrost.CONTROLS) {
            canvas.drawBitmap(source, src, dst, Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr,
                androidx.compose.ui.graphics.Canvas(canvas), Size(width.toFloat(), height.toFloat())) {
                drawImage(source.asImageBitmap(), crop.topLeft, crop.size, dstSize = IntSize(width, height),
                    filterQuality = FilterQuality.High)
            }
        }
    } finally {
        node.endRecording()
    }
    val frame = object : Picture() {
        override fun getWidth(): Int = width
        override fun getHeight(): Int = height
        override fun requiresHardwareAcceleration(): Boolean = true
        override fun draw(canvas: Canvas) { canvas.drawRenderNode(node) }
    }
    return Bitmap.createBitmap(frame).asImageBitmap()
}
