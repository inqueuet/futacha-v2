package com.valoser.futacha.shared.state

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The store locks deadlocked when the holder had to resume on a dispatcher that was not running (a paused Compose
 * test clock, a blocked main thread) while another caller blocked on the store. With [withLockOnIo] the holder
 * finishes and unlocks on IO, so the blocked caller gets the lock.
 */
@OptIn(ExperimentalCoroutinesApi::class, kotlinx.coroutines.DelicateCoroutinesApi::class)
class AppStateLockSupportTest {
    @Test fun aHolderStartedOnAStalledDispatcherStillReleasesTheLock() {
        val mutex = Mutex()
        val stalled = newSingleThreadContext("stalled")
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        try {
            CoroutineScope(stalled).launch { mutex.withLockOnIo { entered.countDown(); delay(100) } }
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            // The holder's own dispatcher stops running (as the paused test clock does).
            stalled.executor.execute { unblock.await() }
            runBlocking { withTimeout(5_000) { mutex.withLockOnIo { } } }
        } finally {
            unblock.countDown()
            stalled.close()
        }
    }

    @Test fun editsTakeTheLockInTheOrderTheyWereMade() = runBlocking {
        val mutex = Mutex()
        val order = java.util.Collections.synchronizedList(mutableListOf<Int>())
        mutex.lock()
        val jobs = (1..20).map { i -> launch { mutex.withLockOnIo { order += i } } }
        mutex.unlock()
        jobs.forEach { it.join() }
        kotlin.test.assertEquals((1..20).toList(), order.toList())
    }
}
