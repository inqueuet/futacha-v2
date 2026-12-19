package com.valoser.futacha

import androidx.work.ListenableWorker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ArchiveReportRetryLimitTest {
    @Test fun retriesStopAfterTheLimit() {
        assertEquals(ListenableWorker.Result.retry(), archiveReportRetryOrGiveUp(0))
        assertEquals(ListenableWorker.Result.retry(), archiveReportRetryOrGiveUp(ArchiveReportWorker.MAX_RETRY_ATTEMPTS - 1))
        assertEquals(ListenableWorker.Result.success(), archiveReportRetryOrGiveUp(ArchiveReportWorker.MAX_RETRY_ATTEMPTS))
    }

    // Audit 58: the run ended as success without the next run being registered.
    @Test fun aRunWhoseFollowUpCannotBeRegisteredRetries() = runBlocking {
        assertEquals(ListenableWorker.Result.retry(), archiveReportFinishRun(0) { error("WorkManager could not store it") })
        assertEquals(
            ListenableWorker.Result.success(),
            archiveReportFinishRun(ArchiveReportWorker.MAX_RETRY_ATTEMPTS) { error("still failing") }
        )
        assertEquals(ListenableWorker.Result.success(), archiveReportFinishRun(0) { true })
        assertEquals(ListenableWorker.Result.success(), archiveReportFinishRun(0) { false })
    }

    /**
     * A run asked after reports were committed keeps a run waiting to start (it reads them), and follows one already
     * running (it may have read the outbox for the last time) or one WorkManager did not tell about.
     */
    @Test fun aRunAlreadyRunningIsFollowedAndAWaitingOneKept() {
        assertEquals(androidx.work.ExistingWorkPolicy.KEEP, archiveReportFollowPolicy(WorkRunning.NotRunning))
        assertEquals(androidx.work.ExistingWorkPolicy.APPEND_OR_REPLACE, archiveReportFollowPolicy(WorkRunning.Running))
        assertEquals(androidx.work.ExistingWorkPolicy.APPEND_OR_REPLACE, archiveReportFollowPolicy(WorkRunning.Unknown))
    }
}
