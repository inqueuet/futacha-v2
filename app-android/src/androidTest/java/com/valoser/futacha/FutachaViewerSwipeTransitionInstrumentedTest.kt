@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package com.valoser.futacha

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.ui.board.thread.ThreadMediaPreviewPager
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * ふたちゃ's viewer: the page follows the finger and slides like としあき(仮)'s, and the arrow buttons are gone. Since the
 * owner report 2026-12-09 the viewer is a HorizontalPager: attachment 0 is red, its next (1) green, its previous (2) blue.
 */
class FutachaViewerSwipeTransitionInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val next = AtomicInteger()
    private val previous = AtomicInteger()

    private fun show(total: Int = 3) {
        rule.setContent { MaterialTheme {
            ThreadMediaPreviewPager(
                pageCount = total,
                currentIndex = 0,
                onDismiss = {},
                onNavigateNext = { next.incrementAndGet() },
                onNavigatePrevious = { previous.incrementAndGet() }
            ) { page, _, _, _ ->
                val colour = when (page.index) { 0 -> Color.Red; 1 -> Color.Green; else -> Color.Blue }
                Box(Modifier.fillMaxSize().background(colour))
            }
        } }
        rule.waitForIdle()
    }

    private fun screenshot(name: String) {
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        val dir = File(rule.activity.getExternalFilesDir(null), "viewer-swipe").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Real MotionEvents with real pauses, as a finger sends them (Compose's injected blocks are not used here). */
    private fun motion(action: Int, downTime: Long, x: Float, y: Float) {
        val event = android.view.MotionEvent.obtain(downTime, android.os.SystemClock.uptimeMillis(), action, x, y, 0)
        event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
        InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(event, true)
        event.recycle()
    }

    @Test fun thePageFollowsTheFingerThenSlidesToTheNextAttachment() {
        show()
        val display = rule.activity.resources.displayMetrics
        val w = display.widthPixels.toFloat()
        val y = display.heightPixels / 2f
        val downTime = android.os.SystemClock.uptimeMillis()
        motion(android.view.MotionEvent.ACTION_DOWN, downTime, w * 0.7f, y)
        // 60% of the width: since the pager's own fling (owner 2026-12-09: standard components) a slow drag turns the page
        // once past half of it (the finger is held still below, so the release has no speed).
        for (i in 1..10) { Thread.sleep(16); motion(android.view.MotionEvent.ACTION_MOVE, downTime, w * 0.7f - w * 0.06f * i, y) }
        Thread.sleep(400)
        rule.waitForIdle()
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val mid = shot.getPixel((w * 0.8f).toInt(), shot.height / 2)
        assertTrue("While the finger is down, the next attachment slides in from the right (pixel ${Integer.toHexString(mid)})",
            android.graphics.Color.green(mid) > 100 && android.graphics.Color.red(mid) < 60)
        val left = shot.getPixel((w * 0.2f).toInt(), shot.height / 2)
        assertTrue("…and the current page follows the finger (pixel ${Integer.toHexString(left)})",
            android.graphics.Color.red(left) > 200 && android.graphics.Color.green(left) < 60)
        assertEquals("Nothing turns while the finger is down", 0, next.get())
        screenshot("during-swipe")
        motion(android.view.MotionEvent.ACTION_UP, downTime, w * 0.1f, y)
        rule.waitUntil(3000) { next.get() == 1 }
        rule.waitForIdle()
        assertEquals("Releasing past the threshold turns to the next attachment once", 1, next.get())
        assertEquals(0, previous.get())
        rule.onNodeWithTag("futacha-media-preview-next-page", useUnmergedTree = true).assertDoesNotExist()
        // The slide may still be settling when the turn is reported (12-4: one shard run on the x86_64 emulator); look
        // again for up to 3 s. Since the pager (owner report 2026-12-09) the page that slid in is the shown page, so the
        // centred page is the next attachment (green), and it fills the screen from 20% to 80% of its width.
        fun centred(): Pair<Boolean, Int> {
            val after = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            val y = after.height / 2
            val pixels = listOf(after.getPixel(after.width / 2, y), after.getPixel((w * 0.2f).toInt(), y),
                after.getPixel((w * 0.8f).toInt(), y))
            fun green(pixel: Int) = android.graphics.Color.green(pixel) > 100 && android.graphics.Color.red(pixel) < 60
            return pixels.all(::green) to (pixels.firstOrNull { !green(it) } ?: pixels.first())
        }
        val settleDeadline = android.os.SystemClock.uptimeMillis() + 3_000
        var seen = centred()
        while (!seen.first && android.os.SystemClock.uptimeMillis() < settleDeadline) {
            Thread.sleep(100)
            seen = centred()
        }
        assertTrue("The page is centred again after the slide (pixel ${Integer.toHexString(seen.second)})", seen.first)
        screenshot("after-swipe")
    }

    @Test fun aShortSlowDragSpringsBack() {
        show()
        val page = rule.onNodeWithTag("futacha-media-preview-page", useUnmergedTree = true)
        // Since the pager's own fling (owner 2026-12-09: standard components) a quick flick turns the page, so the drag
        // here is short and slow: 60px right in 6 steps of 100ms, then held still before the release.
        page.performTouchInput {
            down(center)
            repeat(6) { moveBy(Offset(10f, 0f), delayMillis = 100) }
            moveBy(Offset.Zero, delayMillis = 300)
            up()
        }
        rule.waitForIdle()
        assertEquals(0, next.get() + previous.get())
        rule.onNodeWithTag("futacha-media-preview-previous-page", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun aQuickSwipeAlsoTurnsBack() {
        show()
        rule.onNodeWithTag("futacha-media-preview-page", useUnmergedTree = true).performTouchInput { swipeRight() }
        rule.waitUntil(3000) { previous.get() == 1 }
        assertEquals(0, next.get())
    }

    @Test fun aSingleAttachmentNeverTurns() {
        show(total = 1)
        rule.onNodeWithTag("futacha-media-preview-page", useUnmergedTree = true).performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertEquals("One attachment: no page turn", 0, next.get() + previous.get())
    }

    @Test fun theArrowsAreGoneAndTalkBackStillTurnsPages() {
        show()
        rule.onAllNodesWithContentDescription("次の添付へ移動", useUnmergedTree = true).assertCountEquals(0)
        rule.onAllNodesWithContentDescription("前の添付へ移動", useUnmergedTree = true).assertCountEquals(0)
        val root = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions), useUnmergedTree = true)
        val actions = root.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("前の添付へ移動", "次の添付へ移動"), actions.map { it.label })
        rule.runOnUiThread { actions[1].action() }
        rule.waitForIdle()
        assertEquals(1, next.get())
        rule.runOnUiThread { actions[0].action() }
        rule.waitForIdle()
        assertEquals(1, previous.get())
        // The invisible edge taps stay.
        rule.onNodeWithTag("futacha-media-preview-edge-next", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals(2, next.get())
    }
}
