package com.valoser.futacha.shared.watch

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Snapshots of two phone processes: the phone's clock was set back and the app started again, so every new snapshot is
 * dated before the stored one. Both carry the phone's place with no clock (the boot count and the process's start), and
 * the later process's snapshot is taken whatever the clocks say, on a watch that learned the phone clock and on one that
 * did not. The order only takes: with none on either side (an older phone, or a snapshot stored by an older watch) the
 * clock decides as before, and a lower place (a watch moved to another phone) falls back to the clock instead of being
 * refused for good.
 *
 * Before, only generatedAtMillis decided across processes, and the new snapshots were refused until the clock caught up.
 */
class WatchSnapshotProcessOrderTest {
    private val now = 1_700_000_000_000L

    private fun snapshot(generatedAt: Long, sessionOrder: Long, sessionId: Long, sequence: Long) =
        WatchSnapshot(generatedAt, emptyList(), emptyList(), emptyList(), 0, 0, sessionId = sessionId, sequence = sequence, sessionOrder = sessionOrder)

    private val stored = snapshot(now - 1_000L, sessionOrder = 500L, sessionId = 11L, sequence = 40L)

    @Test fun aLaterProcessIsTakenWhateverTheClock() {
        for (calibrated in listOf(true, false)) for (back in listOf(60_000L, 10 * 60_000L, 3_600_000L)) {
            val incoming = snapshot(now - back, sessionOrder = 600L, sessionId = 22L, sequence = 1L)
            assertTrue(shouldAcceptWatchSnapshot(stored, incoming, now, tolerateIncomingClockSkew = !calibrated), "calibrated=$calibrated, $back ms back")
        }
    }

    @Test fun theFutureCheckStillApplies() {
        val farAhead = snapshot(now + 60 * 60_000L, sessionOrder = 600L, sessionId = 22L, sequence = 1L)
        assertFalse(shouldAcceptWatchSnapshot(stored, farAhead, now, tolerateIncomingClockSkew = false))
    }

    @Test fun withNoOrderOrALowerOneTheClockDecides() {
        val olderPhone = snapshot(now - 60_000L, sessionOrder = 0L, sessionId = 0L, sequence = 0L)
        assertFalse(shouldAcceptWatchSnapshot(stored, olderPhone, now, tolerateIncomingClockSkew = false))
        val storedByAnOlderWatch = stored.copy(sessionOrder = 0L)
        assertFalse(shouldAcceptWatchSnapshot(storedByAnOlderWatch, snapshot(now - 60_000L, 600L, 22L, 1L), now, tolerateIncomingClockSkew = false))
        // Another phone with a lower boot count: not refused for good, the clock takes a newer one.
        assertTrue(shouldAcceptWatchSnapshot(stored, snapshot(now, sessionOrder = 3L, sessionId = 33L, sequence = 1L), now, tolerateIncomingClockSkew = false))
        assertFalse(shouldAcceptWatchSnapshot(stored, snapshot(now - 60_000L, sessionOrder = 3L, sessionId = 33L, sequence = 1L), now, tolerateIncomingClockSkew = false))
    }
}
