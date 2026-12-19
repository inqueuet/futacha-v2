package com.valoser.futacha.shared.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A lock or a permit waited for with a limit is given back once however the wait and the block end: a value, a timeout,
 * a failure of the block, a failure of the wait after the grant, a caller cancelled before the wait (the free lock is
 * taken without suspending, and the timeout's value is then dropped), and a cancel racing the grant.
 */
class WaitedLocksTest {
    /** The lock is free: it can be taken now. */
    private fun Mutex.isFree(): Boolean = tryLock().also { if (it) unlock() }

    @Test fun aCallerAlreadyCancelledLeavesTheLockAndThePermitFree() = runBlocking {
        val mutex = Mutex()
        val semaphore = Semaphore(2)
        val keyed = KeyedMutex<String>()
        var ran = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().job.cancel()
            runCatching { mutex.withLockWithin(1_000) { ran++ } }
            runCatching { semaphore.withPermitWithin(1_000) { ran++ } }
            runCatching { keyed.withLockOrNull("k", 1_000) { ran++ } }
        }
        job.join()
        assertTrue(mutex.isFree(), "the lock")
        assertEquals(2, semaphore.availablePermits, "the permits")
        assertTrue(keyed.tryWithLock("k") {} !is KeyedMutex.TryLock.Busy, "the key")
        assertEquals(0, ran, "a cancelled caller runs no block")
    }

    @Test fun aCancelRacingTheGrantNeverKeepsTheLock() = runBlocking {
        val mutex = Mutex()
        val semaphore = Semaphore(1)
        repeat(2_000) { round ->
            mutex.lock()
            semaphore.acquire()
            val waiter = launch(Dispatchers.Default) {
                mutex.withLockWithin(10_000) {}
                semaphore.withPermitWithin(10_000) {}
            }
            yield()
            // The grant and the cancel at about the same moment, on two threads.
            val releaser = launch(Dispatchers.Default) { mutex.unlock(); semaphore.release() }
            if (round % 2 == 0) delay(0)
            waiter.cancelAndJoin()
            releaser.join()
            assertTrue(mutex.isFree(), "round $round: the lock")
            assertEquals(1, semaphore.availablePermits, "round $round: the permit")
        }
    }

    /**
     * A cancel put at each step from the grant to the hand-back of the wait's value (one thread, so the order of the steps
     * is fixed; the cancel comes after 0, 1, ... of them). KeyedMutex drops a key's lock once nobody uses it, so a lock
     * lost to a cancel shows to someone waiting on that key meanwhile: that waiter must get the key at every step.
     */
    @Test fun aCancelAtEveryStepOfTheGrantLeavesTheKeyToTheNextWaiter() = runBlocking {
        var cancelsAfterTheGrant = 0
        for (steps in 0..8) {
            val keyed = KeyedMutex<String>()
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            launch { keyed.withLockOrNull("k", 10_000) { gate.await() } }
            yield()
            var granted = false
            val cancelled = launch { keyed.withLockOrNull("k", 10_000) { granted = true } }
            yield()
            val waiter = async { keyed.withLockOrNull("k", 1_000) { true } }
            yield()
            gate.complete(Unit)
            repeat(steps) { yield() }
            if (!cancelled.isCompleted) cancelsAfterTheGrant++
            cancelled.cancel()
            assertEquals(true, waiter.await(), "a cancel after $steps steps: the next waiter gets the key")
            cancelled.join()
            assertTrue(keyed.tryWithLock("k") {} !is KeyedMutex.TryLock.Busy, "after $steps steps: the key is free")
            if (granted) break
        }
        assertTrue(cancelsAfterTheGrant > 0, "some cancel came while the wait was still going")
    }

    @Test fun aCancelAtEveryStepOfTheGrantLeavesTheLockAndThePermit() = runBlocking {
        for (steps in 0..8) {
            val mutex = Mutex(locked = true)
            val semaphore = Semaphore(1, acquiredPermits = 1)
            val cancelled = launch { mutex.withLockWithin(10_000) {}; semaphore.withPermitWithin(10_000) {} }
            yield()
            mutex.unlock()
            semaphore.release()
            repeat(steps) { yield() }
            cancelled.cancelAndJoin()
            assertTrue(mutex.isFree(), "after $steps steps: the lock")
            assertEquals(1, semaphore.availablePermits, "after $steps steps: the permit")
        }
    }

    @Test fun aTimeoutGivesUpHoldingNothingAndRunsNothing() = runBlocking {
        val mutex = Mutex(locked = true)
        val semaphore = Semaphore(1, acquiredPermits = 1)
        var ran = false
        assertEquals(Waited.GaveUp, mutex.withLockWithin(20) { ran = true })
        assertEquals(Waited.GaveUp, semaphore.withPermitWithin(20) { ran = true })
        assertFalse(ran)
        mutex.unlock()
        assertTrue(mutex.isFree())
        assertEquals(0, semaphore.availablePermits, "the held permit is still the holder's, none was taken")
    }

    @Test fun aBlockThatFailsOrIsCancelledGivesBack() = runBlocking {
        val mutex = Mutex()
        val semaphore = Semaphore(1)
        assertFailsWith<IllegalStateException> { mutex.withLockWithin(1_000) { error("block") } }
        assertFailsWith<IllegalStateException> { semaphore.withPermitWithin(1_000) { error("block") } }
        assertTrue(mutex.isFree())
        assertEquals(1, semaphore.availablePermits)
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val job = launch { mutex.withLockWithin(1_000) { semaphore.withPermitWithin(1_000) { started.complete(Unit); delay(60_000) } } }
        started.await()
        job.cancelAndJoin()
        assertTrue(mutex.isFree())
        assertEquals(1, semaphore.availablePermits)
        assertEquals(Waited.Ran(7), mutex.withLockWithin(1_000) { 7 })
    }

    @Test fun aWaitThatFailsAfterTheGrantGivesItBack() = runBlocking {
        val mutex = Mutex()
        assertFailsWith<IllegalArgumentException> {
            mutex.withLockIfHad({ takeIt -> takeIt(); throw IllegalArgumentException("after the grant") }) { 1 }
        }
        assertTrue(mutex.isFree())
        assertFailsWith<CancellationException> {
            mutex.withLockIfHad({ takeIt -> takeIt(); throw CancellationException("stopped after the grant") }) { 1 }
        }
        assertTrue(mutex.isFree())
        // A wait that ends without taking gives up; one that answers null after the grant (a timeout firing just after
        // it) gives the grant back and gives up; one that answers after the grant runs the block.
        assertEquals(Waited.GaveUp, mutex.withLockIfHad({ _ -> }) { 1 })
        assertEquals(Waited.GaveUp, mutex.withLockIfHad({ takeIt -> takeIt(); null }) { 1 })
        assertTrue(mutex.isFree())
        assertEquals(Waited.Ran(2), mutex.withLockIfHad({ takeIt -> runCatching { takeIt() }.getOrNull() }) { 2 })
        assertTrue(mutex.isFree())
    }

    @Test fun aWaitTakesItsLockOnce() = runBlocking {
        val mutex = Mutex()
        assertFailsWith<IllegalStateException> { mutex.withLockIfHad({ takeIt -> takeIt(); takeIt() }) { 1 } }
        assertTrue(mutex.isFree())
    }

    @Test fun aWaitingBlockKeepsOthersOutUntilItEnds() = runBlocking {
        val mutex = Mutex()
        val inside = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val first = async { mutex.withLockWithin(1_000) { inside.complete(Unit); release.await() } }
        inside.await()
        assertEquals(Waited.GaveUp, mutex.withLockWithin(30) {})
        release.complete(Unit)
        first.await()
        assertTrue(mutex.isFree())
    }
}
