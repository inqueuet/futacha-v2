package com.valoser.futacha.shared.util

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

/** Each promise of [ServiceCalls], with services that answer, fail, answer late, never answer, or ignore a stop. */
class ServiceCallsTest {
    private fun now() = System.nanoTime() / 1_000_000

    /** A service stuck in a call that does not see a stop (a blocking call, the main thread's own work). */
    private class Stuck {
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val ended = AtomicInteger()
        fun work(): String {
            started.countDown()
            try { release.await(30, TimeUnit.SECONDS) } finally { ended.incrementAndGet() }
            return "late"
        }
    }

    @Test fun anAnswerInTimeIsTheAnswer() = runBlocking {
        val calls = ServiceCalls("test", 2)
        assertEquals("ok", calls.call(1_000) { "ok" }.getOrThrow())
        waitUntil { calls.unanswered() == 0 }
    }

    @Test fun theWorksOwnFailureIsAFailedResultAndItsOwnCancelToo() = runBlocking {
        val calls = ServiceCalls("test", 2)
        assertIs<IOException>(calls.call(1_000) { throw IOException("cut off") }.exceptionOrNull())
        assertIs<kotlinx.coroutines.CancellationException>(
            calls.call(1_000) { throw kotlinx.coroutines.CancellationException("the service stopped") }.exceptionOrNull()
        )
        waitUntil { calls.unanswered() == 0 }
    }

    @Test fun aServiceThatNeverAnswersEndsTheCallAtTheDeadlineAndKeepsItsPlace() = runBlocking {
        val calls = ServiceCalls("test", 2)
        val stuck = Stuck()
        val started = now()
        val result = calls.call(300) { stuck.work() }
        val took = now() - started
        assertIs<ServiceNotAnsweredInTimeException>(result.exceptionOrNull())
        assertTrue(took in 250..1_500, "took $took ms")
        // Asked to stop, but it does not see it: its place stays taken until it has ended.
        assertEquals(1, calls.unanswered())
        stuck.release.countDown()
        waitUntil { calls.unanswered() == 0 }
        assertEquals(1, stuck.ended.get())
    }

    @Test fun pastTheCapACallIsRefusedAtOnceAndAPlaceComesBackOnlyWhenAWorkEnds() = runBlocking {
        val calls = ServiceCalls("test", 2)
        val stuck = List(2) { Stuck() }
        stuck.forEach { s -> assertIs<ServiceNotAnsweredInTimeException>(calls.call(100) { s.work() }.exceptionOrNull()) }
        assertEquals(2, calls.unanswered())
        val started = now()
        assertIs<ServiceNotAnsweringException>(calls.call(10_000) { "never run" }.exceptionOrNull())
        assertTrue(now() - started < 500, "a refusal waited")
        stuck[0].release.countDown()
        waitUntil { calls.unanswered() == 1 }
        assertEquals("ok", calls.call(1_000) { "ok" }.getOrThrow())
        stuck[1].release.countDown()
        waitUntil { calls.unanswered() == 0 }
    }

    @Test fun theDeadlineCountsTheWaitForTheWorksThread() = runBlocking {
        // One thread, held by a stuck work: a second call's work cannot start; its caller still ends at its deadline.
        val held = CountDownLatch(1)
        val oneThread = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val calls = ServiceCalls("test", 4, oneThread.asCoroutineDispatcherForTest())
            oneThread.execute { held.await(30, TimeUnit.SECONDS) }
            val started = now()
            val result = calls.call(300) { "never run" }
            val took = now() - started
            assertIs<ServiceNotAnsweredInTimeException>(result.exceptionOrNull())
            assertTrue(took in 250..1_500, "took $took ms")
            held.countDown()
            // The work was cancelled before it started: its place still comes back.
            waitUntil { calls.unanswered() == 0 }
        } finally {
            held.countDown()
            oneThread.shutdownNow()
        }
    }

    @Test fun theWorkAndASlowCleanUpRunOffTheCallersThreadAndTheCallerIsFreeAtOnce() = runBlocking {
        val calls = ServiceCalls("test", 2)
        val caller = Thread.currentThread()
        val threads = java.util.concurrent.CopyOnWriteArrayList<Thread>()
        val closes = AtomicInteger()
        val closing = CountDownLatch(1)
        val started = now()
        val result = calls.call(300) {
            threads += Thread.currentThread()
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    threads += Thread.currentThread()
                    closes.incrementAndGet()
                    closing.await(30, TimeUnit.SECONDS) // a close that takes long
                }
            }
        }
        val took = now() - started
        assertIs<ServiceNotAnsweredInTimeException>(result.exceptionOrNull())
        assertTrue(took < 1_500, "the caller waited for the clean-up: $took ms")
        waitUntil { closes.get() == 1 }
        assertFalse(caller in threads, "work or clean-up on the caller's thread")
        assertEquals(1, calls.unanswered(), "a place given back before the clean-up ended")
        closing.countDown()
        waitUntil { calls.unanswered() == 0 }
        assertEquals(1, closes.get())
    }

    @Test fun theCallersCancelIsThrownAndAskedOnTheWorkWhichGivesItsPlaceBackWhenItEnds() = runBlocking {
        val calls = ServiceCalls("test", 2)
        val stuck = Stuck()
        val caller = launch(Dispatchers.Default) { val _ = calls.call(10_000) { stuck.work() }; fail("not cancelled") }
        assertTrue(stuck.started.await(5, TimeUnit.SECONDS))
        val started = now()
        caller.cancelAndJoin()
        assertTrue(now() - started < 500, "a cancel waited for the work")
        assertEquals(1, calls.unanswered())
        stuck.release.countDown()
        waitUntil { calls.unanswered() == 0 }
    }

    @Test fun aCancelBeforeTheWorkStartsGivesThePlaceBack() = runBlocking {
        val calls = ServiceCalls("test", 2)
        repeat(50) {
            val caller = async(Dispatchers.Default, start = CoroutineStart.LAZY) { calls.call(10_000) { delay(10_000) } }
            caller.start()
            caller.cancelAndJoin()
        }
        waitUntil { calls.unanswered() == 0 }
    }

    @Test fun anAnswerRacingTheDeadlineOrACancelNeverBreaksTheCount() = runBlocking {
        val calls = ServiceCalls("test", 8)
        val seen = AtomicInteger()
        repeat(200) { i ->
            val gate = CompletableDeferred<Unit>()
            val caller = async(Dispatchers.Default) { calls.call((i % 5).toLong() + 1) { gate.await(); "x" } }
            launch(Dispatchers.Default) { gate.complete(Unit) }
            if (i % 3 == 0) caller.cancel()
            // Cancelled or answered: either way only the count is looked at here.
            val _ = runCatching { caller.await() }
            val inUse = calls.unanswered()
            assertTrue(inUse in 0..8, "count $inUse")
            seen.incrementAndGet()
        }
        waitUntil { calls.unanswered() == 0 }
        assertEquals(200, seen.get())
    }

    @Test fun manyCallersAtOnceStayWithinTheCap() = runBlocking {
        val calls = ServiceCalls("test", 3)
        val release = CompletableDeferred<Unit>()
        val results = List(20) { async(Dispatchers.Default) { calls.call(2_000) { release.await(); "ok" } } }
        waitUntil { calls.unanswered() == 3 }
        release.complete(Unit)
        val outcomes = results.map { it.await() }
        assertTrue(outcomes.count { it.isSuccess } >= 3)
        assertTrue(outcomes.filter { it.isFailure }.all { it.exceptionOrNull() is ServiceNotAnsweringException })
        waitUntil { calls.unanswered() == 0 }
    }

    private suspend fun waitUntil(condition: () -> Boolean) = withTimeout(10_000) {
        while (!condition()) delay(10)
    }
}

private fun java.util.concurrent.ExecutorService.asCoroutineDispatcherForTest() = asCoroutineDispatcher()
