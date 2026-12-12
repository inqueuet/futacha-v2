package com.valoser.futacha

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** A mode switch's stops (and a watch message's waits) share one limit instead of each having its own. */
class WaitDeadlineTest {
    private var now = 1_000L

    @Test fun aSlowFirstStopLeavesTheSecondOnlyWhatIsLeft() = runBlocking {
        val given = mutableListOf<Long>()
        val unfinished = quiesceWithin(
            8_000L,
            listOf(
                // The refresh's cancellation takes its whole 5 s and is not done.
                "background refresh" to { left -> given += left; now += minOf(left, 5_000L); false },
                "watch sync" to { left -> given += left; now += left; false },
            ),
            nowMillis = { now },
        )
        assertEquals(listOf(8_000L, 3_000L), given)
        assertEquals(listOf("background refresh", "watch sync"), unfinished)
        // Before: 5 s and then another 5 s, 10 s in all; now never more than the one limit.
        assertEquals(1_000L + 8_000L, now)
    }

    @Test fun aStopWithNothingLeftIsStillAskedForAndTold() = runBlocking {
        val given = mutableListOf<Long>()
        val unfinished = quiesceWithin(
            2_000L,
            listOf(
                "background refresh" to { left -> given += left; now += 3_000L; true },
                // Still called, so it asks its work to stop; it is given no time to wait.
                "watch sync" to { left -> given += left; left > 0 },
            ),
            nowMillis = { now },
        )
        assertEquals(listOf(2_000L, 0L), given)
        assertEquals(listOf("watch sync"), unfinished)
    }

    @Test fun stopsThatEndInTimeAreNotTold() = runBlocking {
        val unfinished = quiesceWithin(8_000L, listOf("a" to { _ -> now += 10; true }, "b" to { _ -> true }), nowMillis = { now })
        assertEquals(emptyList<String>(), unfinished)
    }

    @Test fun theDeadlineNeverGoesBelowZero() {
        val deadline = WaitDeadline(500L) { now }
        now += 200
        assertEquals(300L, deadline.remainingMillis())
        now += 1_000
        assertEquals(0L, deadline.remainingMillis())
    }
}
