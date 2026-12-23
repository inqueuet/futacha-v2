package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.testing.NeverCalled
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule

/** Phase 14 stage 4 (11-S7): one lock per key, and no key left behind once its users are gone. */
class KeyedMutexTest {
    @get:Rule val never = NeverCalled()

    @Test fun oneKeyRunsOneAtATimeAndOtherKeysDoNotWait() = runBlocking {
        val locks = KeyedMutex<String>()
        val inside = AtomicInteger(); var most = 0
        val held = CompletableDeferred<Unit>()
        val other = CompletableDeferred<Unit>()
        val first = launch { locks.withLock("a") { held.complete(Unit); other.await() } }
        held.await()
        // Another key goes ahead while "a" is held.
        assertEquals(7, locks.withLock("b") { 7 })
        val waiters = (1..5).map {
            async { locks.withLock("a") { most = maxOf(most, inside.incrementAndGet()); yield(); inside.decrementAndGet() } }
        }
        other.complete(Unit)
        first.join(); waiters.forEach { it.await() }
        assertEquals(1, most)
        assertEquals(emptySet(), locks.keysInUse())
    }

    @Test fun aTimedWaitGivesNullAndLeavesNothing() = runBlocking {
        val locks = KeyedMutex<String>()
        val held = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val holder = launch { locks.withLock("a") { held.complete(Unit); release.await() } }
        held.await()
        assertNull(locks.withLockOrNull("a", timeoutMillis = 20) { 1 })
        release.complete(Unit); holder.join()
        assertEquals(2, locks.withLockOrNull("a", timeoutMillis = 20) { 2 })
        assertEquals(emptySet(), locks.keysInUse())
    }

    @Test fun tryingABusyKeyDoesNotWait() = runBlocking {
        val locks = KeyedMutex<String>()
        val held = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val holder = launch { locks.withLock("a") { held.complete(Unit); release.await() } }
        held.await()
        assertEquals(KeyedMutex.TryLock.Busy, locks.tryWithLock("a") { 1 })
        assertEquals(KeyedMutex.TryLock.Ran(3), locks.tryWithLock("b") { 3 })
        release.complete(Unit); holder.join()
        assertEquals(KeyedMutex.TryLock.Ran(4), locks.tryWithLock("a") { 4 })
        assertEquals(emptySet(), locks.keysInUse())
    }

    @Test fun aWaiterCancelledOrFailingLeavesNothing() = runBlocking {
        val locks = KeyedMutex<String>()
        val held = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val holder = launch { locks.withLock("a") { held.complete(Unit); release.await() } }
        held.await()
        val waiter = launch { locks.withLock("a") { never("never runs") } }
        yield()
        waiter.cancelAndJoin()
        release.complete(Unit); holder.join()
        val failure = runCatching { locks.withLock("a") { error("boom") } }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(emptySet(), locks.keysInUse())
    }
}
