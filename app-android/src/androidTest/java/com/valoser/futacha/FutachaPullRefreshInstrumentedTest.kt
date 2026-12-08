@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package com.valoser.futacha

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.ui.board.FutachaPullRefreshBox
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.junit.Assert.assertTrue

/**
 * ふたちゃ's list refresh (owner 2026-12-09: standard components): Material 3's pull at the top, the same threshold for
 * the pull up at the bottom, and a touch that went sideways first never refreshes. A short list is at the top and the
 * bottom at once, so both edges are live.
 */
class FutachaPullRefreshInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val refreshes = AtomicInteger()

    private fun show(rows: Int = 3) {
        rule.setContent { MaterialTheme {
            val state = rememberLazyListState()
            FutachaPullRefreshBox(
                isRefreshing = false,
                onRefresh = { refreshes.incrementAndGet() },
                isAtBottom = { !state.canScrollForward }
            ) {
                LazyColumn(state = state, modifier = Modifier.testTag("list")) {
                    items(rows) { Text("row $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        rule.waitForIdle()
    }

    private fun drag(by: Offset) {
        rule.onNodeWithTag("list").performTouchInput {
            val start = center
            down(start)
            repeat(20) { moveBy(by / 20f, delayMillis = 20) }
            moveBy(Offset.Zero, delayMillis = 200)
            up()
        }
        rule.waitForIdle()
    }

    private fun dp(value: Float) = value * rule.activity.resources.displayMetrics.density

    @Test fun aLongPullDownAtTheTopRefreshes() {
        show()
        drag(Offset(0f, dp(260f)))
        rule.waitUntil(3_000) { refreshes.get() == 1 }
    }

    @Test fun aShortPullDoesNotRefreshAtEitherEdge() {
        show()
        // 56dp used to be enough; the threshold is now Material 3's (160dp of finger travel).
        drag(Offset(0f, dp(80f)))
        drag(Offset(0f, -dp(80f)))
        assertEquals(0, refreshes.get())
    }

    @Test fun aLongPullUpAtTheBottomRefreshes() {
        show()
        drag(Offset(0f, -dp(260f)))
        rule.waitUntil(3_000) { refreshes.get() == 1 }
    }

    @Test fun aTouchThatWentSidewaysFirstNeverRefreshes() {
        show()
        rule.onNodeWithTag("list").performTouchInput {
            down(center)
            // Sideways past the touch slop first, then a long way down and up.
            repeat(5) { moveBy(Offset(dp(8f), 0f), delayMillis = 20) }
            repeat(20) { moveBy(Offset(0f, dp(14f)), delayMillis = 20) }
            moveBy(Offset.Zero, delayMillis = 200)
            up()
        }
        rule.waitForIdle()
        rule.onNodeWithTag("list").performTouchInput {
            down(center)
            repeat(5) { moveBy(Offset(-dp(8f), 0f), delayMillis = 20) }
            repeat(20) { moveBy(Offset(0f, -dp(14f)), delayMillis = 20) }
            moveBy(Offset.Zero, delayMillis = 200)
            up()
        }
        rule.waitForIdle()
        assertEquals(0, refreshes.get())
    }

    private var refreshing by mutableStateOf(false)

    private fun showRefreshable() {
        rule.setContent { MaterialTheme {
            val state = rememberLazyListState()
            FutachaPullRefreshBox(
                isRefreshing = refreshing,
                onRefresh = { refreshes.incrementAndGet(); refreshing = true },
                isAtBottom = { !state.canScrollForward }
            ) {
                LazyColumn(state = state, modifier = Modifier.testTag("list")) {
                    items(3) { Text("row $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        rule.waitForIdle()
    }

    private fun rowTop(row: Int) = rule.onNodeWithText("row $row").getUnclippedBoundsInRoot().top.value

    /**
     * Owner 2026-12-09: the space that opened before is wanted back. The list follows the pull, a space opens above it
     * for the indicator, stays while the refresh runs, and closes after.
     */
    @Test fun aPullDownOpensASpaceThatStaysWhileRefreshingThenCloses() {
        showRefreshable()
        val rest = rowTop(0)
        rule.onNodeWithTag("list").performTouchInput {
            down(center)
            repeat(20) { moveBy(Offset(0f, dp(13f)), delayMillis = 20) }
        }
        rule.waitForIdle()
        assertTrue("held, the list has moved down with the pull", rowTop(0) - rest > 40f)
        rule.onNodeWithTag("list").performTouchInput { moveBy(Offset.Zero, delayMillis = 200); up() }
        rule.waitUntil(3_000) { refreshes.get() == 1 }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertTrue("refreshing, the space stays open", rowTop(0) - rest > 40f)
        refreshing = false
        rule.waitUntil(3_000) { kotlin.math.abs(rowTop(0) - rest) < 1f }
    }

    @Test fun aPullUpAtTheBottomOpensASpaceBelowTheList() {
        showRefreshable()
        val rest = rowTop(0)
        rule.onNodeWithTag("list").performTouchInput {
            down(center)
            repeat(20) { moveBy(Offset(0f, -dp(13f)), delayMillis = 20) }
        }
        rule.waitForIdle()
        assertTrue("held, the list has moved up with the pull", rest - rowTop(0) > 40f)
        rule.onNodeWithTag("list").performTouchInput { moveBy(Offset.Zero, delayMillis = 200); up() }
        rule.waitUntil(3_000) { refreshes.get() == 1 }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertTrue("refreshing, the space stays open", rest - rowTop(0) > 40f)
        refreshing = false
        rule.waitUntil(3_000) { kotlin.math.abs(rowTop(0) - rest) < 1f }
    }
}
