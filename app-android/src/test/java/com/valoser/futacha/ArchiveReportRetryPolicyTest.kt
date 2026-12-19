package com.valoser.futacha

import androidx.work.ExistingWorkPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class ArchiveReportRetryPolicyTest {
    @Test
    fun pendingRetryIsReplacedSoDelaysDoNotAddUp() {
        assertEquals(
            ExistingWorkPolicy.REPLACE,
            archiveReportRetryWorkPolicy(calledFromRetryWork = false, retryWorkRunning = WorkRunning.NotRunning)
        )
        // The retry work schedules its own next run as the only one.
        assertEquals(
            ExistingWorkPolicy.REPLACE,
            archiveReportRetryWorkPolicy(calledFromRetryWork = true, retryWorkRunning = WorkRunning.NotRunning)
        )
        assertEquals(
            ExistingWorkPolicy.REPLACE,
            archiveReportRetryWorkPolicy(calledFromRetryWork = true, retryWorkRunning = WorkRunning.Running)
        )
    }

    @Test
    fun aRetryRunningElsewhereIsNotCancelledMidBatch() {
        assertEquals(
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            archiveReportRetryWorkPolicy(calledFromRetryWork = false, retryWorkRunning = WorkRunning.Running)
        )
    }

    /** Not told whether a retry runs: it may be sending a batch, so it is followed, never replaced (cancelled). */
    @Test
    fun aRetryNotKnownToRunIsNotReplaced() {
        assertEquals(
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            archiveReportRetryWorkPolicy(calledFromRetryWork = false, retryWorkRunning = WorkRunning.Unknown)
        )
    }
}
