package com.valoser.futacha.shared.ui.board

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * The finger travel a pull must reach before it refreshes: twice Material 3's positional threshold (80dp), because
 * PullToRefreshBox moves its indicator half as far as the finger. Both edges use it.
 */
internal fun futachaPullRefreshTriggerPx(positionalThresholdPx: Float): Float = positionalThresholdPx * 2f

/** Which way a touch went once it passed the touch slop; null while it has not. */
internal fun futachaPullRefreshAxisIsHorizontal(dx: Float, dy: Float, slopPx: Float): Boolean? =
    if (abs(dx) <= slopPx && abs(dy) <= slopPx) null else abs(dx) > abs(dy)

/**
 * ふたちゃ's list refresh (owner 2026-12-09: standard components). Pulling down at the top is Material 3's
 * PullToRefreshBox with its own indicator and threshold. Pulling up at the bottom (ふたば-style reload) has no Material
 * component, so it stays here, with the same threshold and the same indicator turned upside down at the bottom.
 *
 * Both have an axis lock, as ふたばー風/としあき(仮)'s list does (CompatibilityCatalogScroll: "Without an axis lock, the
 * vertical component of a diagonal pager/read gesture can reach the list edge and refresh the board"): a touch that
 * went sideways first never refreshes. Off with スクロール更新 = OFF ([LocalFutachaScrollRefreshEnabled]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FutachaPullRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    isAtBottom: () -> Boolean,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    if (!LocalFutachaScrollRefreshEnabled.current) {
        Box(modifier) { content() }
        return
    }
    val latestOnRefresh by rememberUpdatedState(onRefresh)
    val latestIsAtBottom by rememberUpdatedState(isAtBottom)
    val latestIsRefreshing by rememberUpdatedState(isRefreshing)
    val density = LocalDensity.current
    val positionalThresholdPx = with(density) { PullToRefreshDefaults.PositionalThreshold.toPx() }
    val triggerPx = futachaPullRefreshTriggerPx(positionalThresholdPx)
    val topState = rememberPullToRefreshState()
    val bottomState = rememberPullToRefreshState()
    val scope = rememberCoroutineScope()
    var refreshFromBottom by remember { mutableStateOf(false) }
    val gesture = remember { FutachaPullRefreshGesture() }

    fun showBottomPull() {
        val fraction = gesture.bottomDrag / triggerPx
        scope.launch { bottomState.snapTo(fraction) }
    }

    fun finishBottomPull(released: Boolean) {
        val refresh = released && !latestIsRefreshing && gesture.bottomDrag >= triggerPx
        gesture.bottomDrag = 0f
        if (refresh) {
            refreshFromBottom = true
            latestOnRefresh()
        } else if (!(latestIsRefreshing && refreshFromBottom)) {
            scope.launch { bottomState.animateToHidden() }
        }
    }

    LaunchedEffect(isRefreshing, refreshFromBottom) {
        if (isRefreshing && refreshFromBottom) {
            bottomState.animateToThreshold()
        } else if (!isRefreshing) {
            refreshFromBottom = false
            bottomState.animateToHidden()
        }
    }

    val connection = remember(triggerPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // Moving back down while pulling up at the bottom takes back the pull first.
                if (source != NestedScrollSource.UserInput || gesture.bottomDrag <= 0f || available.y <= 0f) {
                    return Offset.Zero
                }
                val taken = minOf(available.y, gesture.bottomDrag)
                gesture.bottomDrag -= taken
                showBottomPull()
                return Offset(0f, taken)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y == 0f) return Offset.Zero
                // A touch that went sideways first: nothing above (the top pull) sees what the list left.
                if (gesture.horizontal) return Offset(0f, available.y)
                if (available.y < 0f && !latestIsRefreshing && latestIsAtBottom()) {
                    gesture.bottomDrag += -available.y
                    showBottomPull()
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }
        }
    }

    PullToRefreshBox(
        isRefreshing = isRefreshing && !refreshFromBottom,
        onRefresh = { if (!latestIsRefreshing) latestOnRefresh() },
        modifier = modifier,
        state = topState
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        gesture.horizontal = false
                        var decided = false
                        var released = false
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!decided) {
                                val delta = change.position - down.position
                                futachaPullRefreshAxisIsHorizontal(delta.x, delta.y, viewConfiguration.touchSlop)?.let {
                                    gesture.horizontal = it
                                    decided = true
                                }
                            }
                            if (!change.pressed) {
                                released = true
                                break
                            }
                        }
                        finishBottomPull(released)
                    }
                }
                .nestedScroll(connection)
        ) {
            content()
            PullToRefreshDefaults.Indicator(
                state = bottomState,
                isRefreshing = isRefreshing && refreshFromBottom,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .testTag("futacha-bottom-pull-refresh")
                    .graphicsLayer { rotationZ = 180f }
            )
        }
    }
}

private class FutachaPullRefreshGesture {
    var horizontal = false
    var bottomDrag = 0f
}
