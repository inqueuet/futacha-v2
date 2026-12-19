package com.valoser.futacha

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// Audit 12: with the phone clock set back, a newer snapshot's ACK was dropped because its generatedAtMillis was not
// later than the last acknowledged one.
class WatchSnapshotAckOrderTest {
    @Test fun aSnapshotSentLaterIsTakenWhateverTheClockSaid() {
        val order = WatchSnapshotAckOrder()
        val before = order.next() // generated at 10:00
        val afterClockSetBack = order.next() // generated at 09:00, sent later
        assertTrue(order.acknowledge(before))
        assertTrue(order.acknowledge(afterClockSetBack))
    }

    @Test fun anOlderAckArrivingLateDoesNotRollBackTheCounts() {
        val order = WatchSnapshotAckOrder()
        val first = order.next()
        val second = order.next()
        assertTrue(order.acknowledge(second))
        assertFalse(order.acknowledge(first))
        assertFalse(order.acknowledge(second))
    }

    @Test fun theManagerComparesBySendOrderNotByTheClock() {
        val source = listOf("src/main/java/com/valoser/futacha/WatchSyncManager.kt", "app-android/src/main/java/com/valoser/futacha/WatchSyncManager.kt")
            .map(::File).first { it.isFile }.readText()
        val complete = source.substring(source.indexOf("private suspend fun completeSnapshotAck("))
            .substringBefore("\n    }\n")
        assertTrue(complete.contains("snapshotAckOrder.acknowledge(sequence)"))
        assertFalse(complete.contains("generatedAtMillis"))
    }

    /**
     * The counts kept after an ACK are the shared part's (keepCountsOfAbsentThreads, tested in WatchKeptCountsTest): a
     * thread the snapshot left out keeps its count. Kept only for the snapshot's threads, one left out came back with
     * all its replies counted as old.
     */
    @Test fun anAckKeepsTheCountsOfThreadsTheSnapshotLeftOut() {
        val source = listOf("src/main/java/com/valoser/futacha/WatchSyncManager.kt", "app-android/src/main/java/com/valoser/futacha/WatchSyncManager.kt")
            .map(::File).first { it.isFile }.readText()
        val complete = source.substring(source.indexOf("private suspend fun completeSnapshotAck("))
            .substringBefore("\n    }\n")
        assertTrue(complete.contains("keepCountsOfAbsentThreads("))
        assertFalse(complete.contains("retainAll"))
    }
}
