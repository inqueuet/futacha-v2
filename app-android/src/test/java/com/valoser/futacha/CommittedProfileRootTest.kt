package com.valoser.futacha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** After a mode switch was saved, a failure to show the new mode is never treated as a switch that was undone. */
class CommittedProfileRootTest {
    private val calls = mutableListOf<String>()
    private var unshown: Throwable? = null

    private fun root(frontFails: Throwable? = null, scheduleFails: Throwable? = null) = CommittedProfileRoot(
        relaunchFromFront = { link -> calls += "front:$link"; frontFails?.let { throw it } },
        scheduleRelaunch = { link -> calls += "schedule:$link"; scheduleFails?.let { throw it } },
        finish = { calls += "finish" },
        onUnshown = { unshown = it },
    )

    @Test fun theFrontActivityStartsTheNewModeAndFinishes() {
        root().show(fromFront = true, "https://may.2chan.net/b/res/1.htm")
        assertEquals(listOf("front:https://may.2chan.net/b/res/1.htm", "finish"), calls)
        assertNull(unshown)
    }

    @Test fun aFrontStartThatFailsFallsBackToTheRelaunchThatWaits() {
        root(frontFails = SecurityException("refused")).show(fromFront = true, null)
        assertEquals(listOf("front:null", "schedule:null", "finish"), calls)
        assertNull(unshown)
    }

    @Test fun whenNeitherWayStartsItTheUserIsToldToStartTheAppAgainAndTheActivityStays() {
        val front = IllegalStateException("front refused")
        val schedule = IllegalStateException("schedule refused")
        root(frontFails = front, scheduleFails = schedule).show(fromFront = true, "link")
        assertEquals(listOf("front:link", "schedule:link"), calls)
        assertSame(front, unshown)
        assertEquals(listOf<Throwable>(schedule), front.suppressed.toList())
        // The notice for this case says to start again (saved), not "kept the current mode" (undone).
        assertEquals("アプリを再起動してください。\n\nfront refused", com.valoser.futacha.shared.mode.modeSwitchFailureMessage(front, rolledBack = false))
    }

    @Test fun aRelaunchThatWaitsAndFailsIsToldOnce() {
        val schedule = IllegalStateException("refused")
        root(scheduleFails = schedule).show(fromFront = false, null)
        assertEquals(listOf("schedule:null"), calls)
        assertSame(schedule, unshown)
        assertEquals(0, schedule.suppressed.size)
    }
}
