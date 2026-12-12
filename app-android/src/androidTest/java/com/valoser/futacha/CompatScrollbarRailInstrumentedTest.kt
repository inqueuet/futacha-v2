@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
package com.valoser.futacha

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiScrollIndicator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.*
import org.junit.Assert.*

class CompatScrollbarRailInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val state = LazyListState()
    private lateinit var scope: CoroutineScope
    @Before fun start() {
        com.valoser.futacha.shared.ui.initializeFutachaPointerDispatch()
        rule.setContent {
            scope = rememberCoroutineScope()
            MaterialTheme { Box(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize().testTag("rail-body"), state = state) {
                    items((0 until 200).toList()) { Text("row-$it", Modifier.fillMaxWidth().height(60.dp)) }
                }
                ToshiakiScrollIndicator(true, state)
            } }
        }
        rule.waitForIdle()
    }
    @After fun cleanup() { rule.runOnUiThread { rule.activity.setContent {} } }

    /** A slow drag of the list that stops before lifting (no fling): the bar shows and stays grabbable for a while. */
    private fun showTheBarByAShortScroll() {
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("rail-body").performTouchInput {
            down(Offset(center.x, height * .6f))
            repeat(10) { advanceEventTime(50); moveBy(Offset(0f, -8f)) }
            advanceEventTime(300)
            up()
        }
        rule.mainClock.advanceTimeBy(100)
    }

    @Test fun touchAnywhereOnTheRailJumpsAndCanContinueDragging() {
        showTheBarByAShortScroll()
        rule.onNodeWithTag("compat-scroll-indicator-drag").performTouchInput {
            down(Offset(center.x, height * .75f))
            advanceEventTime(40)
            moveTo(Offset(center.x, height * .25f))
            advanceEventTime(40)
            up()
        }
        rule.mainClock.advanceTimeBy(100)
        assertTrue("rail drag should end near a quarter: ${state.firstVisibleItemIndex}", state.firstVisibleItemIndex in 45..55)
        rule.onNodeWithTag("compat-scroll-indicator-drag").performTouchInput { click(Offset(center.x, height * .70f)) }
        rule.mainClock.advanceTimeBy(100)
        assertTrue(state.firstVisibleItemIndex in 135..145)
    }

    @Test fun whileTheBarIsHiddenATouchAtTheRightEdgeDoesNotJump() {
        // audit2 S11-01: the rail was always there, so any touch at the right edge jumped the list.
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(2_000)
        rule.onNodeWithTag("compat-scroll-indicator-drag").assertDoesNotExist()
        val edge = with(rule.density) { 6.dp.toPx() }
        rule.onNodeWithTag("rail-body").performTouchInput { click(Offset(width - edge, height * .75f)) }
        rule.mainClock.advanceTimeBy(100)
        assertEquals(0, state.firstVisibleItemIndex)
        // Shown by a scroll, it can be grabbed; once it has faded it is gone again.
        showTheBarByAShortScroll()
        rule.onNodeWithTag("compat-scroll-indicator-drag").assertExists()
        rule.mainClock.advanceTimeBy(2_000)
        rule.onNodeWithTag("compat-scroll-indicator-drag").assertDoesNotExist()
    }

    @Test fun aNormalDragNearTheRightEdgeDoesNotBecomeAnAbsoluteJump() {
        rule.runOnUiThread { scope.launch { state.scrollToItem(40) } }
        rule.waitForIdle()
        val railWidth = with(rule.density) { 12.dp.toPx() }
        rule.onNodeWithTag("rail-body").performTouchInput {
            val x = width - railWidth * 1.7f
            swipe(Offset(x, height * .65f), Offset(x, height * .55f), durationMillis = 500)
        }
        rule.waitForIdle()
        assertTrue("a short normal drag jumped to ${state.firstVisibleItemIndex}", state.firstVisibleItemIndex in 40..55)
    }
}
