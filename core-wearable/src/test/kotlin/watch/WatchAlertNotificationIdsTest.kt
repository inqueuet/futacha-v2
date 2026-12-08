package com.valoser.futacha.shared.watch

import kotlin.test.Test
import kotlin.test.assertEquals

// Audit 72: two alerts in one second advanced the in-process counter, and a process made again in that second
// started from the epoch second again, reusing an id on screen.
class WatchAlertNotificationIdsTest {
    @Test fun anIdKeptAcrossARestartIsNotIssuedAgain() {
        val now = 1_800_000_000_000L
        val first = nextWatchAlertNotificationId(now, lastIssued = 0)
        val second = nextWatchAlertNotificationId(now, first)
        // The process restarts in the same second; the last issued id was kept.
        val afterRestart = nextWatchAlertNotificationId(now + 500L, second)
        assertEquals(listOf(first, first + 1, first + 2), listOf(first, second, afterRestart))
        // A later second starts from that second again.
        assertEquals((now / 1000L).toInt() + 10, nextWatchAlertNotificationId(now + 10_000L, afterRestart))
    }

    @Test fun theIdStaysPositiveAtTheEnds() {
        assertEquals(1, nextWatchAlertNotificationId(0L, 0))
        assertEquals(1, nextWatchAlertNotificationId(Long.MAX_VALUE, Int.MAX_VALUE))
        assertEquals(Int.MAX_VALUE, nextWatchAlertNotificationId(Long.MAX_VALUE, 5))
    }
}
