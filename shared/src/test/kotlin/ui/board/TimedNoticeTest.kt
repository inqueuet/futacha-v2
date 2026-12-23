package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Before
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Phase 14 7-5: the shared notice timer ([HideNoticeAfter]) hides as each mode's own copy did. The test clock is
 * stepped by hand; each change is composed (waitForIdle) before the clock moves on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TimedNoticeTest {
    @get:Rule val compose = createComposeRule()

    @Before fun manualClock() { compose.mainClock.autoAdvance = false }

    private fun change(block: () -> Unit) {
        compose.runOnIdle(block)
        compose.waitForIdle()
    }

    private fun advance(millis: Long) = compose.mainClock.advanceTimeBy(millis)

    @Test fun aNoticeHidesAfterItsTime() {
        var notice by mutableStateOf<String?>(null)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { HideNoticeAfter(notice, 2_000) { notice = null } }}
        change { notice = "a" }
        advance(1_900)
        assertEquals("a", notice)
        advance(200)
        assertNull(notice)
    }

    @Test fun theSameTextKeepsItsFirstTime() {
        // としあき(仮)・ふたばー風 key by the text: setting it again does not start the time again.
        var notice by mutableStateOf<String?>(null)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { HideNoticeAfter(notice, 2_000) { notice = null } }}
        change { notice = "a" }
        advance(1_000)
        change { notice = "a" }
        advance(1_100)
        assertNull(notice)
    }

    @Test fun aNewTextStartsTheTimeAgain() {
        var notice by mutableStateOf<String?>(null)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { HideNoticeAfter(notice, 2_000) { notice = null } }}
        change { notice = "a" }
        advance(1_000)
        change { notice = "b" }
        advance(1_900)
        assertEquals("b", notice)
        advance(200)
        assertNull(notice)
    }

    @Test fun aCountKeyStartsTheTimeAgainForTheSameText() {
        // ふたったー風 keys by how many times a notice was set (audit L7).
        var text by mutableStateOf<String?>(null)
        var serial by mutableIntStateOf(0)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { HideNoticeAfter(serial, 4_000, { text != null }) { text = null } }}
        change { text = "a"; serial++ }
        advance(3_000)
        change { text = "a"; serial++ }
        advance(3_900)
        assertEquals("a", text)
        advance(200)
        assertNull(text)
    }

    @Test fun aKeyThatIsNotShownIsNotHidden() {
        var list by mutableStateOf(listOf<String>())
        var hidden = 0
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { HideNoticeAfter(list, 1_000, { list.isNotEmpty() }) { hidden++; list = emptyList() } }}
        compose.waitForIdle()
        advance(2_000)
        assertEquals(0, hidden)
        change { list = listOf("1") }
        advance(1_100)
        assertEquals(1, hidden)
    }
}
