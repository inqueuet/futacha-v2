package com.valoser.futacha.shared.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Every hold is let go once, and a failing pause of the first one leaves nothing held. */
class AppVideoHoldsTest {
    @Test fun theFirstPausesAndTheLastResumesOnce() {
        val calls = mutableListOf<String>()
        val holds = AppVideoHolds(onFirst = { calls += "pause" }, onLast = { calls += "resume" })
        val a = holds.hold()
        val b = holds.hold()
        a.close(); a.close()
        assertEquals(1, holds.count)
        b.close(); b.close()
        assertEquals(0, holds.count)
        assertEquals(listOf("pause", "resume"), calls)
    }

    @Test fun aFailingPauseLeavesNothingHeldAndTheNextHoldPausesAgain() {
        var fail = true
        val calls = mutableListOf<String>()
        val holds = AppVideoHolds(onFirst = { calls += "pause"; if (fail) error("pause failed") }, onLast = { calls += "resume" })
        assertFailsWith<IllegalStateException> { holds.hold() }
        assertEquals(0, holds.count)
        fail = false
        val next = holds.hold()
        assertEquals(1, holds.count)
        next.close()
        assertEquals(listOf("pause", "pause", "resume"), calls)
    }

    @Test fun aFailingResumeStillLetsTheHoldGo() {
        val holds = AppVideoHolds(onFirst = {}, onLast = { error("resume failed") })
        val hold = holds.hold()
        assertFailsWith<IllegalStateException> { hold.close() }
        assertEquals(0, holds.count)
        hold.close()
        assertEquals(0, holds.count)
    }
}
