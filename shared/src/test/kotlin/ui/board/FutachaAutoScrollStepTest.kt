package com.valoser.futacha.shared.ui.board

import kotlin.test.Test
import kotlin.test.assertEquals
import com.valoser.futacha.shared.ui.board.thread.futachaAutoScrollStep
import com.valoser.futacha.shared.ui.board.thread.futachaAutoScrollHeld
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ふたちゃ's auto-scroll moves a little every frame at the setting's speed (owner 2026-12-09: standard components). */
class FutachaAutoScrollStepTest {
    @Test fun aFrameMovesItsShareOfTheSettingsStep() {
        // 10px every 50ms: a 16ms frame moves 3.2px, so 50ms of frames still moves 10px.
        assertEquals(3.2f, futachaAutoScrollStep(10f, 50L, 16f), 0.001f)
        assertEquals(10f, futachaAutoScrollStep(10f, 50L, 50f), 0.001f)
    }

    /** A dialog over the screen (the media viewer) holds the scroll and its reload, as a touch does. */
    @Test fun aCoveredScreenHoldsTheScroll() {
        assertFalse(futachaAutoScrollHeld(nowMillis = 10_000, touchedAtMillis = 0, scrolling = false, screenInFront = true))
        assertTrue(futachaAutoScrollHeld(nowMillis = 10_000, touchedAtMillis = 0, scrolling = false, screenInFront = false))
        assertTrue(futachaAutoScrollHeld(nowMillis = 10_000, touchedAtMillis = 6_000, scrolling = false, screenInFront = true))
        assertTrue(futachaAutoScrollHeld(nowMillis = 10_000, touchedAtMillis = 0, scrolling = true, screenInFront = true))
    }

    @Test fun theFirstFrameAndALongStallDoNotJump() {
        assertEquals(0f, futachaAutoScrollStep(10f, 50L, 0f))
        // A frame after a 2 s stall counts as 100ms at most.
        assertEquals(20f, futachaAutoScrollStep(10f, 50L, 2_000f), 0.001f)
        assertEquals(0f, futachaAutoScrollStep(10f, 0L, 16f))
    }
}
