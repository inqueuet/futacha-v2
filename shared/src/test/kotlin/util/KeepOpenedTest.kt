package com.valoser.futacha.shared.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Nothing opened through keepOpened is dropped: every way an opening ends closes what it kept, once. */
class KeepOpenedTest {
    private class Res(val closes: AtomicInteger = AtomicInteger()) {
        fun close() { closes.incrementAndGet() }
    }

    @Test fun aCancelAsTheWaitReturnsClosesWhatWasOpened() = runBlocking {
        val res = Res()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            val outer = coroutineContext.job
            keepOpened<Res>(close = { it.close() }) {
                withContext(Dispatchers.Default) { keep(res).also { outer.cancel() } } // the value is dropped on return
            }
            error("not reached: the wait drops its value")
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1, res.closes.get())
    }

    @Test fun aCancelAsRunInterruptibleReturnsClosesWhatWasOpened() = runBlocking {
        val res = Res()
        val job = launch(Dispatchers.Default) {
            val outer = coroutineContext.job
            keepOpened<Res>(close = { it.close() }) { runInterruptible { keep(res).also { outer.cancel() } } }
        }
        job.join()
        assertEquals(1, res.closes.get())
    }

    @Test fun aTimeoutAfterTheOpenClosesIt() = runBlocking {
        val res = Res()
        assertFailsWith<TimeoutCancellationException> {
            keepOpened<Res>(close = { it.close() }) { withTimeout(20) { keep(res); delay(1_000); res } }
        }
        assertEquals(1, res.closes.get())
    }

    @Test fun aFailureAfterTheOpenClosesItAndAFailingCloseIsKept() = runBlocking {
        val res = Res()
        val failure = assertFailsWith<IllegalStateException> {
            keepOpened<Res>(close = { it.close(); throw java.io.IOException("close failed") }) {
                keep(res); error("set-up failed")
            }
        }
        assertEquals("set-up failed", failure.message)
        assertEquals(listOf("close failed"), failure.suppressed.map { it.message })
        assertEquals(1, res.closes.get())
    }

    @Test fun aSuspendingCloseRunsToItsEndAfterACancel() = runBlocking {
        val res = Res()
        val job = launch(Dispatchers.Default) {
            val outer = coroutineContext.job
            keepOpened<Res>(close = { delay(20); it.close() }) { withContext(Dispatchers.IO) { keep(res).also { outer.cancel() } } }
        }
        job.join()
        assertEquals(1, res.closes.get())
    }

    @Test fun whatIsReturnedIsTheCallersAndNothingOpenedIsNull() = runBlocking {
        val res = Res()
        assertSame(res, keepOpened<Res>(close = { it.close() }) { withContext(Dispatchers.Default) { keep(res) } })
        assertEquals(0, res.closes.get())
        assertNull(keepOpened<Res>(close = { it.close() }) { null })
    }

    @Test fun anAlreadyCancelledCallerOpensNothing() = runBlocking {
        val opened = AtomicInteger()
        val job = launch(start = CoroutineStart.LAZY) {
            keepOpened<Res>(close = { it.close() }) { withContext(Dispatchers.Default) { opened.incrementAndGet(); keep(Res()) } }
        }
        job.cancel()
        job.join()
        assertEquals(0, opened.get())
    }

    @Test fun keepingTwiceOrReturningAnotherValueClosesWhatWasMade() = runBlocking {
        val first = Res()
        assertFailsWith<IllegalStateException> { keepOpened<Res>(close = { it.close() }) { keep(first); keep(Res()) } }
        assertEquals(1, first.closes.get())
        val kept = Res()
        val other = Res()
        assertFailsWith<IllegalStateException> { keepOpened<Res>(close = { it.close() }) { keep(kept); other } }
        assertEquals(listOf(1, 1), listOf(kept.closes.get(), other.closes.get()))
    }

    /** A cancel from another thread at any moment: every opened value is closed exactly once, by the part or by the caller. */
    @Test fun aRacingCancelNeverDropsAnOpenedValue() = runBlocking {
        val opened = AtomicInteger()
        val closes = AtomicInteger()
        repeat(2_000) { round ->
            val job = async(Dispatchers.Default) {
                val res = keepOpened<Res>(close = { closes.incrementAndGet() }) {
                    withContext(Dispatchers.IO) { opened.incrementAndGet(); keep(Res()) }
                }
                if (res != null) closes.incrementAndGet() // the caller's close
            }
            if (round % 3 != 0) launch(Dispatchers.Default) { job.cancel() }
            try { job.await() } catch (_: CancellationException) { }
        }
        assertEquals(opened.get(), closes.get())
    }
}
