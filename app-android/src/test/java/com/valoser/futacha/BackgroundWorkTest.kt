package com.valoser.futacha

import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.Operation
import androidx.work.PeriodicWorkRequest
import com.google.common.util.concurrent.ListenableFuture
import com.valoser.futacha.shared.testing.NeverCalled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The part that registers and cancels background work answers what WorkManager did with each request: stored, refused
 * (at once or when its write failed later) or unknown (no answer in time), off the caller's thread, within one limit.
 */
class BackgroundWorkTest {
    @get:Rule val never = NeverCalled()

    /** A WorkManager operation whose write the test ends. */
    private class FakeOperation : Operation {
        private val listeners = mutableListOf<Pair<Runnable, Executor>>()
        @Volatile private var failure: Throwable? = null
        @Volatile private var done = false
        fun fail(reason: Throwable) = synchronized(this) { failure = reason; finish() }
        fun store() = synchronized(this) { finish() }
        private fun finish() { done = true; listeners.forEach { (l, e) -> e.execute(l) }; listeners.clear() }

        private val future = object : ListenableFuture<Operation.State.SUCCESS> {
            override fun addListener(listener: Runnable, executor: Executor) = synchronized(this@FakeOperation) {
                if (done) executor.execute(listener) else listeners += listener to executor
            }
            override fun get(): Operation.State.SUCCESS {
                failure?.let { throw ExecutionException(it) }
                return Operation.SUCCESS
            }
            override fun get(timeout: Long, unit: TimeUnit) = get()
            override fun isDone() = done
            override fun isCancelled() = false
            override fun cancel(mayInterruptIfRunning: Boolean) = false
        }
        override fun getState() = androidx.lifecycle.MutableLiveData<Operation.State>()
        override fun getResult(): ListenableFuture<Operation.State.SUCCESS> = future
    }

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "work-io") }.let { pool ->
        object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) = pool.execute(block)
        }
    }

    @Test fun aStoredRequestIsStoredAndStartsOffTheCallersThread() = runBlocking {
        val operation = FakeOperation().apply { store() }
        var startedOn: Thread? = null
        val outcome = settleWorkOperations(1_000, worker) { startedOn = Thread.currentThread(); listOf(operation) }
        assertEquals(WorkRequestOutcome.Stored, outcome)
        assertEquals("work-io", startedOn?.name)
        assertNotSame(Thread.currentThread(), startedOn)
    }

    @Test fun aWriteThatFailsAfterTheCallReturnedIsRefusedWithItsReason() = runBlocking {
        val operation = FakeOperation()
        val outcome = async { settleWorkOperations(1_000, worker) { listOf(operation) } }
        yield()
        operation.fail(IllegalStateException("database full"))
        val refused = outcome.await()
        assertTrue("$refused", refused is WorkRequestOutcome.Refused)
        assertEquals("database full", (refused as WorkRequestOutcome.Refused).reason.message)
    }

    @Test fun aStartThatThrowsIsRefused() = runBlocking {
        val outcome = settleWorkOperations(1_000, worker) { throw IllegalStateException("WorkManager is not initialized") }
        assertEquals("WorkManager is not initialized", (outcome as WorkRequestOutcome.Refused).reason.message)
    }

    @Test fun oneOfSeveralFailingRefusesThemAll() = runBlocking {
        val first = FakeOperation().apply { store() }
        val second = FakeOperation().apply { fail(IllegalStateException("second")) }
        val outcome = settleWorkOperations(1_000, worker) { listOf(first, second) }
        assertEquals("second", (outcome as WorkRequestOutcome.Refused).reason.message)
    }

    /** The limit covers the whole call: a slow start and a slow write together, measured on the clock. */
    @Test fun noAnswerInTimeIsUnknownWithinTheLimitStartIncluded() = runBlocking {
        val began = System.nanoTime()
        val outcome = settleWorkOperations(300, worker) { Thread.sleep(200); listOf(FakeOperation()) }
        val tookMillis = (System.nanoTime() - began) / 1_000_000
        assertEquals(WorkRequestOutcome.Unknown, outcome)
        assertTrue("took $tookMillis ms", tookMillis in 300..1_000)
    }

    /**
     * The limit counts from the call, the wait for a busy thread included, and work not begun by then never begins: before,
     * the time began once the thread took it, so a 100 ms call behind 500 ms of other work ended after 516 ms as stored.
     */
    @Test fun aBusyThreadCountsInTheLimitAndWorkNotBegunInTimeNeverBegins() = runBlocking {
        val single = java.util.concurrent.Executors.newSingleThreadExecutor()
        val busy = single.asCoroutineDispatcher()
        try {
            single.execute { sleepThrough(500) }
            val started = java.util.concurrent.atomic.AtomicBoolean(false)
            val began = System.nanoTime()
            val outcome = settleWorkOperations(100, busy) { started.set(true); listOf(FakeOperation().apply { store() }) }
            val tookMillis = (System.nanoTime() - began) / 1_000_000
            assertEquals(WorkRequestOutcome.Unknown, outcome)
            assertTrue("took $tookMillis ms", tookMillis in 100..400)
            // Once the thread is free, the late work is not begun.
            single.submit { }.get()
            assertEquals(false, started.get())
            assertEquals(WorkRunning.Unknown, WorkManagerBackgroundWork({ never("not asked") }, timeoutMillis = 100, dispatcher = busy)
                .also { single.execute { sleepThrough(300) } }.isRunning("x"))
        } finally {
            single.shutdown()
            single.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    /** A sleep no interrupt ends early or turns into an uncaught failure (the app's crash recorder ends the test JVM). */
    private fun sleepThrough(millis: Long) {
        val until = System.nanoTime() + millis * 1_000_000
        while (true) {
            val left = until - System.nanoTime()
            if (left <= 0) return
            try { TimeUnit.NANOSECONDS.sleep(left) } catch (_: InterruptedException) { }
        }
    }

    /** A start that blocks past the limit does not hold the caller: unknown at the limit, the start left to end alone. */
    @Test fun aBlockingStartDoesNotHoldTheCallerPastTheLimit() = runBlocking {
        val began = System.nanoTime()
        val outcome = settleWorkOperations(100, worker) { Thread.sleep(600); listOf(FakeOperation().apply { store() }) }
        val tookMillis = (System.nanoTime() - began) / 1_000_000
        assertEquals(WorkRequestOutcome.Unknown, outcome)
        assertTrue("took $tookMillis ms", tookMillis in 100..450)
    }

    @Test fun aCancelOfTheCallerGoesOnAsACancel() = runBlocking {
        val waiting = async(Dispatchers.Default) { settleWorkOperations(10_000, worker) { listOf(FakeOperation()) } }
        yield()
        waiting.cancel()
        val ended = runCatching { withTimeout(2_000) { waiting.await() } }.exceptionOrNull()
        assertTrue("$ended", ended is CancellationException)
    }

    /** The real part refuses, it does not throw, when WorkManager cannot be had. */
    @Test fun theRealPartRefusesWhenWorkManagerCannotBeHad() = runBlocking {
        val work = WorkManagerBackgroundWork({ throw IllegalStateException("not initialized") }, 1_000, worker)
        val request = OneTimeWorkRequest.Builder(TransferKeepAliveWorker::class.java).build()
        assertTrue(work.enqueueUnique("n", ExistingWorkPolicy.KEEP, request) is WorkRequestOutcome.Refused)
        val periodic = PeriodicWorkRequest.Builder(StorageMaintenanceWorker::class.java, 1, TimeUnit.DAYS).build()
        assertTrue(work.enqueueUniquePeriodic("n", ExistingPeriodicWorkPolicy.KEEP, periodic) is WorkRequestOutcome.Refused)
        assertTrue(work.cancelUnique(listOf("a", "b")) is WorkRequestOutcome.Refused)
        assertTrue(work.cancelByTag("t") is WorkRequestOutcome.Refused)
        assertEquals(WorkRunning.Unknown, work.isRunning("n"))
        assertFalse(Thread.holdsLock(work))
    }
}
