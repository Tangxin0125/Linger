package com.linger.wear.ui.components

import android.graphics.Paint
import android.graphics.RectF
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.linger.wear.R
import com.linger.wear.core.design.LingerShapes
import com.linger.wear.core.design.LingerToastBus
import com.linger.wear.core.i18n.lingerString
import com.linger.wear.data.image.ArtworkRepository
import com.linger.wear.data.image.ArtworkSource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import com.linger.wear.data.image.PaletteRepository
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonDefaults
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal data class DisplayedArtwork(
    val source: ArtworkSource,
    val bitmap: ImageBitmap,
    val warm: Boolean = false,
)

internal val LocalArtworkSession = androidx.compose.runtime.compositionLocalOf<com.linger.wear.data.network.ActiveSession?> { null }
internal val LocalCatalogueArtworkVisible = androidx.compose.runtime.staticCompositionLocalOf<State<Boolean>?> { null }

private const val COVER_MISS_GRACE_MS = 180L
private const val COVER_TRANSITION_MS = 280

@Stable
internal class NowPlayingArtwork(initial: ImageBitmap?) {
    internal data class Layer(val bitmap: ImageBitmap?, val weight: Float)
    internal class Blend(val layers: List<Layer>, val target: ImageBitmap?) {
        val fade = Animatable(if (layers.isEmpty()) 1f else 0f)
        private var cropSize = Size.Unspecified
        private var crop: CoverDrawBlend? = null

        internal fun crops(size: Size): CoverDrawBlend {
            val cached = crop
            if (cached != null && cropSize == size) return cached
            return CoverDrawBlend(this, size).also {
                cropSize = size
                crop = it
            }
        }
    }

    internal var blend by mutableStateOf(Blend(emptyList(), initial))
        private set
    val bitmap: ImageBitmap? get() = blend.target
    val hasCover: Boolean get() = bitmap != null || blend.layers.any { it.bitmap != null }

    suspend fun transitionTo(next: ImageBitmap?) {
        val current = blend
        val wanted = next?.asAndroidBitmap()
        val spec = tween<Float>(COVER_TRANSITION_MS, easing = FastOutSlowInEasing)
        if (current.target?.asAndroidBitmap() === wanted) {
            if (current.layers.isNotEmpty()) {
                current.fade.animateTo(1f, spec)
                blend = Blend(emptyList(), next)
            }
            return
        }
        val progress = current.fade.value
        val targetBitmap = current.target?.asAndroidBitmap()
        val visible = current.layers.map {
            val isTarget = it.bitmap?.asAndroidBitmap() === targetBitmap
            Layer(it.bitmap, it.weight * (1f - progress) + if (isTarget) progress else 0f)
        }.let { layers ->
            if (layers.any { it.bitmap?.asAndroidBitmap() === targetBitmap }) layers
            else layers + Layer(current.target, progress)
        }
        val others = visible.filter { it.weight > 0f && it.bitmap?.asAndroidBitmap() !== wanted }
            .sortedByDescending { it.weight }.take(2)
        val targetWeight = visible.firstOrNull { it.bitmap?.asAndroidBitmap() === wanted }?.weight ?: 0f
        val weights = if (targetWeight > 0f) others + Layer(next, targetWeight) else others
        val total = weights.sumOf { it.weight.toDouble() }.toFloat()
        val transition = Blend(weights.map { it.copy(weight = it.weight / total) }, next)
        blend = transition
        transition.fade.animateTo(1f, spec)
        blend = Blend(emptyList(), next)
    }
}

@Composable
internal fun UpdateNowPlayingArtwork(
    artwork: NowPlayingArtwork,
    sourceState: State<ArtworkSource?>,
    repository: ArtworkRepository,
) {
    val source = sourceState.value
    val bitmap = rememberArtwork(source, repository, large = true, nowPlaying = true)?.bitmap
    LaunchedEffect(artwork, source, bitmap) {
        if (source != null && bitmap == null && artwork.hasCover) delay(COVER_MISS_GRACE_MS)
        artwork.transitionTo(bitmap)
    }
}

@Composable
internal fun NowPlayingCoverImage(
    artwork: NowPlayingArtwork,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    blur: Dp = 0.dp,
    drawArtwork: () -> Boolean = { true },
    frostCache: PlayerFrostCache? = null,
    frostKind: PlayerFrost = PlayerFrost.CONTROLS,
    useCachedFrost: () -> Boolean = { true },
    liveBlur: (() -> BlurEffect?)? = null,
) {
    val frosted = blur > 0.dp
    val cachedFrostAllowed = rememberUpdatedState(useCachedFrost)
    val currentDrawArtwork = rememberUpdatedState(drawArtwork)
    val currentBlur = rememberUpdatedState(liveBlur)
    val density = LocalDensity.current
    val frost = remember(blur, frostCache, artwork, density, liveBlur != null, frostKind) {
        if (!frosted && liveBlur == null) Modifier
        else {
            val effect = if (frosted) with(density) {
                val radius = blur.toPx() / 2f
                BlurEffect(radius, radius, TileMode.Clamp)
            } else null
            val resolution = if (frosted) HalfResolutionFrost else Modifier
            resolution.graphicsLayer {
                clip = true
                val destination = IntSize(size.width.roundToInt(), size.height.roundToInt())
                val drawing = currentDrawArtwork.value()
                val blend = if (drawing) artwork.blend else null
                val cached = if (blend != null && cachedFrostAllowed.value()) {
                    frostCache?.let { blend.cachedFrost(it, destination, frostKind) }
                } else null
                renderEffect = if (blend != null && cached == null && (blend.target != null || blend.layers.isNotEmpty())) {
                    currentBlur.value?.invoke() ?: effect
                } else null
            }
        }
    }
    val quality = if (frosted) FilterQuality.Low else FilterQuality.High
    val description = if (contentDescription != null) {
        Modifier.semantics { this.contentDescription = contentDescription }
    } else Modifier
    val drawing = remember(artwork, frosted, quality, frostCache, frostKind) {
        Modifier.drawWithCache {
            if (size.isEmpty()) return@drawWithCache onDrawBehind {}
            val destination = IntSize(size.width.roundToInt(), size.height.roundToInt())
            if (!currentDrawArtwork.value()) return@drawWithCache onDrawBehind {}
            val blend = artwork.blend
            val crops = blend.crops(size)
            onDrawBehind {
                val cached = if (cachedFrostAllowed.value()) frostCache?.let { blend.cachedFrost(it, destination, frostKind) } else null
                if (cached != null) {
                    drawImage(cached, filterQuality = FilterQuality.Low)
                } else {
                    val progress = blend.fade.value
                    if (frosted || crops.missingWeight(progress) > 0f) drawRect(Color.Black)
                    crops.draw(this, destination, quality, progress)
                }
            }
        }
    }
    Spacer(modifier.then(description).then(frost).then(drawing))
}

internal fun controlFrostSize(size: IntSize): IntSize =
    IntSize((size.width + 1) / 2, (size.height + 1) / 2)

private val HalfResolutionFrost = Modifier.layout { measurable, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val reduced = controlFrostSize(IntSize(width, height))
    val child = measurable.measure(Constraints.fixed(reduced.width, reduced.height))
    layout(width, height) {
        child.placeWithLayer(0, 0) {
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = if (child.width == 0) 1f else width.toFloat() / child.width
            scaleY = if (child.height == 0) 1f else height.toFloat() / child.height
        }
    }
}

internal fun coverCrop(width: Int, height: Int, size: Size): IntRect {
    val scale = maxOf(size.width / width, size.height / height)
    val cropWidth = (size.width / scale).roundToInt().coerceIn(1, width)
    val cropHeight = (size.height / scale).roundToInt().coerceIn(1, height)
    return IntRect(IntOffset((width - cropWidth) / 2, (height - cropHeight) / 2), IntSize(cropWidth, cropHeight))
}

private fun NowPlayingArtwork.Blend.cachedFrost(cache: PlayerFrostCache, size: IntSize, kind: PlayerFrost): ImageBitmap? =
    if (layers.isEmpty()) target?.let { cache.getForDraw(it.asAndroidBitmap(), size, kind) } else null

internal class CoverDrawBlend(private val blend: NowPlayingArtwork.Blend, size: Size) {
    private class Layer(val bitmap: ImageBitmap?, val weight: Float, val target: Boolean, size: Size) {
        private val source = bitmap?.let { coverCrop(it.width, it.height, size) }
        val crop = source?.size ?: IntSize.Zero
        val offset = source?.topLeft ?: IntOffset.Zero

        fun weightAt(progress: Float): Float = weight * (1f - progress) + if (target) progress else 0f
    }

    private val layers = if (blend.layers.isEmpty()) {
        listOf(Layer(blend.target, 1f, true, size))
    } else {
        val target = blend.target?.asAndroidBitmap()
        (blend.layers + NowPlayingArtwork.Layer(blend.target, 0f))
            .distinctBy { it.bitmap?.asAndroidBitmap() }
            .sortedBy { it.bitmap != null }
            .map { Layer(it.bitmap, it.weight, it.bitmap?.asAndroidBitmap() === target, size) }
    }
    private val missing = layers.firstOrNull { it.bitmap == null }

    fun missingWeight(progress: Float): Float = missing?.weightAt(progress) ?: 0f

    fun draw(scope: DrawScope, destination: IntSize, quality: FilterQuality, progress: Float) {
        var drawnWeight = 0f
        with(scope) {
            for (index in layers.indices) {
                val layer = layers[index]
                val bitmap = layer.bitmap
                val weight = layer.weightAt(progress)
                if (weight <= 0f) continue
                drawnWeight += weight
                if (bitmap != null) drawImage(bitmap, layer.offset, layer.crop, dstSize = destination,
                    alpha = (weight / drawnWeight).coerceAtMost(1f), filterQuality = quality)
            }
        }
    }
}

@Composable
internal fun rememberArtwork(
    source: ArtworkSource?,
    repository: ArtworkRepository,
    large: Boolean,
    artworkGate: ListArtworkGate? = null,
    nowPlaying: Boolean = false,
): DisplayedArtwork? {
    val session = if (source is ArtworkSource.Embedded) null else LocalArtworkSession.current
    val catalogueVisible = LocalCatalogueArtworkVisible.current
    val warm = remember(source, repository, large, session) {
        source?.let { repository.recentResolved(it, large) }
    }
    var resolved by remember(source, repository, large) {
        mutableStateOf(warm?.let { DisplayedArtwork(it.first, it.second, warm = true) })
    }
    LaunchedEffect(source, repository, large, session, artworkGate, catalogueVisible, nowPlaying) {
        if (source == null || (warm != null && nowPlaying)) return@LaunchedEffect
        if (artworkGate != null && source is ArtworkSource.Remote && resolved != null) return@LaunchedEffect
        suspend fun load() {
            val result = try {
                repository.resolve(source, large, cachedThumbnailFallback = nowPlaying)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: return
            val shown = resolved
            if (shown == null || shown.bitmap.asAndroidBitmap() !== result.second) {
                resolved = DisplayedArtwork(result.first, result.second.asImageBitmap())
            } else if (shown.source != result.first) {
                resolved = shown.copy(source = result.first)
            }
        }
        if (artworkGate != null) {
            var attempted = false
            artworkGate.allowed.collectLatest { allowed ->
                if (allowed && !attempted) {
                    load()
                    attempted = true
                }
            }
        } else {
            if (catalogueVisible != null && !catalogueVisible.value) snapshotFlow { catalogueVisible.value }.first { it }
            load()
        }
    }
    return resolved
}

@Composable
fun CoverImage(
    source: ArtworkSource?,
    repository: ArtworkRepository,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    contentDescription: String? = null,
    shape: androidx.compose.ui.graphics.Shape = LingerShapes.rounded(14.dp),
) {
    val resolved = rememberArtwork(source, repository, large = false, artworkGate = LocalListArtworkGate.current)
    val quality = if (size <= 56.dp) FilterQuality.Low else FilterQuality.High
    Box(modifier.size(size).clip(shape).background(Color.Black)) {
        if (resolved != null) {
            val bitmap = resolved.bitmap
            val image = Modifier.fillMaxSize()
            val imageModifier = if (resolved.warm) image else {
                val opacity = rememberArtworkOpacity(bitmap, fadeIn = true)
                val fading by remember(opacity) {
                    derivedStateOf(structuralEqualityPolicy()) { opacity.value < 1f }
                }
                if (fading) image.graphicsLayer { alpha = opacity.value } else image
            }
            Image(
                bitmap = bitmap,
                contentDescription = contentDescription,
                modifier = imageModifier,
                contentScale = ContentScale.Crop,
                filterQuality = quality,
            )
        }
    }
}

internal class CoverAnchor {
    var coordinates by mutableStateOf<LayoutCoordinates?>(null)

    fun boundsIn(viewport: LayoutCoordinates?): Rect? {
        val cover = coordinates ?: return null
        if (viewport == null || !viewport.isAttached || !cover.isAttached) return null
        val bounds = viewport.localBoundingBoxOf(cover, clipBounds = false)
        return bounds.takeIf {
            it.width > 1f && it.height > 1f &&
                it.right > 0f && it.bottom > 0f &&
                it.left < viewport.size.width && it.top < viewport.size.height
        }
    }
}

@Composable
fun LargeCoverImage(
    source: ArtworkSource?,
    repository: ArtworkRepository,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    onBitmap: (ImageBitmap?) -> Unit = {},
    allowSave: Boolean = true,
) {
    val resolved = rememberArtwork(source, repository, large = true)
    LaunchedEffect(source, resolved) { onBitmap(resolved?.bitmap) }
    val interaction = remember { MutableInteractionSource() }
    val anchor = remember { CoverAnchor() }
    val bitmap = resolved?.bitmap
    val opacity = rememberArtworkOpacity(bitmap, fadeIn = resolved?.warm != true)
    val handoff = remember(anchor) {
        derivedStateOf(structuralEqualityPolicy()) {
            val viewer = FullscreenArtworkState
            viewer.sourceAnchor === anchor && viewer.reveal > 0f
        }
    }
    val click = if (resolved != null) {
        Modifier.onPlaced { anchor.coordinates = it }
            .clickable(interactionSource = interaction, indication = null) {
                FullscreenArtworkState.show(resolved, anchor, opacity, allowSave)
            }
    } else Modifier
    Box(
        modifier.then(click).drawWithContent {
            if (!handoff.value) drawContent()
        }.background(Color.Black),
    ) {
        if (bitmap != null) Image(
            bitmap = bitmap,
            contentDescription = contentDescription,
            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = opacity.value },
            contentScale = ContentScale.Crop,
            filterQuality = FilterQuality.High,
        )
    }
}

internal object FullscreenArtworkState {
    var source by mutableStateOf<ArtworkSource?>(null)
        private set
    var reveal by mutableFloatStateOf(0f)
    var closing by mutableStateOf(false)
        private set
    var sourceAnchor by mutableStateOf<CoverAnchor?>(null)
        private set
    var sourceBitmap: ImageBitmap? = null
        private set
    var sourceOpacity: State<Float>? = null
        private set

    var allowSave = false
        private set
    private var settleJob: Job? = null
    private var viewerScope: CoroutineScope? = null

    fun attach(scope: CoroutineScope) {
        viewerScope = scope
        if (!closing) settle(open = true)
    }

    fun detach(scope: CoroutineScope) {
        if (viewerScope === scope) {
            viewerScope = null
            cancelSettle()
        }
    }

    fun show(artwork: DisplayedArtwork, anchor: CoverAnchor, opacity: State<Float>, allowSave: Boolean) {
        if (source != null) {
            if (closing && sourceAnchor === anchor) settle(open = true)
            return
        }
        sourceAnchor = anchor
        sourceBitmap = artwork.bitmap
        sourceOpacity = opacity
        this.allowSave = allowSave
        source = artwork.source
    }

    fun cancelSettle() {
        settleJob?.cancel()
        settleJob = null
    }

    fun settle(open: Boolean, releaseVelocity: Float = 0f) {
        val scope = viewerScope ?: return
        cancelSettle()
        closing = !open
        settleJob = scope.launch {
            animateCoverReveal(reveal, if (open) 1f else 0f, releaseVelocity) { reveal = it }
            if (!open && closing) clearSource()
        }
    }

    fun clearSource() {
        cancelSettle()
        reveal = 0f
        sourceAnchor = null
        sourceBitmap = null
        sourceOpacity = null
        allowSave = false
        source = null
        closing = false
    }
}

internal fun Modifier.artworkViewerBackdrop(): Modifier =
    coverBackdropBlur(scaleBackdrop = true) { FullscreenArtworkState.reveal }

private enum class ArtworkBack { TOUCH, SYSTEM }

@Composable
internal fun ArtworkViewer(
    repository: ArtworkRepository,
    online: Boolean,
    modifier: Modifier = Modifier,
    sourceBounds: () -> Rect?,
) {
    val viewer = FullscreenArtworkState
    val saveScope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { viewer.clearSource() } }
    val source = viewer.source ?: return
    val context = LocalContext.current
    key(viewer.sourceAnchor) {
        ArtworkViewerSession(
            source = source,
            online = online,
            modifier = modifier,
            sourceBounds = sourceBounds,
            onSave = save@{
                if (saving) return@save
                saving = true
                saveScope.launch {
                    try {
                        val saved = repository.saveOriginal(source)
                        LingerToastBus.post(
                            context.lingerString(
                                if (saved) R.string.player_artwork_saved else R.string.player_artwork_save_failed,
                            ),
                        )
                    } finally {
                        saving = false
                    }
                }
            },
        )
    }
}

@Composable
private fun ArtworkViewerSession(
    source: ArtworkSource,
    online: Boolean,
    modifier: Modifier,
    sourceBounds: () -> Rect?,
    onSave: () -> Unit,
) {
    val viewer = FullscreenArtworkState
    val scope = rememberCoroutineScope()
    val velocity = remember { CoverDragVelocity() }
    var zoomJob by remember { mutableStateOf<Job?>(null) }
    var backOwner by remember { mutableStateOf<ArtworkBack?>(null) }
    var backStart by remember { mutableFloatStateOf(1f) }
    var interruptedOpening by remember { mutableStateOf(false) }
    var backStartedDuringClose by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }

    fun settle(open: Boolean, releaseVelocity: Float = 0f) {
        if (!open) zoomJob?.cancel()
        viewer.settle(open, releaseVelocity)
    }

    fun beginBack(owner: ArtworkBack): Boolean {
        if (backOwner != null || (viewer.closing && owner == ArtworkBack.SYSTEM)) return false
        viewer.cancelSettle()
        zoomJob?.cancel()
        backOwner = owner
        backStart = viewer.reveal
        backStartedDuringClose = viewer.closing
        interruptedOpening = !backStartedDuringClose && backStart < 0.999f
        velocity.reset()
        velocity.add(backStart)
        return true
    }

    fun previewBack(owner: ArtworkBack, dismissed: Float) {
        if (backOwner != owner) return
        val shown = PlayerDismissMotion.revealAt(backStart, dismissed, interruptedOpening)
        velocity.add(shown)
        viewer.reveal = shown
    }

    fun finishBack(owner: ArtworkBack, commit: Boolean, reopen: Boolean = false) {
        if (backOwner != owner) return
        backOwner = null
        val open = reopen || (!commit && !backStartedDuringClose)
        val speed = velocity.release()
        settle(open, if (open) speed else PlayerDismissMotion.closeVelocity(speed, interruptedOpening))
    }

    fun setPan(x: Float, y: Float, viewport: IntSize) {
        val extraScale = (zoom - 1f).coerceAtLeast(0f) * 0.5f
        val maxX = extraScale * viewport.width
        val maxY = extraScale * viewport.height
        panX = x.coerceIn(-maxX, maxX)
        panY = y.coerceIn(-maxY, maxY)
    }

    val closing = viewer.closing
    DisposableEffect(viewer, scope) {
        viewer.attach(scope)
        onDispose { viewer.detach(scope) }
    }

    PredictiveBackHandler(enabled = true) { events ->
        if (!beginBack(ArtworkBack.SYSTEM)) {
            events.collect { }
            return@PredictiveBackHandler
        }
        try {
            events.collect { event -> previewBack(ArtworkBack.SYSTEM, dampedDismiss(event.progress)) }
        } catch (cancelled: CancellationException) {
            finishBack(ArtworkBack.SYSTEM, commit = false)
            throw cancelled
        }
        finishBack(ArtworkBack.SYSTEM, commit = true)
    }

    val gestureModifier = Modifier.pointerInput(source) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (backOwner == ArtworkBack.SYSTEM) return@awaitEachGesture
            val span = (size.width * 0.55f).coerceAtLeast(1f)
            var offset = Offset.Zero
            var swipeOrigin = 0f
            var pinched = false
            var drag = 0f
            var released = false
            try {
                while (backOwner != ArtworkBack.SYSTEM) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.pressed }
                    if (change == null) {
                        val up = event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull()
                        if (up != null && up.previousPressed && !up.isConsumed) {
                            released = true
                            drag = (offset.x + up.position.x - up.previousPosition.x - swipeOrigin) / span
                        }
                        if (backOwner == ArtworkBack.TOUCH || pinched) event.changes.forEach { it.consume() }
                        break
                    }
                    if (backOwner == ArtworkBack.SYSTEM) break
                    if (event.changes.count { it.pressed } >= 2) {
                        if (viewer.closing) break
                        if (!pinched) {
                            pinched = true
                            finishBack(ArtworkBack.TOUCH, commit = false)
                            zoomJob?.cancel()
                        }
                        zoom = (zoom * event.calculateZoom()).coerceIn(1f, 4f)
                        val pan = event.calculatePan()
                        setPan(panX + pan.x, panY + pan.y, size)
                        event.changes.forEach { it.consume() }
                    } else if (!pinched) {
                        val delta = change.position - change.previousPosition
                        if (!viewer.closing && zoom > 1.01f && backOwner != ArtworkBack.TOUCH) {
                            if (delta == Offset.Zero) continue
                            zoomJob?.cancel()
                            setPan(panX + delta.x, panY + delta.y, size)
                            change.consume()
                        } else {
                            offset += delta
                            if (backOwner != ArtworkBack.TOUCH) {
                                if (change.isConsumed) break
                                if (offset.getDistance() <= viewConfiguration.touchSlop) continue
                                val travel = if (viewer.closing) kotlin.math.abs(offset.x) else offset.x
                                if (travel <= kotlin.math.abs(offset.y) || !beginBack(ArtworkBack.TOUCH)) break
                                swipeOrigin = offset.x
                            }
                            drag = (offset.x - swipeOrigin) / span
                            if (backStartedDuringClose && drag < 0f) {
                                val shown = lerp(backStart, 1f, dampedDismiss(-drag))
                                velocity.add(shown)
                                viewer.reveal = shown
                            } else {
                                previewBack(ArtworkBack.TOUCH, dampedDismiss(drag))
                            }
                            change.consume()
                        }
                    }
                }
                finishBack(
                    ArtworkBack.TOUCH,
                    commit = released && dampedDismiss(drag) >= 0.18f,
                    reopen = released && backStartedDuringClose && dampedDismiss(-drag) >= 0.18f,
                )
            } finally {
                finishBack(ArtworkBack.TOUCH, commit = false)
            }
        }
    }

    val tapModifier = if (closing) Modifier else Modifier.pointerInput(source) {
        detectTapGestures(
            onPress = {
                if (viewer.reveal < CoverBackdropOpaqueAt && !viewer.closing && backOwner == null &&
                    tryAwaitRelease() && !viewer.closing && backOwner == null
                ) settle(open = false)
            },
            onTap = { if (!viewer.closing && backOwner == null) settle(open = false) },
            onDoubleTap = { position ->
                if (viewer.closing || backOwner != null) return@detectTapGestures
                zoomJob?.cancel()
                val viewport = size
                val startZoom = zoom
                val startX = panX
                val startY = panY
                val zoomingOut = startZoom > 1.01f
                val targetZoom = if (zoomingOut) 1f else 2.5f
                val scaleDelta = 1f - targetZoom / startZoom
                val targetX = if (zoomingOut) 0f else
                    startX + (position.x - viewport.width * 0.5f - startX) * scaleDelta
                val targetY = if (zoomingOut) 0f else
                    startY + (position.y - viewport.height * 0.5f - startY) * scaleDelta
                zoomJob = scope.launch {
                    animate(
                        initialValue = 0f,
                        targetValue = 1f,
                        animationSpec = if (zoomingOut) tween(220, easing = FastOutSlowInEasing)
                        else spring(dampingRatio = 0.8f, stiffness = 400f),
                    ) { progress, _ ->
                        zoom = lerp(startZoom, targetZoom, progress)
                        setPan(lerp(startX, targetX, progress), lerp(startY, targetY, progress), viewport)
                    }
                }
            },
        )
    }

    Box(
        modifier
            .fillMaxSize()
            .viewerCover(
                bitmap = viewer.sourceBitmap ?: return,
                sourceBounds = sourceBounds,
                sourceOpacity = viewer.sourceOpacity ?: return,
                zoom = { zoom },
                pan = { Offset(panX, panY) },
                progress = { viewer.reveal },
            )
            .shareExitTouch { viewer.closing }
            .then(gestureModifier)
            .then(tapModifier),
    ) {
        if (viewer.allowSave && source !is ArtworkSource.Fallback) {
            val canSave = online || source is ArtworkSource.Embedded
            val active by remember {
                derivedStateOf(structuralEqualityPolicy()) { viewer.reveal >= 0.5f }
            }
            val interactive = active && !closing && backOwner == null
            val shape = LingerShapes.pill()
            val colors = IconButtonDefaults.filledTonalIconButtonColors()
            val content: @Composable () -> Unit = {
                Icon(
                    painter = painterResource(R.drawable.sym_arrow_downward),
                    contentDescription = stringResource(
                        if (source is ArtworkSource.Embedded) R.string.player_artwork_save_gallery
                        else R.string.player_artwork_download_original,
                    ),
                    modifier = Modifier.size(16.dp),
                    tint = if (canSave) colors.contentColor else colors.disabledContentColor,
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp)
                    .width(46.dp)
                    .height(28.dp)
                    .graphicsLayer {
                        val shown = viewer.reveal.coerceIn(0f, 1f)
                        translationY = (size.height + 16.dp.toPx()) * (1f - shown)
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (interactive) {
                    FilledTonalIconButton(
                        enabled = canSave,
                        onClick = { if (!viewer.closing && backOwner == null) onSave() },
                        modifier = Modifier.fillMaxSize(),
                        shapes = IconButtonDefaults.shapes(shape = shape),
                        colors = colors,
                        content = { content() },
                    )
                } else {
                    Box(
                        Modifier.fillMaxSize()
                            .background(if (canSave) colors.containerColor else colors.disabledContainerColor, shape)
                            .clearAndSetSemantics { hideFromAccessibility() },
                        contentAlignment = Alignment.Center,
                    ) { content() }
                }
            }
        }
    }
}

private fun Modifier.viewerCover(
    bitmap: ImageBitmap,
    sourceBounds: () -> Rect?,
    sourceOpacity: State<Float>,
    zoom: () -> Float,
    pan: () -> Offset,
    progress: () -> Float,
): Modifier = drawWithCache {
    val image = bitmap.asAndroidBitmap()
    val imageWidth = bitmap.width.toFloat()
    val imageHeight = bitmap.height.toFloat()
    val fitScale = minOf(size.width / imageWidth, size.height / imageHeight)
    val dst = RectF()
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    val screenCenter = Offset(size.width * 0.5f, size.height * 0.5f)
    onDrawBehind {
        val shown = progress()
        if (shown <= 0f) return@onDrawBehind
        drawRect(Color.Black, alpha = coverBackdropAlpha(shown))

        val tucked = 1f - shown
        val bounds = if (tucked > 0f) sourceBounds() else null
        val startCenter = bounds?.center ?: screenCenter
        val startScale = if (bounds != null) {
            maxOf(bounds.width / imageWidth, bounds.height / imageHeight)
        } else if (tucked > 0f) fitScale * 0.5f else fitScale

        val center = startCenter * tucked + screenCenter * shown + pan() * shown
        val scale = (startScale * tucked + fitScale * shown) * (1f + (zoom() - 1f) * shown)
        val halfW = imageWidth * scale * 0.5f
        val halfH = imageHeight * scale * 0.5f
        dst.set(center.x - halfW, center.y - halfH, center.x + halfW, center.y + halfH)

        val left = maxOf(dst.left, (bounds?.left ?: 0f) * tucked, 0f)
        val top = maxOf(dst.top, (bounds?.top ?: 0f) * tucked, 0f)
        val right = minOf(dst.right, (bounds?.right ?: size.width) * tucked + size.width * shown, size.width)
        val bottom = minOf(dst.bottom, (bounds?.bottom ?: size.height) * tucked + size.height * shown, size.height)
        if (right <= left || bottom <= top) return@onDrawBehind

        val initialAlpha = if (bounds != null) sourceOpacity.value else 0f
        val artworkAlpha = if (bounds != null) initialAlpha * tucked + shown else (shown * 2f).coerceAtMost(1f)
        paint.alpha = (artworkAlpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        clipRect(left, top, right, bottom) {
            if (shown < CoverBackdropOpaqueAt) {
                drawRect(Color.Black, topLeft = Offset(left, top), size = Size(right - left, bottom - top))
            }
            drawIntoCanvas { it.nativeCanvas.drawBitmap(image, null, dst, paint) }
        }
    }
}

private const val ARTWORK_FADE_MS = 720

@Composable
private fun rememberArtworkOpacity(bitmap: ImageBitmap?, fadeIn: Boolean): State<Float> {
    val fade = remember { Animatable(if (fadeIn) 0f else 1f) }
    LaunchedEffect(bitmap, fadeIn) {
        if (bitmap == null) {
            fade.snapTo(0f)
        } else if (!fadeIn) {
            fade.snapTo(1f)
        } else {
            fade.snapTo(0f)
            fade.animateTo(1f, tween(ARTWORK_FADE_MS, easing = FastOutSlowInEasing))
        }
    }
    return fade.asState()
}

private const val PALETTE_ALPHA = 0.9f

private class PaletteBlend(val current: ImageBitmap, previous: ImageBitmap?) {
    var previous by mutableStateOf(previous)
    val progress = Animatable(0f)
}

@Composable
fun PaletteBackground(
    artwork: ImageBitmap?,
    repository: PaletteRepository,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
) {
    var pending by remember(repository) { mutableStateOf<ImageBitmap?>(null) }
    var blend by remember(repository) { mutableStateOf<PaletteBlend?>(null) }
    LaunchedEffect(artwork, repository, visible) {
        pending = null
        if (visible) pending = artwork?.let { repository.backgroundBitmap(it) }
    }
    LaunchedEffect(repository, visible) {
        if (!visible) {
            blend?.let {
                it.progress.snapTo(1f)
                it.previous = null
            }
            return@LaunchedEffect
        }
        snapshotFlow { pending }.collect {
            val next = pending ?: return@collect
            val current = blend?.current
            if (next === current) return@collect
            val transition = PaletteBlend(next, current)
            blend = transition
            transition.progress.animateTo(1f, tween(680, easing = FastOutSlowInEasing))
            transition.previous = null
        }
    }
    Spacer(modifier.fillMaxSize().drawWithCache {
        val transition = blend ?: return@drawWithCache onDrawBehind {}
        val current = transition.current.asAndroidBitmap()
        val previous = transition.previous?.asAndroidBitmap()
        val edge = size.maxDimension
        val left = (size.width - edge) * 0.5f
        val top = (size.height - edge) * 0.5f
        val destination = RectF(left, top, left + edge, top + edge)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        onDrawBehind {
            val progress = transition.progress.value
            val incomingAlpha = PALETTE_ALPHA * progress
            clipRect {
                drawIntoCanvas { canvas ->
                    if (previous != null && progress < 1f) {
                        val outgoingAlpha = (PALETTE_ALPHA - incomingAlpha) / (1f - incomingAlpha)
                        paint.alpha = (outgoingAlpha * 255f).roundToInt()
                        canvas.nativeCanvas.drawBitmap(previous, null, destination, paint)
                    }
                    if (incomingAlpha > 0f) {
                        paint.alpha = (incomingAlpha * 255f).roundToInt()
                        canvas.nativeCanvas.drawBitmap(current, null, destination, paint)
                    }
                }
            }
        }
    })
}
