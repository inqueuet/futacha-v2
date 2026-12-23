package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.testing.NeverCalled
import com.valoser.futacha.shared.util.WorkQueue.CallerCancel.FreeAtOnce
import com.valoser.futacha.shared.util.WorkQueue.CallerCancel.WaitsForItsWork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.Rule

/** WorkQueue keeps each promise of docs/work-queue-design-2026-12-14.md. */
class WorkQueueTest {
    @get:Rule val never = NeverCalled()

    /** A defect that makes a test wait for ever fails it instead (mutation-check tells a hang apart). */
    /**
     * Runs [block] within 30 s, on a thread of its own: a coroutine stuck for ever (a caller waiting, not cancellable, for
     * work nothing will end) holds runBlocking open past any timeout inside it, so the test fails here at the limit
     * instead of hanging the whole run (it hung the defect check for 20 minutes). The thread is left behind (a daemon).
     */
    private fun timed(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
        var failure: Throwable? = null
        val body = Thread {
            try {
                runBlocking { withTimeout(30_000) { block() } }
            } catch (@Suppress("TooGenericExceptionCaught") e: Throwable) {
                failure = e
            }
        }
        body.isDaemon = true
        body.start()
        body.join(40_000)
        check(!body.isAlive) { "the test is still running after 40 s: a coroutine waits for ever" }
        failure?.let { throw it }
    }

    /** A refusal of the queue itself, not a cancellation (which is an IllegalStateException on the JVM too). */
    private suspend fun refusedAtOnce(call: suspend () -> Unit) {
        val refused = assertFailsWith<IllegalStateException> { withTimeout(5_000) { call() } }
        assertFalse(refused is CancellationException, "refused, not waited on: $refused")
    }

    private suspend fun WorkQueue.settles() {
        val until = System.nanoTime() + 5_000_000_000L
        while (inUse() != 0 && System.nanoTime() < until) delay(5)
        assertEquals(0, inUse(), "every place came back")
    }

    /**
     * In turn ([inTurn]), a caller cancelled while its work runs gets the work's answer when it ended with one (here past
     * an uncancellable step, as a committed rename), as a lock's holder got its block's value; work stopped before it
     * ended throws the cancel. A save that did rename said "cancelled" before.
     */
    @Test fun inTurnGivesTheAnswerOfWorkThatEndedThoughTheCallerWasCancelled() = timed {
        val queue = WorkQueue("in-turn", 8)
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var answer: String? = null
        val caller = async(Dispatchers.Default) {
            answer = queue.inTurn {
                withContext(kotlinx.coroutines.NonCancellable) {
                    inside.complete(Unit)
                    release.await()
                }
                "renamed"
            }
        }
        inside.await()
        caller.cancel()
        release.complete(Unit)
        caller.join()
        assertEquals("renamed", answer, "the answer of work that ended is given")

        val stopped = CompletableDeferred<Unit>()
        val second = async(Dispatchers.Default) {
            queue.inTurn { stopped.complete(Unit); kotlinx.coroutines.awaitCancellation() }
        }
        stopped.await()
        second.cancel()
        assertFailsWith<CancellationException> { second.await() }
        queue.settles()
    }

    @Test fun oneAtATimeInTheOrderGiven() = timed {
        val queue = WorkQueue("order", 64)
        val running = AtomicInteger()
        val most = AtomicInteger()
        val order = Collections.synchronizedList(mutableListOf<Int>())
        val answers = (1..40).map { n ->
            val answer = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                queue.run(FreeAtOnce) {
                    most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                    order += n
                    withContext(Dispatchers.IO) { Thread.sleep(1) }
                    running.decrementAndGet()
                    n
                }.getOrThrow()
            }
            answer
        }.awaitAll()
        assertEquals((1..40).toList(), answers)
        assertEquals((1..40).toList(), order, "in the order given")
        assertEquals(1, most.get(), "never two at once")
        queue.settles()
    }

    @Test fun aCancelWhileWaitingRunsNothingAndFreesTheCallerAtOnce() = timed {
        val queue = WorkQueue("waiting", 8)
        val release = CompletableDeferred<Unit>()
        val first = launch(Dispatchers.Default) { queue.run(FreeAtOnce) { release.await() }.getOrThrow() }
        while (queue.inUse() == 0) yield()
        val ran = AtomicBoolean(false)
        val waiting = launch(Dispatchers.Default) { queue.run(FreeAtOnce) { ran.set(true) }.getOrThrow() }
        while (queue.inUse() < 2) yield()
        val started = System.nanoTime()
        waiting.cancelAndJoin()
        assertTrue(System.nanoTime() - started < 1_000_000_000L, "the caller is free at once")
        release.complete(Unit)
        first.join()
        queue.settles()
        assertFalse(ran.get(), "nothing of the work taken out ran")
    }

    @Test fun aCancelBeforeTheCommitStopsTheWorkAndTheNextStartsAfterItsCleanUp() = timed {
        val queue = WorkQueue("stop", 8)
        val inside = CompletableDeferred<Unit>()
        val events = Collections.synchronizedList(mutableListOf<String>())
        val committed = AtomicBoolean(false)
        val work = launch(Dispatchers.Default) {
            queue.run(FreeAtOnce) {
                try {
                    inside.complete(Unit)
                    delay(60_000)
                    commit { committed.set(true) }
                } finally {
                    withContext(kotlinx.coroutines.NonCancellable) { delay(300); events += "clean-up" }
                }
            }.getOrThrow()
        }
        inside.await()
        val next = async(Dispatchers.Default) { queue.run(FreeAtOnce) { events += "next" }.getOrThrow() }
        while (queue.inUse() < 2) yield()
        val started = System.nanoTime()
        work.cancelAndJoin()
        assertTrue(System.nanoTime() - started < 250_000_000L, "the caller does not wait for the slow clean-up")
        next.await()
        assertEquals(listOf("clean-up", "next"), events.toList(), "the next starts after the clean-up")
        assertFalse(committed.get())
        queue.settles()
    }

    @Test fun aCommitAfterTheStopWonRunsNothing() = timed {
        val queue = WorkQueue("lost commit", 8)
        val atCommit = CompletableDeferred<Unit>()
        val goOn = CompletableDeferred<Unit>()
        val ranInside = AtomicBoolean(false)
        val threw = CompletableDeferred<Throwable?>()
        val work = launch(Dispatchers.Default) {
            queue.run(FreeAtOnce) {
                atCommit.complete(Unit)
                // Busy without suspending, so the stop lands before the commit and only the commit can see it.
                while (!goOn.isCompleted) Thread.onSpinWait()
                try {
                    commit { ranInside.set(true) }
                    threw.complete(null)
                } catch (stopped: CancellationException) {
                    threw.complete(stopped)
                    throw stopped
                }
            }.getOrThrow()
        }
        atCommit.await()
        work.cancelAndJoin()
        goOn.complete(Unit)
        assertIs<CancellationException>(threw.await())
        assertFalse(ranInside.get(), "nothing of the commit ran")
        queue.settles()
    }

    @Test fun fromTheCommitOnTheWorkRunsToItsEndAndTheNextSeesIt() = timed {
        val queue = WorkQueue("committed", 8)
        val inCommit = CompletableDeferred<Unit>()
        var value = 0
        val work = launch(Dispatchers.Default) {
            queue.run(FreeAtOnce) {
                commit {
                    inCommit.complete(Unit)
                    delay(300)
                    value = 1
                    delay(10)
                    value = 2
                }
            }.getOrThrow()
        }
        inCommit.await()
        val started = System.nanoTime()
        work.cancelAndJoin()
        assertTrue(System.nanoTime() - started < 250_000_000L, "the caller is free at once")
        assertEquals(2, queue.run(FreeAtOnce) { value }.getOrThrow(), "the commit ran to its end before the next")
        queue.settles()
    }

    @Test fun aCancelJustAfterTheWorkEndedKeepsWhatItDid() = timed {
        val queue = WorkQueue("ended", 8)
        var value = 0
        val ended = CompletableDeferred<Unit>()
        val caller = launch(Dispatchers.Default) {
            queue.run(FreeAtOnce) { commit { value = 7 }; ended.complete(Unit); delay(50) }.getOrThrow()
        }
        ended.await()
        caller.cancelAndJoin()
        assertEquals(7, queue.run(FreeAtOnce) { value }.getOrThrow())
        queue.settles()
    }

    /**
     * [WorkQueue.CallerCancel.WaitsForItsWork]: a caller cancelled during the commit is held until the work ended, so
     * what it does next (here: lets go of a lock the work uses) comes after; the cancel still goes on to the caller.
     */
    @Test fun aCallerThatWaitsIsHeldUntilItsCommittedWorkEnded() = timed {
        val queue = WorkQueue("waits", 8)
        val inCommit = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val events = Collections.synchronizedList(mutableListOf<String>())
        val caller = launch(Dispatchers.Default) {
            try {
                queue.run(WaitsForItsWork) { commit { inCommit.complete(Unit); release.await(); events += "work ended" } }.getOrThrow()
            } finally {
                events += "caller goes on"
            }
        }
        inCommit.await()
        caller.cancel()
        delay(200)
        assertEquals(emptyList(), events.toList(), "held while the work goes on")
        release.complete(Unit)
        caller.join()
        assertEquals(listOf("work ended", "caller goes on"), events.toList())
        assertTrue(caller.isCancelled, "the cancel went on to the caller")
        queue.settles()
    }

    /** Before its commit the work is stopped; a caller that waits is held until the work's clean-up ended too. */
    @Test fun aCallerThatWaitsIsHeldUntilAStoppedWorkCleanedUp() = timed {
        val queue = WorkQueue("waits for clean-up", 8)
        val running = CompletableDeferred<Unit>()
        val events = Collections.synchronizedList(mutableListOf<String>())
        val caller = launch(Dispatchers.Default) {
            try {
                queue.run(WaitsForItsWork) {
                    try {
                        running.complete(Unit)
                        delay(10_000)
                    } finally {
                        withContext(kotlinx.coroutines.NonCancellable) { delay(200); events += "cleaned up" }
                    }
                }.getOrThrow()
            } finally {
                events += "caller goes on"
            }
        }
        running.await()
        caller.cancelAndJoin()
        assertEquals(listOf("cleaned up", "caller goes on"), events.toList())
        queue.settles()
    }

    /** Taken out while it waited: nothing of it runs, and the caller that waits is free at once (nothing to wait for). */
    @Test fun aCallerThatWaitsIsFreeAtOnceWhenItsWorkNeverStarted() = timed {
        val queue = WorkQueue("taken out", 8)
        val ahead = CompletableDeferred<Unit>()
        val aheadRuns = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) { queue.run(FreeAtOnce) { aheadRuns.complete(Unit); ahead.await() }.getOrThrow() }
        // The work ahead holds the queue before the caller asks (a delay alone let the caller's work go first on a busy
        // machine). A caller cancelled before it asked queues nothing, so the check below holds either way.
        aheadRuns.await()
        val ran = AtomicBoolean(false)
        val caller = launch(Dispatchers.Default) { queue.run(WaitsForItsWork) { ran.set(true) }.getOrThrow() }
        delay(100)
        // Free while the work ahead still runs (never completed before this returns): a caller that waited for the
        // queue to reach its work, or for work taken out that nothing ends, would wait here until the timeout. No
        // measured time, so a busy machine passes too.
        withTimeout(5_000) { caller.cancelAndJoin() }
        assertFalse(ahead.isCompleted, "the work ahead still runs")
        ahead.complete(Unit)
        holder.join()
        assertFalse(ran.get(), "taken out: none of it ran")
        queue.settles()
    }

    /** A caller already cancelled when it asks queues nothing: none of its work runs, though the queue could start it at once. */
    @Test fun aCallerCancelledBeforeItAsksQueuesNothing() = timed {
        // Unconfined: the queue takes the request and starts its work on the sending thread, before run() could see
        // its own cancel; only a check before the request is made keeps the work from committing.
        val queue = WorkQueue("cancelled before", 8, Dispatchers.Unconfined)
        val ran = AtomicBoolean(false)
        val caller = launch {
            cancel()
            val _ = queue.run(FreeAtOnce) { commit { ran.set(true) } }
        }
        caller.join()
        assertFalse(ran.get(), "the work of a caller cancelled before it asked committed")
        queue.settles()
    }

    /** A request taken out gives its place back at once, not when the queue reaches it behind slow work. */
    @Test fun aTakenOutRequestGivesItsPlaceBackAtOnce() = timed {
        val queue = WorkQueue("places", 2)
        val ahead = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) { queue.run(FreeAtOnce) { ahead.await() }.getOrThrow() }
        while (queue.inUse() < 1) delay(5)
        val waiting = launch(Dispatchers.Default) { queue.run(FreeAtOnce) { }.getOrThrow() }
        while (queue.inUse() < 2) delay(5)
        waiting.cancelAndJoin()
        assertEquals(1, queue.inUse(), "the taken-out request still holds a place while the work ahead runs")
        val next = async(Dispatchers.Default) { queue.run(FreeAtOnce) { 7 } }
        // Queued behind the work ahead, or refused as full at once: told apart before the work ahead ends.
        while (queue.inUse() < 2 && !next.isCompleted) delay(5)
        ahead.complete(Unit)
        holder.join()
        assertEquals(7, next.await().getOrThrow(), "refused as full while the taken-out request held its place")
        queue.settles()
    }

    /**
     * A request taken out by its cancelled caller leaves the queue at once, with its work and what it captured: with the
     * place given back at once, callers cancelled behind slow work could add requests without end, and the queue kept
     * every one (and the images, lists and answers they captured) until it reached them. 64 callers behind one slow work
     * in a queue of 2: none of what they captured stays held (the old channel held all 64).
     */
    @Test fun aTakenOutRequestLeavesTheQueueWithWhatItCaptured() = timed {
        val queue = WorkQueue("held", 2)
        val ahead = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) { queue.run(FreeAtOnce) { ahead.await() }.getOrThrow() }
        while (queue.inUse() < 1) delay(5)
        val captured = List(64) { takeOutOneBehind(queue) }
        repeat(3) {
            System.gc()
            delay(20)
        }
        assertEquals(0, captured.count { it.get() != null }, "what the taken-out requests captured is still held")
        assertEquals(1, queue.inUse())
        ahead.complete(Unit)
        holder.join()
        queue.settles()
    }

    /** One caller queued behind the work ahead, cancelled while it waits; what its work captured, weakly. */
    private suspend fun kotlinx.coroutines.CoroutineScope.takeOutOneBehind(queue: WorkQueue): java.lang.ref.WeakReference<ByteArray> {
        val payload = ByteArray(1 shl 16)
        val weak = java.lang.ref.WeakReference(payload)
        val caller = launch(Dispatchers.Default) { queue.run(FreeAtOnce) { payload.size }.getOrThrow() }
        while (queue.inUse() < 2) delay(1)
        caller.cancelAndJoin()
        return weak
    }

    /** Every core of Dispatchers.Default busy (blocked): the queue's work still runs (it writes files and preferences). */
    @Test fun aBusyDefaultPoolDoesNotHoldTheQueueBack() = timed {
        val queue = WorkQueue("off default", 8)
        val release = CompletableDeferred<Unit>()
        val cores = Runtime.getRuntime().availableProcessors()
        val started = java.util.concurrent.CountDownLatch(cores)
        val blockers = List(cores) {
            launch(Dispatchers.Default) {
                started.countDown()
                while (!release.isCompleted) Thread.sleep(5) // blocks its thread, as a disk write would
            }
        }
        started.await()
        try {
            assertEquals(1, withTimeout(5_000) { queue.run(FreeAtOnce) { 1 } }.getOrThrow())
        } finally {
            release.complete(Unit)
            blockers.forEach { it.join() }
        }
        queue.settles()
    }

    /** A cancel just after the work ended, before the answer was taken: the caller that waits goes on at once. */
    @Test fun aCallerThatWaitsGoesOnWhenItsWorkHadEnded() = timed {
        val queue = WorkQueue("ended, waits", 8)
        repeat(200) {
            val caller = launch(Dispatchers.Default) { queue.run(WaitsForItsWork) { commit { 1 } }.getOrThrow() }
            yield()
            caller.cancelAndJoin()
        }
        queue.settles()
    }

    /** Ends race cancels at every moment: the count never leaves 0..cap (below 0 included) and comes back to 0. */
    @Test fun endsRacingCancelsKeepTheCountInsideItsBounds() = timed {
        val queue = WorkQueue("race", 16)
        val outside = AtomicInteger()
        val stopWatching = AtomicBoolean(false)
        val watcher = launch(Dispatchers.IO) {
            while (!stopWatching.get()) {
                if (queue.inUse() !in 0..16) outside.incrementAndGet()
                yield()
            }
        }
        var commits = 0
        coroutineScope {
            repeat(2_000) { n ->
                val caller = launch(Dispatchers.Default) {
                    val _ = queue.run(FreeAtOnce) { if (n % 2 == 0) commit { commits++ } else yield() }
                }
                if (n % 3 == 0) yield()
                caller.cancel()
            }
        }
        queue.settles()
        stopWatching.set(true)
        watcher.join()
        assertEquals(0, outside.get(), "the count left 0..16")
        assertEquals(0, queue.inUse())
        assertTrue(queue.run(FreeAtOnce) { commits }.getOrThrow() <= 1_000)
    }

    @Test fun pastTheCapARequestIsRefusedAtOnce() = timed {
        val queue = WorkQueue("cap", 3)
        val release = CompletableDeferred<Unit>()
        val held = (1..3).map { launch(Dispatchers.Default) { queue.run(FreeAtOnce) { release.await() }.getOrThrow() } }
        while (queue.inUse() < 3) yield()
        val started = System.nanoTime()
        val refused = queue.run(FreeAtOnce) { never("never runs") }
        assertTrue(System.nanoTime() - started < 100_000_000L, "without waiting")
        assertIs<WorkQueueFull>(refused.exceptionOrNull())
        release.complete(Unit)
        held.forEach { it.join() }
        queue.settles()
        assertEquals(1, queue.run(FreeAtOnce) { 1 }.getOrThrow(), "places came back")
    }

    @Test fun theQueueIsNeverWaitedOnFromInsideItself() = timed {
        val queue = WorkQueue("self", 8)
        val other = WorkQueue("other", 8)
        assertTrue(queue.run(FreeAtOnce) { refusedAtOnce { val _ = queue.run(FreeAtOnce) { 1 } } }.isSuccess)
        val fromAChild = queue.run(FreeAtOnce) { withContext(Dispatchers.IO) { refusedAtOnce { val _ = queue.run(FreeAtOnce) { 1 } } } }
        assertTrue(fromAChild.isSuccess)
        val throughAnother = queue.run(FreeAtOnce) { other.run(FreeAtOnce) { refusedAtOnce { val _ = queue.run(FreeAtOnce) { 1 } } }.getOrThrow() }
        assertTrue(throughAnother.isSuccess, "work this queue waits on cannot wait on it either")
        assertEquals(2, queue.run(FreeAtOnce) { other.run(FreeAtOnce) { 2 }.getOrThrow() }.getOrThrow(), "another queue can be waited on")
        queue.settles()
        other.settles()
    }

    @Test fun aFailureComesBackAsAResultAndTheQueueGoesOn() = timed {
        val queue = WorkQueue("failure", 8)
        val failed = queue.run(FreeAtOnce) { throw java.io.IOException("disk") }
        assertIs<java.io.IOException>(failed.exceptionOrNull())
        assertEquals(3, queue.run(FreeAtOnce) { 3 }.getOrThrow())
        val timedOutInside = queue.run(FreeAtOnce) { withTimeout(10) { delay(1_000) } }
        assertIs<TimeoutCancellationException>(timedOutInside.exceptionOrNull(), "a timeout inside the work is its failure")
        assertEquals(4, queue.run(FreeAtOnce) { 4 }.getOrThrow())
        queue.settles()
    }

    @Test fun theWorkNeverRunsOnTheCallersThreadAndTheCallerIsFreeWhileItWaits() {
        val single = Executors.newSingleThreadExecutor()
        try {
            val dispatcher = single.asCoroutineDispatcher()
            runBlocking(dispatcher) {
                val callerThread = Thread.currentThread()
                val queue = WorkQueue("thread", 8)
                val workThread = CompletableDeferred<Thread>()
                val release = CompletableDeferred<Unit>()
                val answer = async { queue.run(FreeAtOnce) { workThread.complete(Thread.currentThread()); release.await(); 5 }.getOrThrow() }
                // The caller's only thread runs other work while its request waits.
                val other = async { "other" }
                assertEquals("other", other.await())
                assertTrue(workThread.await() !== callerThread, "not on the caller's thread")
                release.complete(Unit)
                assertEquals(5, answer.await())
                queue.settles()
            }
        } finally {
            single.shutdownNow()
        }
    }

    @Test fun aTimeoutCountsTheTimeWaitedInTheQueue() = timed {
        val queue = WorkQueue("timeout", 8)
        val release = CompletableDeferred<Unit>()
        val ahead = launch(Dispatchers.Default) { queue.run(FreeAtOnce) { release.await() }.getOrThrow() }
        while (queue.inUse() == 0) yield()
        val ran = AtomicBoolean(false)
        val started = System.nanoTime()
        assertFailsWith<TimeoutCancellationException> { withTimeout(200) { val _ = queue.run(FreeAtOnce) { ran.set(true) } } }
        val elapsedMillis = (System.nanoTime() - started) / 1_000_000
        assertTrue(elapsedMillis in 150..1_000, "ended at its limit ($elapsedMillis ms)")
        release.complete(Unit)
        ahead.join()
        queue.settles()
        assertFalse(ran.get(), "the timed-out request never ran")
    }
}
