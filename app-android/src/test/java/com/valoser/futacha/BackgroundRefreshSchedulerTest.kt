package com.valoser.futacha

import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The history refresh records its immediate run only once WorkManager stored it, and a registration not stored fails the
 * step, so the same settings are applied again (before 2026-12-15 a failed write was recorded as made and never retried).
 */
class BackgroundRefreshSchedulerTest {
    private class FakeWork : BackgroundWork {
        val answers = ArrayDeque<WorkRequestOutcome>()
        val calls = mutableListOf<String>()
        private fun next(call: String): WorkRequestOutcome { calls += call; return answers.removeFirstOrNull() ?: WorkRequestOutcome.Stored }
        override suspend fun enqueueUnique(name: String, policy: ExistingWorkPolicy, request: OneTimeWorkRequest) = next("one:$name")
        override suspend fun enqueueUniquePeriodic(name: String, policy: ExistingPeriodicWorkPolicy, request: PeriodicWorkRequest) = next("periodic:$name")
        override suspend fun cancelUnique(names: List<String>, timeoutMillis: Long) = next("cancel:${names.joinToString()}")
        override suspend fun cancelByTag(tag: String) = next("cancelTag:$tag")
        override suspend fun isRunning(name: String): WorkRunning = WorkRunning.NotRunning
    }

    private val work = FakeWork()
    private var recorded = 0L
    private var now = 10_000_000L
    private val scheduler = BackgroundRefreshScheduler(work, { recorded }, { recorded = it }, { now })

    private fun applyExpectingFailure(enabled: Boolean) = runCatching { runBlocking { scheduler.apply(enabled, 1, false) } }.exceptionOrNull()

    @Test fun everyWayAnImmediateRunIsNotStoredLeavesItUnrecordedAndFailsTheStep() {
        for (answer in listOf(WorkRequestOutcome.Refused(IllegalStateException("database full")), WorkRequestOutcome.Unknown)) {
            recorded = 0L
            work.answers += WorkRequestOutcome.Stored // the periodic one
            work.answers += answer // the immediate one
            val failure = applyExpectingFailure(true)
            assertTrue("$answer: $failure", failure is BackgroundRefreshNotScheduled)
            assertEquals("$answer: not recorded as made", 0L, recorded)
            // Applied again (the flow's retry): stored now, recorded now.
            runBlocking { scheduler.apply(true, 1, false) }
            assertEquals(now, recorded)
        }
    }

    @Test fun aPeriodicRegistrationOrACancelNotStoredFailsTheStep() {
        work.answers += WorkRequestOutcome.Unknown
        assertTrue(applyExpectingFailure(true) is BackgroundRefreshNotScheduled)
        assertEquals(0L, recorded)
        work.answers += WorkRequestOutcome.Refused(IllegalStateException("no"))
        assertTrue(applyExpectingFailure(false) is BackgroundRefreshNotScheduled)
    }

    /** A failed first change is still the first: its retry keeps the start's throttle, not a toggle's immediate run. */
    @Test fun theFirstChangeCountsAsSeenOnlyOnceApplied() {
        recorded = now - 1_000 // an immediate run made a second ago, by the last process
        work.answers += WorkRequestOutcome.Unknown // the periodic one, at the start
        assertTrue(applyExpectingFailure(true) is BackgroundRefreshNotScheduled)
        work.calls.clear()
        runBlocking { scheduler.apply(true, 1, false) }
        assertEquals("throttled as at the start", listOf("periodic:${HistoryRefreshWorker.UNIQUE_WORK_NAME}"), work.calls)
    }
}
