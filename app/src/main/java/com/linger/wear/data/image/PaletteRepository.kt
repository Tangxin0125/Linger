package com.linger.wear.data.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import android.util.LruCache
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.Random
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

class PaletteRepository {
    private data class CachedPalette(val source: java.lang.ref.WeakReference<Bitmap>, val result: ImageBitmap)
    private val bitmapCache = ArrayDeque<CachedPalette>(6)
    private var generation = 0L

    private val work = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "linger-palette").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }.asCoroutineDispatcher()

    suspend fun backgroundBitmap(artwork: ImageBitmap): ImageBitmap? = withContext(work) {
        val source = artwork.asAndroidBitmap()
        val epoch = synchronized(this@PaletteRepository) {
            val cached = bitmapCache.firstOrNull { it.source.get() === source }
            if (cached != null) {
                bitmapCache.remove(cached)
                bitmapCache.addLast(cached)
                return@withContext cached.result
            }
            generation
        }
        val readable = if (source.config == Bitmap.Config.HARDWARE) {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: return@withContext null
        } else source
        val colors = try {
            extractKMeans(readable)
        } finally {
            if (readable !== source) readable.recycle()
        }
        if (colors.size < 2) return@withContext null
        val result = buildBlobBitmap(colors.joinToString(","), colors)
        synchronized(this@PaletteRepository) {
            if (epoch != generation) return@withContext null
            bitmapCache.removeAll { it.source.get() == null || it.source.get() === source }
            if (bitmapCache.size >= 6) bitmapCache.removeFirst()
            bitmapCache.addLast(CachedPalette(java.lang.ref.WeakReference(source), result))
        }
        result
    }

    @Synchronized
    fun clearBackgrounds() {
        generation++
        bitmapCache.clear()
    }

    private fun extractKMeans(bitmap: Bitmap): List<Int> {
        val scale = min(1f, 64f / max(bitmap.width, bitmap.height))
        val small = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                bitmap,
                max(1, (bitmap.width * scale).toInt()),
                max(1, (bitmap.height * scale).toInt()),
                true,
            )
        } else {
            bitmap
        }
        val width = small.width
        val height = small.height
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        if (small !== bitmap) small.recycle()

        val rgb = FloatArray(pixels.size * 3)
        var count = 0
        for (pixel in pixels) {
            if (Color.alpha(pixel) <= 128) continue
            val r = Color.red(pixel).toFloat()
            val g = Color.green(pixel).toFloat()
            val b = Color.blue(pixel).toFloat()
            if (r + g + b <= 24f) continue
            val base = count * 3
            rgb[base] = r
            rgb[base + 1] = g
            rgb[base + 2] = b
            count++
        }
        if (count == 0) return emptyList()

        val k = 4
        val centers = Array(k) { FloatArray(3) }
        var centerCount = 1
        rgb.copyInto(centers[0], 0, 0, 3)
        while (centerCount < k) {
            var best = 0
            var bestDistance = -1f
            for (i in 0 until count) {
                val base = i * 3
                var nearest = Float.MAX_VALUE
                for (c in 0 until centerCount) {
                    val dr = rgb[base] - centers[c][0]
                    val dg = rgb[base + 1] - centers[c][1]
                    val db = rgb[base + 2] - centers[c][2]
                    val d = dr * dr + dg * dg + db * db
                    if (d < nearest) nearest = d
                }
                if (nearest > bestDistance) {
                    bestDistance = nearest
                    best = i
                }
            }
            if (bestDistance <= 0f) break
            val base = best * 3
            centers[centerCount][0] = rgb[base]
            centers[centerCount][1] = rgb[base + 1]
            centers[centerCount][2] = rgb[base + 2]
            centerCount++
        }

        val sums = Array(k) { DoubleArray(3) }
        val counts = IntArray(k)
        repeat(10) {
            for (i in 0 until k) counts[i] = 0
            for (i in 0 until k) java.util.Arrays.fill(sums[i], 0.0)
            for (i in 0 until count) {
                val base = i * 3
                var index = 0
                var best = Float.MAX_VALUE
                for (c in 0 until centerCount) {
                    val dr = rgb[base] - centers[c][0]
                    val dg = rgb[base + 1] - centers[c][1]
                    val db = rgb[base + 2] - centers[c][2]
                    val d = dr * dr + dg * dg + db * db
                    if (d < best) {
                        best = d
                        index = c
                    }
                }
                counts[index]++
                sums[index][0] += rgb[base]
                sums[index][1] += rgb[base + 1]
                sums[index][2] += rgb[base + 2]
            }
            for (c in 0 until centerCount) {
                if (counts[c] > 0) {
                    centers[c][0] = (sums[c][0] / counts[c]).toFloat()
                    centers[c][1] = (sums[c][1] / counts[c]).toFloat()
                    centers[c][2] = (sums[c][2] / counts[c]).toFloat()
                }
            }
        }

        return (0 until centerCount).map { i ->
            val center = centers[i]
            val r = center[0].toInt().coerceIn(0, 255)
            val g = center[1].toInt().coerceIn(0, 255)
            val b = center[2].toInt().coerceIn(0, 255)
            Color.rgb(r, g, b)
        }.distinct()
    }

    private fun buildBlobBitmap(coverArtId: String, colors: List<Int>): ImageBitmap {
        val size = 160
        val random = Random(coverArtId.hashCode().toLong())
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.BLACK)

        val vivid = colors.map { vividColor(it) }
            .distinct()
            .sortedByDescending { luminance(it) }
            .take(4)

        vivid.firstOrNull()?.let { base ->
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = android.graphics.LinearGradient(
                    0f, 0f, 0f, size.toFloat(),
                    intArrayOf(
                        withAlpha(base, 150),
                        withAlpha(base, 60),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    android.graphics.Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
        }

        vivid.forEachIndexed { index, color ->
            val cx = size * (0.16f + random.nextFloat() * 0.68f)
            val cy = size * (0.10f + random.nextFloat() * 0.72f)
            val radius = size * (0.60f + random.nextFloat() * 0.55f)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = android.graphics.RadialGradient(
                    cx, cy, radius,
                    intArrayOf(
                        withAlpha(color, if (index == 0) 230 else 190),
                        withAlpha(color, 90),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.45f, 1f),
                    android.graphics.Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(cx, cy, radius, paint)
        }
        val scrim = Paint().apply {
            shader = android.graphics.LinearGradient(
                0f, 0f, 0f, size.toFloat(),
                intArrayOf(
                    Color.argb(46, 0, 0, 0),
                    Color.argb(140, 0, 0, 0),
                    Color.BLACK,
                ),
                floatArrayOf(0f, 0.5f, 1f),
                android.graphics.Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), scrim)
        return bitmap.asImageBitmap()
    }

    private fun vividColor(color: Int): Int {
        val r = Color.red(color).toFloat()
        val g = Color.green(color).toFloat()
        val b = Color.blue(color).toFloat()
        val l = 0.299f * r + 0.587f * g + 0.114f * b
        val lifted = (l * 0.9f + 26f).coerceIn(0f, 235f)
        fun channel(value: Float): Int =
            (lifted + (value - l) * 1.35f).toInt().coerceIn(0, 255)
        return Color.rgb(channel(r), channel(g), channel(b))
    }

    private fun luminance(color: Int): Float =
        0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color)

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
}
