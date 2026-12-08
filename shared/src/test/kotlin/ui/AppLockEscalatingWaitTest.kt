package com.valoser.futacha.shared.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Audit 2026-12-08 S15-02: the start lock's cool-down grows while wrong passwords go on. */
class AppLockEscalatingWaitTest {
    private fun failUntilWait(tracker: AppLockAttemptTracker): Long {
        repeat(APP_LOCK_MAX_FAILURES_BEFORE_WAIT - 1) { assertFalse(tracker.recordFailure()) }
        assertTrue(tracker.recordFailure())
        return tracker.remainingMillis()
    }

    @Test
    fun theWaitGrowsFrom15SecondsTo15Minutes() {
        var monotonic = 0L
        val tracker = AppLockAttemptTracker({ monotonic })
        val waits = mutableListOf<Long>()
        repeat(5) {
            val wait = failUntilWait(tracker)
            waits += wait
            monotonic += wait
            assertFalse(tracker.isLockedOut())
        }
        assertEquals(listOf(15_000L, 60_000L, 300_000L, 900_000L, 900_000L), waits)
        assertEquals(25, tracker.failedAttempts)
    }

    @Test
    fun aCorrectPasswordStartsOverFromTheShortWait() {
        var monotonic = 0L
        val tracker = AppLockAttemptTracker({ monotonic })
        monotonic += failUntilWait(tracker)
        tracker.recordSuccess()
        assertEquals(15_000L, failUntilWait(tracker))
    }

    @Test
    fun aRestartKeepsTheGrownWait() {
        var monotonic = 0L
        val first = AppLockAttemptTracker({ monotonic })
        monotonic += failUntilWait(first)
        monotonic += failUntilWait(first)
        val third = failUntilWait(first)
        assertEquals(300_000L, third)
        val stored = decodeAppLockAttemptState(encodeAppLockAttemptState(first.snapshot()))
        assertEquals(AppLockAttemptState(15, 300_000L), stored)

        val second = AppLockAttemptTracker({ 7L })
        second.restoreOnce(stored)
        assertEquals(300_000L, second.remainingMillis())
        assertEquals(15, second.failedAttempts)
    }

    @Test
    fun pastTheCountedMaximumAWaitStillComesEveryFiveFailures() {
        var monotonic = 0L
        val tracker = AppLockAttemptTracker({ monotonic })
        tracker.restoreOnce(AppLockAttemptState(failedAttempts = APP_LOCK_MAX_COUNTED_FAILURES))
        repeat(3) { monotonic += failUntilWait(tracker) }
        assertTrue(tracker.failedAttempts <= APP_LOCK_MAX_COUNTED_FAILURES)
    }
}
