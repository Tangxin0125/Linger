package com.linger.wear.ui.components

import android.graphics.Rect
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnVisibleItemInfo
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonColors
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.linger.wear.R
import com.linger.wear.core.design.LingerShapes
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.abs

private fun StringBuilder.appendTwoDigits(value: Long): StringBuilder {
    if (value < 10) append('0')
    return append(value)
}

fun formatDuration(ms: Long): String {
    if (ms <= 0) return "0:00"
    val total = ms / 1000
    return StringBuilder(8)
        .append(total / 60)
        .append(':')
        .appendTwoDigits(total % 60)
        .toString()
}

fun formatTotalDuration(ms: Long): String {
    if (ms <= 0) return "0:00"
    val total = ms / 1000
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val seconds = total % 60
    return if (hours > 0) {
        StringBuilder(10)
            .append(hours)
            .append(':')
            .appendTwoDigits(minutes)
            .append(':')
            .appendTwoDigits(seconds)
            .toString()
    } else {
        StringBuilder(8)
            .append(minutes)
            .append(':')
            .appendTwoDigits(seconds)
            .toString()
    }
}

@Composable
internal fun rememberPlayingSongKey(
    container: com.linger.wear.data.AppContainer,
    savedSongsPage: Boolean = false,
): State<String?> {
    val flow = remember(container, savedSongsPage) {
        container.playerConnection.state.map { state ->
            val entry = state.currentEntry?.takeIf { it.fromSavedSongsPage == savedSongsPage }
            if (savedSongsPage) entry?.localUri else entry?.song?.id
        }.distinctUntilChanged()
    }
    return flow.collectAsStateWithLifecycle(initialValue = null)
}

@Composable
fun ScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
) {
    androidx.wear.compose.material3.ListHeader(modifier = modifier.fillMaxWidth()) {
        androidx.compose.foundation.layout.Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

fun PaddingValues.roundScrollPadding(top: Dp = 6.dp, bottom: Dp = 28.dp): PaddingValues =
    PaddingValues(
        start = calculateStartPadding(LayoutDirection.Ltr),
        top = calculateTopPadding() + top,
        end = calculateEndPadding(LayoutDirection.Ltr),
        bottom = calculateBottomPadding() + bottom,
    )

internal val BackToTopHeight = 28.dp
internal val BackToTopBottomInset = 6.dp

@Composable
internal fun BoxScope.BackToTopButton(
    state: TransformingLazyColumnState,
    motion: BackToTopScroll,
    modifier: Modifier = Modifier,
    artworkGate: ListArtworkGate? = null,
) {
    val scope = rememberCoroutineScope()
    var returning by remember(state) { mutableStateOf(false) }
    val visible by remember(motion) {
        derivedStateOf(structuralEqualityPolicy()) { motion.isVisible() }
    }
    if (!visible) return

    Box(
        modifier = modifier.align(Alignment.BottomCenter).padding(bottom = BackToTopBottomInset)
            .graphicsLayer { translationY = motion.offset() },
    ) {
        FilledTonalIconButton(
            onClick = {
                if (!returning) {
                    returning = true
                    artworkGate?.jumping = true
                    scope.launch {
                        try {
                            motion.beginReturn()
                            val listReturn = launch {
                                try {
                                    state.returnToTop(motion)
                                    if (artworkGate != null) delay(64)
                                } finally {
                                    artworkGate?.jumping = false
                                }
                            }
                            motion.animateExit()
                            listReturn.join()
                        } finally {
                            motion.endReturn()
                            returning = false
                            artworkGate?.jumping = false
                        }
                    }
                }
            },
            modifier = Modifier.width(46.dp).height(BackToTopHeight),
            shapes = IconButtonDefaults.shapes(shape = LingerShapes.pill()),
        ) {
            Icon(
                painter = painterResource(R.drawable.sym_arrow_upward),
                contentDescription = stringResource(R.string.action_back_to_top),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
fun SortPillButton(
    editing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    FilledTonalIconButton(
        onClick = {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onClick()
        },
        modifier = modifier.width(40.dp).height(28.dp),
        shapes = IconButtonDefaults.shapes(shape = LingerShapes.pill()),
    ) {
        Icon(
            painter = painterResource(
                if (editing) R.drawable.sym_check else R.drawable.sym_edit
            ),
            contentDescription = stringResource(if (editing) R.string.action_finish_reorder else R.string.action_reorder),
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
fun SortBarButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
        leading?.invoke()
        IconPillButton(
            iconRes = R.drawable.sym_sort,
            contentDescription = stringResource(R.string.action_sort_order, label),
            onClick = onClick,
            tint = MaterialTheme.colorScheme.primary,
        )
    }
}

@androidx.compose.runtime.Stable
class ReorderState {
    var draggingKey by mutableStateOf<Any?>(null)
        private set
    var fromIndex by androidx.compose.runtime.mutableIntStateOf(-1)
        private set
    var toIndex by androidx.compose.runtime.mutableIntStateOf(-1)
        private set
    var delta by mutableFloatStateOf(0f)
        private set
    var rowHeight by mutableFloatStateOf(0f)
        private set
    private var slotPitch = 0f
    var settling by mutableStateOf(false)
        private set
    var urge by mutableFloatStateOf(0f)
        internal set

    private var minIndex = 0
    private var lastDirection = 0
    private var reverseArmed = true

    val active: Boolean get() = draggingKey != null && !settling

    val canMoveUp: Boolean get() = fromIndex > minIndex

    fun canMoveDown(count: Int): Boolean =
        fromIndex < (count - 1).coerceAtLeast(minIndex)

    fun begin(key: Any, index: Int, height: Float, floor: Int = 0, pitch: Float = 0f) {
        draggingKey = key
        fromIndex = index
        toIndex = index
        minIndex = floor
        delta = 0f
        rowHeight = height
        slotPitch = if (pitch > 0f) pitch else height
        settling = false
        urge = 0f
        lastDirection = 0
        reverseArmed = true
    }

    fun update(
        offset: Float,
        count: Int,
        pointerMotion: Float,
        scrollMotion: Float,
    ): Pair<Int, Int>? {
        delta = offset
        if (fromIndex < 0 || rowHeight <= 0f) return null
        val threshold = slotPitch * 0.55f
        val direction = when {
            offset > threshold -> 1
            offset < -threshold -> -1
            else -> {
                reverseArmed = true
                return null
            }
        }
        val followsPointer = pointerMotion * direction > 0f
        val followsScroll = scrollMotion * direction > 0f
        if (!followsPointer && !followsScroll) return null
        if (!reverseArmed && (direction != lastDirection || !followsPointer)) return null
        val last = (count - 1).coerceAtLeast(minIndex)
        val to = (fromIndex + direction).coerceIn(minIndex, last)
        if (to == fromIndex) return null
        val from = fromIndex
        fromIndex = to
        toIndex = to
        lastDirection = direction
        reverseArmed = false
        return from to to
    }

    fun release() {
        if (fromIndex < 0) {
            finish()
            return
        }
        urge = 0f
        settling = true
    }

    fun finish() {
        draggingKey = null
        settling = false
        delta = 0f
        urge = 0f
        fromIndex = -1
        toIndex = -1
        slotPitch = 0f
        lastDirection = 0
        reverseArmed = true
    }
}

private fun edgeScrollPixels(urge: Float): Float = urge.coerceIn(-1f, 1f) * 4f

private fun TransformingLazyColumnState.keepAnchorForSwap(from: Int, to: Int) {
    val anchorIndex = anchorItemIndex
    if (anchorIndex == from || anchorIndex == to) {
        requestScrollToItem(anchorIndex, anchorItemScrollOffset)
    }
}

fun Modifier.reorderItem(
    key: Any,
    index: Int,
    state: ReorderState,
    listState: TransformingLazyColumnState,
    leadingItems: Int,
    itemCount: () -> Int,
    onCommit: (Int, Int) -> Unit,
    enabled: Boolean = true,
    minIndex: Int = 0,
    onCommitEnd: (() -> Unit)? = null,
): Modifier = composed {
    val view = LocalView.current
    val liveCount = rememberUpdatedState(itemCount)
    val liveCommit = rememberUpdatedState(onCommit)
    val liveIndex = rememberUpdatedState(index)
    val liveLeadingItems = rememberUpdatedState(leadingItems)
    val liveCommitEnd = rememberUpdatedState(onCommitEnd)
    val slotSpacingPx = with(androidx.compose.ui.platform.LocalDensity.current) { 4.dp.toPx() }
    var pinTop by remember { mutableFloatStateOf(0f) }
    var settleFromPx by remember { mutableFloatStateOf(0f) }
    val dragged = remember(state, key) {
        derivedStateOf(structuralEqualityPolicy()) { state.draggingKey == key }
    }.value
    val settling = dragged && state.settling
    val active = dragged && !settling
    val shift = remember { androidx.compose.animation.core.Animatable(0f) }
    val settle = remember { androidx.compose.animation.core.Animatable(0f) }
    val pointerMotion = remember { floatArrayOf(0f) }

    fun liveSlot(): TransformingLazyColumnVisibleItemInfo? =
        listState.layoutInfo.visibleItems.firstOrNull { it.key == key }

    fun placedSlot(): TransformingLazyColumnVisibleItemInfo? =
        liveSlot()?.takeIf { it.index == liveLeadingItems.value + state.toIndex }

    fun tryMove(scrollMotion: Float = 0f, slot: TransformingLazyColumnVisibleItemInfo? = placedSlot()): Boolean {
        if (slot == null) return false
        val offset = pinTop - slot.offset
        val dy = pointerMotion[0]
        val move = state.update(offset, liveCount.value(), dy, scrollMotion)
        pointerMotion[0] = if (move != null && dy * (move.second - move.first) > 0f) {
            val remaining = (abs(dy) - slot.measuredHeight - slotSpacingPx).coerceAtLeast(0f)
            if (dy > 0f) remaining else -remaining
        } else {
            0f
        }
        if (move == null) return false
        val nextSlot = slot.index + (move.second - move.first)
        listState.keepAnchorForSwap(slot.index, nextSlot)
        liveCommit.value(move.first, move.second)
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        return true
    }

    var previousIndex by remember { androidx.compose.runtime.mutableIntStateOf(index) }
    androidx.compose.runtime.LaunchedEffect(index, dragged) {
        if (index != previousIndex && !dragged && state.rowHeight > 0f) {
            val jump = (previousIndex - index) * state.rowHeight
            previousIndex = index
            shift.snapTo(jump)
            shift.animateTo(
                targetValue = 0f,
                animationSpec = androidx.compose.animation.core.tween(
                    150,
                    easing = androidx.compose.animation.core.FastOutSlowInEasing,
                ),
            )
        } else {
            previousIndex = index
            if (!dragged) shift.snapTo(0f)
        }
    }
    LaunchedEffect(settling, dragged) {
        if (dragged && state.settling) {
            settle.snapTo(0f)
            settle.animateTo(
                targetValue = 1f,
                animationSpec = androidx.compose.animation.core.tween(
                    160,
                    easing = androidx.compose.animation.core.FastOutSlowInEasing,
                ),
            )
            state.finish()
        } else if (dragged) {
            settle.snapTo(0f)
        }
    }
    LaunchedEffect(active, listState) {
        if (!active) return@LaunchedEffect
        var lastFrameNanos = 0L
        while (state.draggingKey == key && state.active) {
            val now = androidx.compose.runtime.withFrameNanos { it }
            val frameScale = if (lastFrameNanos == 0L) {
                1f
            } else {
                ((now - lastFrameNanos) / 16_666_667f).coerceIn(0f, 3f)
            }
            lastFrameNanos = now
            if (!state.active || state.draggingKey != key) break
            val slot = placedSlot() ?: continue
            if (tryMove(slot = slot)) continue
            val urge = state.urge
            val allowed = when {
                urge < 0f -> state.canMoveUp
                urge > 0f -> state.canMoveDown(liveCount.value())
                else -> false
            }
            if (allowed) {
                val consumed = listState.dispatchRawDelta(edgeScrollPixels(urge) * frameScale)
                if (consumed != 0f) tryMove(scrollMotion = consumed)
            }
        }
    }

    this
        .then(
            if (!enabled) {
                Modifier
            } else {
                Modifier.pointerInput(key, enabled, listState) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val hold = awaitLongPressOrCancellation(down.id)
                            ?: return@awaitEachGesture
                        val startSlot = liveSlot() ?: return@awaitEachGesture
                        val indexNow = liveIndex.value
                        if (startSlot.index != liveLeadingItems.value + indexNow ||
                            startSlot.measuredHeight <= 0 || state.active
                        ) return@awaitEachGesture
                        hold.consume()
                        pinTop = startSlot.offset.toFloat()
                        pointerMotion[0] = 0f
                        val grabY = hold.position.y
                        val maxStep = (startSlot.measuredHeight * 3f).coerceAtLeast(72f)
                        state.begin(
                            key,
                            indexNow,
                            startSlot.measuredHeight.toFloat(),
                            minIndex,
                            pitch = startSlot.measuredHeight + slotSpacingPx,
                        )
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == hold.id } ?: break
                                if (!change.pressed) break
                                change.consume()
                                val dy = (change.position.y - change.previousPosition.y)
                                    .coerceIn(-maxStep, maxStep)
                                if (dy == 0f) continue
                                pinTop += dy
                                pointerMotion[0] += dy
                                val fingerY = pinTop + grabY
                                val viewport = listState.layoutInfo.viewportSize.height.toFloat()
                                val edge = viewport * 0.18f
                                state.urge = when {
                                    edge <= 0f -> 0f
                                    fingerY < edge -> -((edge - fingerY) / edge).coerceIn(0f, 1f)
                                    fingerY > viewport - edge ->
                                        ((fingerY - (viewport - edge)) / edge).coerceIn(0f, 1f)
                                    else -> 0f
                                }
                                tryMove()
                            }
                            settleFromPx = liveSlot()?.let { pinTop - it.offset } ?: state.delta
                            state.release()
                            liveCommitEnd.value?.invoke()
                        } finally {
                            if (state.draggingKey == key && !state.settling) state.finish()
                        }
                    }
                }
            }
        )
        .graphicsLayer {
            translationY = if (dragged) {
                val bound = (state.rowHeight * 2f).coerceAtLeast(48f)
                val live = liveSlot()?.let { pinTop - it.offset }
                if (state.settling) {
                    (live ?: settleFromPx).coerceIn(-bound, bound) * (1f - settle.value)
                } else {
                    (live ?: state.delta).coerceIn(-bound, bound)
                }
            } else {
                shift.value
            }
        }
        .zIndex(if (dragged) 1f else 0f)
}

fun Modifier.rowProgressRing(
    progress: () -> Float,
    color: Color,
    corner: Dp = 20.dp,
    stroke: Dp = 1.5.dp,
    opacity: () -> Float = { 1f },
): Modifier = drawWithCache {
    val outline = androidx.compose.ui.graphics.Path()
    val segment = androidx.compose.ui.graphics.Path()
    val measure = androidx.compose.ui.graphics.PathMeasure()
    val strokePx = stroke.toPx()
    val inset = strokePx / 2f
    outline.addRoundRect(
        androidx.compose.ui.geometry.RoundRect(
            left = inset,
            top = inset,
            right = size.width - inset,
            bottom = size.height - inset,
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                (corner.toPx() - inset).coerceAtLeast(0f)
            ),
        )
    )
    measure.setPath(outline, false)
    val length = measure.length
    val trackStroke = androidx.compose.ui.graphics.drawscope.Stroke(strokePx)
    val progressStroke = androidx.compose.ui.graphics.drawscope.Stroke(
        width = strokePx,
        cap = androidx.compose.ui.graphics.StrokeCap.Round,
    )
    onDrawWithContent {
        drawContent()
        val fraction = progress().coerceIn(0f, 1f)
        val alpha = opacity()
        if (fraction > 0f && alpha > 0f) {
            drawPath(path = outline, color = color, alpha = 0.25f * alpha, style = trackStroke)
            segment.reset()
            measure.getSegment(0f, length * fraction, segment, true)
            drawPath(path = segment, color = color, alpha = alpha, style = progressStroke)
        }
    }
}

private val GestureExclusion = Any()
private var gestureExclusionOwners = 0

fun Modifier.excludeSystemGestures(): Modifier = composed {
    val view = LocalView.current
    var size by remember { mutableStateOf(IntSize.Zero) }
    DisposableEffect(view, size) {
        val root = view.rootView
        if (size.width > 0 && root.width > 0 && root.height > 0) {
            val rects = listOf(Rect(0, 0, root.width, root.height))
            root.systemGestureExclusionRects = rects
            view.systemGestureExclusionRects = rects
        }
        synchronized(GestureExclusion) { gestureExclusionOwners++ }
        onDispose {
            val last = synchronized(GestureExclusion) {
                gestureExclusionOwners = (gestureExclusionOwners - 1).coerceAtLeast(0)
                gestureExclusionOwners == 0
            }
            if (last) {
                runCatching { root.systemGestureExclusionRects = emptyList<Rect>() }
                runCatching { view.systemGestureExclusionRects = emptyList<Rect>() }
            }
        }
    }
    onSizeChanged { size = it }
}

@Composable
fun IconPillButton(
    iconRes: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    tint: Color? = null,
    enabled: Boolean = true,
    iconModifier: Modifier = Modifier,
    colors: IconButtonColors? = null,
) {
    FilledTonalIconButton(
        onClick = onClick,
        modifier = modifier.width(40.dp).height(28.dp),
        enabled = enabled,
        shapes = IconButtonDefaults.shapes(shape = LingerShapes.pill()),
        colors = colors ?: if (active) {
            IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            )
        } else {
            IconButtonDefaults.filledTonalIconButtonColors()
        },
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            modifier = iconModifier.size(16.dp),
            tint = tint ?: androidx.wear.compose.material3.LocalContentColor.current,
        )
    }
}

@Composable
fun TextPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    androidx.wear.compose.material3.FilledTonalButton(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = 28.dp)
            .height(28.dp),
        shape = LingerShapes.pill(),
        colors = if (active) {
            androidx.wear.compose.material3.ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            )
        } else {
            androidx.wear.compose.material3.ButtonDefaults.filledTonalButtonColors()
        },
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
        )
    }
}

@Composable
fun StatusPill(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, LingerShapes.pill())
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

fun Modifier.crownScroll(
    onScroll: (Float) -> Unit,
): Modifier = composed {
    val focusRequester = remember { FocusRequester() }
    val view = LocalView.current
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    this
        .focusRequester(focusRequester)
        .focusable()
        .onRotaryScrollEvent { event ->
            onScroll(event.verticalScrollPixels)
            if (abs(event.verticalScrollPixels) > 0.5f) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            true
        }
}

fun dampedDismiss(raw: Float, strength: Float = 0.9f): Float {
    val r = raw.coerceAtLeast(0f)
    return r / (1f + strength * r)
}

fun Modifier.predictiveSwipeBack(
    progress: () -> Float,
    onProgress: (Float) -> Unit,
    onRelease: (finishClose: Boolean) -> Unit,
    canStart: (Offset, IntSize) -> Boolean = { _, _ -> true },
): Modifier = composed {
    val currentCanStart = rememberUpdatedState(canStart)
    val currentProgress = rememberUpdatedState(progress)
    val currentOnProgress = rememberUpdatedState(onProgress)
    val currentOnRelease = rememberUpdatedState(onRelease)
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (!currentCanStart.value(down.position, size)) return@awaitEachGesture
            val span = (size.width * 0.55f).coerceAtLeast(1f)
            var startProgress = 1f
            var travelled = 0f
            var dismissed = 0f
            var active = false
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change == null || !change.pressed) {
                    if (active) currentOnRelease.value(dismissed >= 0.3f)
                    return@awaitEachGesture
                }
                if (!active) {
                    if (change.isConsumed) return@awaitEachGesture
                    val dx = change.position.x - down.position.x
                    val dy = change.position.y - down.position.y
                    val slop = viewConfiguration.touchSlop
                    if (dx * dx + dy * dy <= slop * slop) continue
                    if (dx <= abs(dy)) return@awaitEachGesture
                    active = true
                    startProgress = currentProgress.value()
                    travelled = dx
                } else {
                    travelled += change.position.x - change.previousPosition.x
                }
                dismissed = dampedDismiss(travelled / span)
                currentOnProgress.value((startProgress - dismissed).coerceIn(0f, 1f))
                change.consume()
            }
        }
    }
}

@Composable
fun EmptyState(
    title: String,
    message: String? = null,
    modifier: Modifier = Modifier,
) {
    androidx.compose.foundation.layout.Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        if (message != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
fun LabeledValue(label: String, value: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text = value, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
