package com.valoser.futacha.shared.watch

import kotlin.test.Test
import kotlinx.coroutines.async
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

    /** An issuer on a fake disk: [keeps] says whether each write reaches it. */
    private class Disk(var keeps: (Int) -> Boolean = { true }) {
        var stored = 0
        val writes = mutableListOf<Int>()
        fun issuer(now: Long) = WatchAlertIds(read = { stored }, keep = { id -> writes += id; keeps(id).also { if (it) stored = id } }, nowMillis = { now })
    }

    /**
     * An id is given only once it is on disk: a failed write gives a failure and no id, so a process made again in the
     * same second (reading the earlier id) never issues an id already given.
     */
    @Test fun anIdThatCouldNotBeKeptIsNeverGiven() = kotlinx.coroutines.runBlocking {
        val now = 1_800_000_000_000L
        val disk = Disk()
        val issuer = disk.issuer(now)
        val first = issuer.issue().getOrThrow()
        disk.keeps = { false }
        val failed = issuer.issue()
        kotlin.test.assertIs<WatchAlertIdNotKept>(failed.exceptionOrNull())
        disk.keeps = { true }
        // The process is made again in the same second: it reads what the disk holds.
        val afterRestart = disk.issuer(now + 300L).issue().getOrThrow()
        val given = listOf(first, afterRestart)
        assertEquals(given.size, given.toSet().size)
        assertEquals(first, disk.stored - 1)
    }

    /** Many callers at once each get an id of their own, in the order the disk kept them. */
    @Test fun callersAtOnceGetIdsOfTheirOwn() = kotlinx.coroutines.runBlocking {
        val disk = Disk()
        val issuer = disk.issuer(1_800_000_000_000L)
        val ids = List(32) { async(kotlinx.coroutines.Dispatchers.Default) { issuer.issue().getOrThrow() } }.map { it.await() }
        assertEquals(32, ids.toSet().size)
        assertEquals(disk.writes, disk.writes.sorted())
        assertEquals(ids.max(), disk.stored)
    }
}
