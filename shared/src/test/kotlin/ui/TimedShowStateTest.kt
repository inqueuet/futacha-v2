package com.valoser.futacha.shared.ui

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A value shown for a while: each set is a show of its own, also of the same value, and a timer ends only its own show.
 * A notice or a highlight shown again within the time kept the first show's timer and went early.
 */
@RunWith(RobolectricTestRunner::class)
class TimedShowStateTest {
    @get:Rule val compose = createComposeRule()

    @Test fun anEarlierShowsEndDoesNotEndALaterShowOfTheSameValue() {
        val state = TimedShowState<Int>()
        state.value = 7
        val first = state.shows
        state.value = 7
        state.endShow(first)
        assertEquals(7, state.value, "the second show of 7 is not the first")
        state.endShow(state.shows)
        assertNull(state.value)
    }

    /** Makes a change and lets it compose (a timer starts) before the clock goes on: the screen is drawn each frame. */
    private fun show(set: () -> Unit) {
        compose.runOnIdle(set)
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    /** Virtual time: the second show of the same text, 800 ms into the first, keeps its full 1000 ms. */
    @Test fun theSameTextShownAgainGetsItsFullTime() {
        compose.mainClock.autoAdvance = false
        val state = TimedShowState<String>()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            state.EndsAfter { 1_000 }
            BasicText(state.value.orEmpty())
        }}
        show { state.value = "保存しました" }
        compose.mainClock.advanceTimeBy(800)
        show { state.value = "保存しました" }
        compose.mainClock.advanceTimeBy(600)
        compose.runOnIdle { assertEquals("保存しました", state.value, "1400 ms after the first show, 600 ms into the second") }
        compose.mainClock.advanceTimeBy(600)
        compose.runOnIdle { assertNull(state.value) }
    }

    /** The time runs only while it may (a notice behind the lock, or behind an error), from the start each time. */
    @Test fun theTimeRunsOnlyWhileItMay() {
        compose.mainClock.autoAdvance = false
        val state = TimedShowState<String>()
        var running by mutableStateOf(false)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            state.EndsAfter(running = running) { 1_000 }
            BasicText(state.value.orEmpty())
        }}
        show { state.value = "通知" }
        compose.mainClock.advanceTimeBy(2_000)
        compose.runOnIdle { assertEquals("通知", state.value) }
        show { running = true }
        compose.mainClock.advanceTimeBy(1_200)
        compose.runOnIdle { assertNull(state.value) }
    }
}
