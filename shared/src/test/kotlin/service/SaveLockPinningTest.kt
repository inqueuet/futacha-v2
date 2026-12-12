package com.valoser.futacha.shared.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import com.valoser.futacha.shared.repository.ThreadStorageLockRegistry

/**
 * Phase 14 stage 1, design 3-10: what the save locks do today, pinned before 11-S7 (stage 4) merges the per-key locks
 * into one KeyedMutex and 11-D8 (stage 6) moves the registries. The saves run in a screen's scope; closing the screen
 * cancels it. A save already writing (its writes are NonCancellable) must still keep the next save of the same key
 * out until it has finished, and a cancelled save must not leave the key locked.
 */
class SaveLockPinningTest {
    private val events = Collections.synchronizedList(mutableListOf<String>())

    @Test fun aClosedScreensSaveStillKeepsTheNextSaveOfTheSameKeyOut() = runBlocking {
        val screen = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val writing = CompletableDeferred<Unit>()
        val finishWrite = CompletableDeferred<Unit>()
        screen.launch {
            ThreadStorageLockRegistry.withStorageLock("pin-close") {
                withContext(NonCancellable) {
                    events += "first starts"
                    writing.complete(Unit)
                    finishWrite.await()
                    events += "first ends"
                }
            }
        }
        writing.await()
        screen.cancel() // the screen closes while the first save writes
        val next = launch(Dispatchers.Default) {
            ThreadStorageLockRegistry.withStorageLock("pin-close") { events += "second runs" }
        }
        kotlinx.coroutines.delay(200)
        assertEquals(listOf("first starts"), events.toList(), "the next save waits while the first one writes")
        finishWrite.complete(Unit)
        withTimeout(5_000) { next.join() }
        assertEquals(listOf("first starts", "first ends", "second runs"), events.toList())
    }

    @Test fun aSaveCancelledWhileWaitingDoesNotLeaveTheKeyLocked() = runBlocking {
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = launch(Dispatchers.Default) {
            ThreadStorageLockRegistry.withStorageLock("pin-wait") { holding.complete(Unit); release.await() }
        }
        holding.await()
        val waiting = launch(Dispatchers.Default) {
            ThreadStorageLockRegistry.withStorageLock("pin-wait") { events += "cancelled waiter ran" }
        }
        kotlinx.coroutines.delay(100)
        waiting.cancelAndJoin() // its screen closed before it got the lock
        release.complete(Unit)
        first.join()
        withTimeout(5_000) { ThreadStorageLockRegistry.withStorageLock("pin-wait") { events += "later save ran" } }
        assertEquals(listOf("later save ran"), events.toList())
    }

    @Test fun aSaveThatFailsReleasesTheKey() = runBlocking {
        val failed = runCatching { ThreadStorageLockRegistry.withStorageLock("pin-fail") { error("disk full") } }
        assertTrue(failed.isFailure)
        withTimeout(5_000) { ThreadStorageLockRegistry.withStorageLock("pin-fail") { events += "next save ran" } }
        assertEquals(listOf("next save ran"), events.toList())
    }

    @Test fun theTimedVariantGivesUpWithoutRunningAndLeavesTheHolderAlone() = runBlocking {
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = launch(Dispatchers.Default) {
            ThreadStorageLockRegistry.withStorageLock("pin-timed") { holding.complete(Unit); release.await(); events += "holder ends" }
        }
        holding.await()
        val result = ThreadStorageLockRegistry.withStorageLockOrNull("pin-timed", waitTimeoutMillis = 50) { events += "timed ran"; 1 }
        assertEquals(null, result)
        release.complete(Unit)
        first.join()
        assertEquals(1, ThreadStorageLockRegistry.withStorageLockOrNull("pin-timed", waitTimeoutMillis = 1_000) { 1 })
        assertEquals(listOf("holder ends"), events.toList())
    }

    @Test fun blankKeysShareOneLock() = runBlocking {
        // A blank storage id is "thread": two blank-key saves never overlap.
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = launch(Dispatchers.Default) {
            ThreadStorageLockRegistry.withStorageLock(" ") { holding.complete(Unit); release.await(); events += "blank 1 ends" }
        }
        holding.await()
        val second = launch(Dispatchers.Default) { ThreadStorageLockRegistry.withStorageLock("") { events += "blank 2 runs" } }
        kotlinx.coroutines.delay(100)
        assertEquals(emptyList(), events.toList())
        release.complete(Unit)
        first.join(); second.join()
        assertEquals(listOf("blank 1 ends", "blank 2 runs"), events.toList())
    }

    @Test fun zipSavesOfTheSameKeyRunOneAfterAnotherEvenWhenTheFirstScreenCloses() = runBlocking {
        val screen = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val writing = CompletableDeferred<Unit>()
        val finishWrite = CompletableDeferred<Unit>()
        screen.launch {
            ZipResumeLocks.withLock("pin-zip") {
                withContext(NonCancellable) { events += "zip 1 starts"; writing.complete(Unit); finishWrite.await(); events += "zip 1 ends" }
            }
        }
        writing.await()
        screen.cancel()
        val next = launch(Dispatchers.Default) { ZipResumeLocks.withLock("pin-zip") { events += "zip 2 runs" } }
        val other = launch(Dispatchers.Default) { ZipResumeLocks.withLock("pin-zip-other") { events += "other zip runs" } }
        withTimeout(5_000) { other.join() }
        kotlinx.coroutines.delay(100)
        assertEquals(listOf("zip 1 starts", "other zip runs"), events.toList(), "another key does not wait; the same key does")
        finishWrite.complete(Unit)
        withTimeout(5_000) { next.join() }
        assertEquals(listOf("zip 1 starts", "other zip runs", "zip 1 ends", "zip 2 runs"), events.toList())
    }
}
