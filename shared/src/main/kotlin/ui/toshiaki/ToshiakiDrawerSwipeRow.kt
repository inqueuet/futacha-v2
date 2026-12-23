@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

private enum class ToshiakiDrawerSwipePhase {
    IDLE,
    DRAGGING,
    RETURNING,
    DISMISSING,
    COLLAPSING
}

/**
 * reference app-compatible row dismissal.
 *
 * The old reference app does not use Material's anchored dismiss state. It starts after
 * horizontal touch slop, accepts either a half-width release or a matching
 * horizontal fling, translates/fades for 200 ms, then collapses the row for a
 * further 200 ms before mutating the drawer data.
 */
/**
 * Starts the removal of a row swiped away, and answers whether its item went: true once it is removed (the list drops the
 * row), false when it was refused, failed or was cancelled before it answered (the row is put back). The visible row
 * changes only when the removal took: a refused or failed one left the row collapsed to nothing, the item still there.
 */
/** Starts a drawer row's removal on work that outlives the drawer (the app gives lasting work; a test its own scope). */
internal fun interface ToshiakiRemovalLaunch {
    fun launch(@com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit): kotlinx.coroutines.Job
}

internal fun interface ToshiakiRowRemoval {
    fun start(): kotlinx.coroutines.Deferred<Boolean>

    companion object {
        /** A removal that cannot be refused (closing a tab, which only changes the screen's own state). */
        fun done(remove: () -> Unit) = ToshiakiRowRemoval {
            remove()
            kotlinx.coroutines.CompletableDeferred(true)
        }

        /** A removal [launch] runs (the work outlives the drawer); false when its job ends without an answer. */
        fun launched(launch: ToshiakiRemovalLaunch, @com.valoser.futacha.shared.util.OutlivesTheScreen remove: suspend () -> Boolean) =
            ToshiakiRowRemoval {
                val removed = kotlinx.coroutines.CompletableDeferred<Boolean>()
                launch.launch { removed.complete(remove()) }.invokeOnCompletion { removed.complete(false) }
                removed
            }

        /** Nothing is removed (the row cannot be named): [tell] says so, and the row is put back. */
        fun refused(tell: () -> Unit) = ToshiakiRowRemoval {
            tell()
            kotlinx.coroutines.CompletableDeferred(false)
        }
    }
}

@Composable
internal fun ToshiakiDismissibleDrawerRow(
    itemKey: Any,
    onDismissed: ToshiakiRowRemoval,
    enabled: Boolean = true,
    /**
     * The drawer's parent owns a leftward drag while it is open.  The reference app
     * still allows a rightward row dismissal, so callers can opt into that
     * directional split instead of disabling row gestures altogether.
     */
    allowRightSwipeOnly: Boolean = false,
    content: @Composable () -> Unit
) {
    // A disabled row remains completely transparent to pointer input. This
    // is useful for surfaces where a parent owns every horizontal gesture.
    if (!enabled) {
        content()
        return
    }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val viewConfiguration = LocalViewConfiguration.current
    val latestOnDismissed by rememberUpdatedState(onDismissed)
    val velocityTracker = remember(itemKey) { VelocityTracker() }
    val touchSlopPx = viewConfiguration.touchSlop
    val minFlingVelocityPx = with(density) {
        50.dp.toPx() * TOSHIAKI_DRAWER_SWIPE_MIN_FLING_MULTIPLIER
    }
    val maxFlingVelocityPx = with(density) { 8_000.dp.toPx() }

    var rowWidthPx by remember(itemKey) { mutableFloatStateOf(0f) }
    var rowHeightPx by remember(itemKey) { mutableFloatStateOf(0f) }
    var rawDistancePx by remember(itemKey) { mutableFloatStateOf(0f) }
    var translationX by remember(itemKey) { mutableFloatStateOf(0f) }
    var swipeAlpha by remember(itemKey) { mutableFloatStateOf(1f) }
    var collapseFraction by remember(itemKey) { mutableFloatStateOf(1f) }
    var phase by remember(itemKey) { mutableStateOf(ToshiakiDrawerSwipePhase.IDLE) }

    fun animateBack() {
        if (phase == ToshiakiDrawerSwipePhase.RETURNING) return
        scope.launch {
            phase = ToshiakiDrawerSwipePhase.RETURNING
            val startTranslation = translationX
            val startAlpha = swipeAlpha
            Animatable(0f).animateTo(
                targetValue = 1f,
                animationSpec = tween(TOSHIAKI_DRAWER_SWIPE_ANIMATION_MILLIS)
            ) {
                translationX = startTranslation * (1f - value)
                swipeAlpha = startAlpha + (1f - startAlpha) * value
            }
            rawDistancePx = 0f
            swipeAlpha = 1f
            phase = ToshiakiDrawerSwipePhase.IDLE
        }
    }
    // A gesture outlives a composition: it calls the newest animateBack, not the one of its first composition.
    val latestAnimateBack by androidx.compose.runtime.rememberUpdatedState { animateBack() }

    fun animateDismiss(direction: Float) {
        if (phase == ToshiakiDrawerSwipePhase.DISMISSING || phase == ToshiakiDrawerSwipePhase.COLLAPSING) return
        scope.launch {
            phase = ToshiakiDrawerSwipePhase.DISMISSING
            val startTranslation = translationX
            val startAlpha = swipeAlpha
            Animatable(0f).animateTo(
                targetValue = 1f,
                animationSpec = tween(TOSHIAKI_DRAWER_SWIPE_ANIMATION_MILLIS)
            ) {
                translationX = startTranslation + (direction * rowWidthPx - startTranslation) * value
                swipeAlpha = startAlpha * (1f - value)
            }
            phase = ToshiakiDrawerSwipePhase.COLLAPSING
            Animatable(1f).animateTo(
                // The old ListView listener collapses to one pixel before
                // the data mutation; collapsing straight to zero changes the
                // neighbouring-row timing and looks like a different motion.
                targetValue = 1f / rowHeightPx.coerceAtLeast(1f),
                animationSpec = tween(TOSHIAKI_DRAWER_SWIPE_ANIMATION_MILLIS)
            ) { collapseFraction = value }
            // The reference app calls the database mutation only after both animations.
            if (latestOnDismissed.start().await()) return@launch
            // Not removed: the row comes back (the list still has its item).
            Animatable(collapseFraction).animateTo(1f, tween(TOSHIAKI_DRAWER_SWIPE_ANIMATION_MILLIS)) { collapseFraction = value }
            translationX = 0f
            rawDistancePx = 0f
            swipeAlpha = 1f
            phase = ToshiakiDrawerSwipePhase.IDLE
        }
    }
    // A gesture outlives a composition: it calls the newest animateDismiss, not the one of its first composition.
    val latestAnimateDismiss by androidx.compose.runtime.rememberUpdatedState { direction: Float -> animateDismiss(direction) }

    val currentTranslationX = translationX
    val currentSwipeAlpha = swipeAlpha

    val rowModifier = Modifier
        .fillMaxWidth()
        .onSizeChanged { size ->
            if (size.width > 0) rowWidthPx = size.width.toFloat()
            // A16: kept current while the row is not collapsing (it was recorded once, so a row whose text
            // grew or shrank collapsed from its first height); the collapse reads it when it starts.
            if (collapseFraction >= 1f && size.height > 0) rowHeightPx = size.height.toFloat()
        }
        .toshiakiDrawerAnimatedHeight(collapseFraction)
        .clipToBounds()
        .pointerInput(itemKey, rowWidthPx, touchSlopPx, minFlingVelocityPx, maxFlingVelocityPx) {
            detectCompatDrawerHorizontalDragGestures(
                touchSlopPx = touchSlopPx,
                allowRightSwipeOnly = allowRightSwipeOnly,
                onDragStart = {
                    if (phase != ToshiakiDrawerSwipePhase.IDLE) return@detectCompatDrawerHorizontalDragGestures
                    velocityTracker.resetTracking()
                    rawDistancePx = 0f
                    translationX = 0f
                    swipeAlpha = 1f
                    phase = ToshiakiDrawerSwipePhase.DRAGGING
                },
                onHorizontalDrag = { change, dragAmount ->
                    if (phase != ToshiakiDrawerSwipePhase.DRAGGING) return@detectCompatDrawerHorizontalDragGestures
                    change.consume()
                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                    // Compose has already consumed touch slop before this
                    // callback. Add it back to retain the reference app listener's raw
                    // dx for alpha and the half-width decision, while keeping
                    // the displayed translation at dx - slop.
                    rawDistancePx += dragAmount
                    if (rawDistancePx != 0f && abs(rawDistancePx) <= abs(dragAmount)) {
                        rawDistancePx += rawDistancePx.sign * touchSlopPx
                    }
                    val direction = rawDistancePx.sign
                    translationX = if (abs(rawDistancePx) > touchSlopPx && direction != 0f) {
                        rawDistancePx - direction * touchSlopPx
                    } else {
                        0f
                    }
                    swipeAlpha = toshiakiDrawerSwipeAlpha(rawDistancePx, rowWidthPx)
                },
                onDragEnd = {
                    if (phase != ToshiakiDrawerSwipePhase.DRAGGING) return@detectCompatDrawerHorizontalDragGestures
                    val velocity = velocityTracker.calculateVelocity()
                    val shouldDismiss = shouldDismissCompatDrawerSwipe(
                        rawDistancePx = rawDistancePx,
                        widthPx = rowWidthPx,
                        xVelocityPxPerSecond = velocity.x,
                        yVelocityPxPerSecond = velocity.y,
                        minFlingVelocityPxPerSecond = minFlingVelocityPx,
                        maxFlingVelocityPxPerSecond = maxFlingVelocityPx,
                        swiping = true
                    )
                    if (shouldDismiss && rawDistancePx != 0f) {
                        latestAnimateDismiss(rawDistancePx.sign)
                    } else {
                        latestAnimateBack()
                    }
                },
                onDragCancel = {
                    if (phase == ToshiakiDrawerSwipePhase.DRAGGING) latestAnimateBack()
                }
            )
        }

    Box(modifier = rowModifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    translationX = currentTranslationX
                    alpha = currentSwipeAlpha
                }
        ) {
            content()
        }
    }
}

/**
 * Direction-aware variant of Compose's horizontal drag detector.
 *
 * [detectHorizontalDragGestures] consumes the touch-slop event before its
 * callback runs. That prevents the parent drawer from seeing a leftward drag
 * from a row. This detector waits until the direction is known and only then
 * consumes a rightward dismissal, leaving leftward/vertical gestures to the
 * drawer or list scroll container (#42).
 */
private suspend fun PointerInputScope.detectCompatDrawerHorizontalDragGestures(
    touchSlopPx: Float,
    allowRightSwipeOnly: Boolean,
    onDragStart: () -> Unit,
    onHorizontalDrag: (PointerInputChange, Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit
) {
    awaitEachGesture {
        val down = awaitFirstDown(
            requireUnconsumed = false,
            pass = PointerEventPass.Initial
        )
        var totalDx = 0f
        var totalDy = 0f
        var dragging = false
        var rejected = false

        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id }
            if (change == null) {
                if (dragging) onDragCancel()
                break
            }
            if (!change.pressed) {
                if (dragging) onDragEnd()
                break
            }
            if (!dragging && !rejected && change.isConsumed) {
                // A parent scroll/drawer recognizer already owns this gesture.
                rejected = true
                continue
            }

            val dx = change.position.x - change.previousPosition.x
            val dy = change.position.y - change.previousPosition.y
            totalDx += dx
            totalDy += dy

            if (!dragging && !rejected &&
                maxOf(abs(totalDx), abs(totalDy)) >= touchSlopPx
            ) {
                val horizontal = abs(totalDx) >= abs(totalDy) * 1.25f
                if (!horizontal || (allowRightSwipeOnly && totalDx < 0f)) {
                    rejected = true
                } else {
                    dragging = true
                    onDragStart()
                }
            }
            if (dragging) {
                change.consume()
                onHorizontalDrag(change, dx)
            }
        }
    }
}

private fun Modifier.toshiakiDrawerAnimatedHeight(
    collapseFraction: Float
): Modifier = this.then(
    Modifier.layout { measurable, constraints ->
        // The row's own height of this pass: a row that is not collapsing keeps its measured height.
        val placeable = measurable.measure(constraints)
        val targetHeight = (placeable.height * collapseFraction).roundToInt().coerceIn(0, placeable.height)
        layout(placeable.width, targetHeight) {
            placeable.placeRelative(0, 0)
        }
    }
)
