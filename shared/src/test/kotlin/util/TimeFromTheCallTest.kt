package com.valoser.futacha.shared.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The guarantees `withinTimeFromTheCall` states, each on its own. */
class TimeFromTheCallTest {
    /** Real work under a test's virtual clock ends with its answer: the limit is on the worker's clock, not the caller's. */
    @Test fun aCallerOnAVirtualClockStillGetsTheAnswerOfRealWork() = runTest {
        val answer = withinTimeFromTheCall(Dispatchers.IO, 5_000) {
            Thread.sleep(50)
            "read"
        }
        assertEquals("read", answer)
    }

    /** The wait for a busy thread is taken from the limit, and work whose thread came after the deadline never begins. */
    @Test fun theWaitForAThreadCountsAndLateWorkNeverBegins() = runBlocking {
        val single = Executors.newSingleThreadExecutor()
        try {
            val dispatcher = single.asCoroutineDispatcher()
            single.execute { Thread.sleep(400) }
            val began = AtomicBoolean(false)
            val answer = withinTimeFromTheCall(dispatcher, 100) { began.set(true); "late" }
            assertNull(answer)
            assertFalse(began.get(), "work given its thread after the deadline began")
        } finally {
            single.shutdown()
            assertTrue(single.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    /** Blocking work the cancel cannot stop returns late: its answer is not taken. */
    @Test fun aLateAnswerOfBlockingWorkIsNotTaken() = runBlocking {
        assertNull(withinTimeFromTheCall(Dispatchers.IO, 100) { Thread.sleep(400); "late" })
    }

    /** Work over the limit ends at the limit as null, and the caller is not cancelled by it. */
    @Test fun workOverTheLimitEndsAsNullAndNoCancel() = runBlocking {
        val started = System.nanoTime()
        val answer = withinTimeFromTheCall(Dispatchers.IO, 100) { delay(10_000); "slow" }
        val tookMillis = (System.nanoTime() - started) / 1_000_000
        assertNull(answer)
        assertTrue(tookMillis < 3_000, "ended after $tookMillis ms")
        assertTrue(isActive, "a time-out cancelled the caller")
    }
}
