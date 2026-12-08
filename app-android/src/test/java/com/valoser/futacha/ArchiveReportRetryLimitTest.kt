package com.valoser.futacha

import androidx.work.ListenableWorker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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

    @Test fun aRegistrationThatFailsIsSeenByTheRun() {
        // A registration WorkManager could not store: its future ends with the failure.
        val stored = object : com.google.common.util.concurrent.ListenableFuture<androidx.work.Operation.State.SUCCESS> {
            override fun addListener(listener: Runnable, executor: java.util.concurrent.Executor) = executor.execute(listener)
            override fun cancel(mayInterruptIfRunning: Boolean) = false
            override fun isCancelled() = false
            override fun isDone() = true
            override fun get(): androidx.work.Operation.State.SUCCESS =
                throw java.util.concurrent.ExecutionException(IllegalStateException("database full"))
            override fun get(timeout: Long, unit: java.util.concurrent.TimeUnit) = get()
        }
        val operation = object : androidx.work.Operation {
            override fun getState() = androidx.lifecycle.MutableLiveData<androidx.work.Operation.State>()
            override fun getResult(): com.google.common.util.concurrent.ListenableFuture<androidx.work.Operation.State.SUCCESS> = stored
        }
        assertThrows(IllegalStateException::class.java) { runBlocking { awaitArchiveReportWorkRegistered(operation) } }
    }
}
