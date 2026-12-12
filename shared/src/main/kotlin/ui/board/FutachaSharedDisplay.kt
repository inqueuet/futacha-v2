package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.staticCompositionLocalOf
import coil3.ImageLoader
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.lazy.LazyListState
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.ui.toshiaki.*

internal val LocalFutachaScrollRefreshEnabled = staticCompositionLocalOf { true }
internal val LocalFutachaPostTap = compositionLocalOf<(() -> Unit)?> { null }
internal val LocalFutachaTabStrip = compositionLocalOf<(@Composable () -> Unit)?> { null }

@Composable
internal fun FutachaBottomBar(content: @Composable () -> Unit) {
    val strip = LocalFutachaTabStrip.current
    val overlay = LocalFutachaSharedFeatures.current?.value("design", "designTabSelectorLocation") == "over"
    Column(verticalArrangement = Arrangement.spacedBy(if (overlay && strip != null) (-12).dp else 0.dp)) {
        strip?.invoke()
        content()
    }
}

internal fun FutachaSharedFeatures.intValue(path: String, key: String, range: IntRange): Int? =
    value(path, key)?.filter(Char::isDigit)?.toIntOrNull()?.coerceIn(range)

/**
 * タッチでスクロール (controlTouchScroll): a short tap in the upper or lower part of the list scrolls it by 82% of its
 * height. Owner 2026-12-09 (standard components): a tap on a post comes through the post's own tap
 * ([LocalFutachaTouchScrollTap], read by the post card and its body text, which take every tap that is not on a link
 * or button); [modifier] only notes where the touch went down and keeps the taps on the gaps between posts.
 */
internal class FutachaTouchScroll(
    private val listState: LazyListState,
    private val scope: kotlinx.coroutines.CoroutineScope
) {
    private var lastDownY = Float.NaN
    private var listHeight = 0

    /** Scrolls for the tap that just ended (the post's tap): by where its touch went down. */
    fun onPostTap() {
        scrollFor(lastDownY)
    }

    private fun scrollFor(downY: Float) {
        if (downY.isNaN() || listHeight <= 0) return
        val direction = when (toshiakiTouchScrollAction(downY, listHeight.toFloat())) {
            ToshiakiTouchScrollAction.PAGE_UP -> -1
            ToshiakiTouchScrollAction.PAGE_DOWN -> 1
            ToshiakiTouchScrollAction.NONE -> 0
        }
        if (direction != 0) scope.launch { listState.scrollBy(direction * listHeight * 0.82f) }
    }

    val modifier: Modifier = Modifier.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            lastDownY = down.position.y
            listHeight = size.height
            var moved = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Final)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                if (!change.pressed) {
                    // Nothing took this tap: it fell between posts.
                    if (!moved && !change.isConsumed &&
                        change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis
                    ) {
                        scrollFor(down.position.y)
                    }
                    break
                }
            }
        }
    }
}

/** Null unless タッチでスクロール is ON. */
@Composable
internal fun rememberFutachaTouchScroll(listState: LazyListState): FutachaTouchScroll? {
    if (LocalFutachaSharedFeatures.current?.value("control", "controlTouchScroll") != "ON") return null
    val scope = rememberCoroutineScope()
    return remember(listState, scope) { FutachaTouchScroll(listState, scope) }
}

/** The post's tap when タッチでスクロール is ON (see [FutachaTouchScroll]). */
internal val LocalFutachaTouchScrollTap = compositionLocalOf<(() -> Unit)?> { null }

/** Lets other packages read a shared catalog column count (audit 2026-11-17 L11). */
internal object FutachaSharedDisplayAccess {
    fun FutachaSharedFeatures.columns(key: String): Int? = intValue("catalog", key, 2..12)
}
