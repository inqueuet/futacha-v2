package com.valoser.futacha.shared.util

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Every way a job ends runs the clean-up once, on the scope's dispatcher, and a cancel before the start does no work. */
class AlwaysCleaningLaunchTest {
    @Test fun anAnswerCleansUpOnce() = runTest {
        val cleaned = AtomicInteger()
        var worked = false
        launchAlwaysCleaning(cleanUp = { cleaned.incrementAndGet() }) { worked = true }.join()
        assertTrue(worked)
        assertEquals(1, cleaned.get())
    }

    @Test fun aFailureCleansUpOnceAndGoesOn() = runBlocking {
        val cleaned = AtomicInteger()
        val failed = CompletableDeferred<Throwable>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> failed.complete(e) })
        scope.launchAlwaysCleaning(cleanUp = { cleaned.incrementAndGet() }) { error("broke") }.join()
        assertEquals("broke", failed.await().message)
        assertEquals(1, cleaned.get())
        scope.cancel()
    }

    @Test fun aCancelWhileItRunsCleansUpOnce() = runTest {
        val cleaned = AtomicInteger()
        val started = CompletableDeferred<Unit>()
        val job = launchAlwaysCleaning(cleanUp = { cleaned.incrementAndGet() }) { started.complete(Unit); CompletableDeferred<Unit>().await() }
        started.await()
        job.cancelAndJoin()
        assertEquals(1, cleaned.get())
    }

    /** The case a plain launch missed: the scope ends before the job was dispatched. */
    @Test fun aCancelBeforeTheStartCleansUpOnceAndDoesNoWork() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val cleaned = AtomicInteger()
        var worked = false
        var flag = true
        val job = scope.launchAlwaysCleaning(cleanUp = { cleaned.incrementAndGet(); flag = false }) { worked = true }
        scope.cancel()
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(job.isCancelled)
        assertFalse(worked, "a block that never suspends did its work after the cancel")
        assertEquals(1, cleaned.get())
        assertFalse(flag)

        // A plain launch, for comparison: nothing runs, the flag stays on.
        val plainScope = TestScope(StandardTestDispatcher())
        var plainFlag = true
        plainScope.launch { try { yield() } finally { plainFlag = false } }
        plainScope.cancel()
        plainScope.testScheduler.advanceUntilIdle()
        assertTrue(plainFlag)
    }

    @Test fun aCancelJustAfterTheEndCleansUpOnce() = runTest {
        val cleaned = AtomicInteger()
        val job = launchAlwaysCleaning(cleanUp = { cleaned.incrementAndGet() }) { }
        job.join()
        job.cancel()
        job.join()
        assertEquals(1, cleaned.get())
    }

    @Test fun theCleanUpRunsOnTheScopesDispatcherAndGetsItsJob() = runBlocking {
        val thread = CompletableDeferred<String>()
        val given = CompletableDeferred<Job>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val job = scope.launchAlwaysCleaning(cleanUp = { given.complete(it); thread.complete(currentThreadName()) }) { }
        job.join()
        assertTrue(thread.await().contains("DefaultDispatcher"), thread.await())
        assertSame(job, given.await())
        scope.cancel()
    }

    /** Many starts and cancels in every order: each job cleans up exactly once. */
    @Test fun manyJobsCancelledAtEveryPointEachCleanUpOnce() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val cleaned = AtomicInteger()
        val jobs = (0 until 2_000).map { i ->
            scope.launchAlwaysCleaning(cleanUp = { cleaned.incrementAndGet() }) { if (i % 3 == 0) yield() }.also { if (i % 2 == 0) it.cancel() }
        }
        jobs.forEach { it.join() }
        assertEquals(2_000, cleaned.get())
        scope.cancel()
    }
}
