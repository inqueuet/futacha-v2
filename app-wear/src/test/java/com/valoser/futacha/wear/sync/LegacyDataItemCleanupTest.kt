package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WATCH_COMMAND_PATH
import com.valoser.futacha.shared.watch.WATCH_REQUEST_SNAPSHOT_PATH
import org.junit.Assert.assertEquals
import org.junit.Test

class LegacyDataItemCleanupTest {
    @Test
    fun onlyTheWatchsOwnQueuedRequestsAreDeleted() {
        // Never the receipt: the phone still reads the snapshot ack DataItem.
        assertEquals(setOf(WATCH_COMMAND_PATH, WATCH_REQUEST_SNAPSHOT_PATH), LEGACY_WATCH_DATA_ITEM_PATHS.toSet())
    }

    // Audit 81: the migration flag was read on the main thread before the watch drew its first frame.
    @Test
    fun theDoneFlagIsReadOffTheMainThread() {
        val runOnce = java.io.File("src/main/java/com/valoser/futacha/wear/sync/LegacyDataItemCleanup.kt").readText()
            .substringAfter("fun runOnce(")
        val thread = runOnce.indexOf("single.run {")
        org.junit.Assert.assertTrue(thread >= 0)
        // Opened through WatchPreferences, which also refuses the main thread at run time (2026-12-15).
        org.junit.Assert.assertTrue(runOnce.indexOf("WatchPreferences.open(") > thread)
    }

    // Audit 82: an Activity re-created while the deletes waited started a second thread doing the same deletes.
    @Test
    fun aRunStillGoingIsSharedAndTheNextOneStartsAfterIt() {
        val started = mutableListOf<Runnable>()
        val single = SingleBackgroundRun { started += it }
        var runs = 0
        org.junit.Assert.assertTrue(single.run { runs++ })
        org.junit.Assert.assertFalse(single.run { runs++ })
        assertEquals(1, started.size)
        started[0].run()
        assertEquals(1, runs)
        // A failed run ends too: the next call retries.
        org.junit.Assert.assertTrue(single.run { error("offline") })
        runCatching { started[1].run() }
        org.junit.Assert.assertTrue(single.run { runs++ })
        assertEquals(3, started.size)
    }
}
