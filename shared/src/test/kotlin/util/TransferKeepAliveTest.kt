package com.valoser.futacha.shared.util

import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Phase 14 11-D6: the job that keeps the process unfrozen waits exactly for the running downloads. */
class TransferKeepAliveTest {
    @AfterTest fun reset() { TransferKeepAlive.install {} }

    @Test fun aRunningTransferEnqueuesTheJobWhichWaitsForItsEnd() = runBlocking {
        var enqueued = 0
        TransferKeepAlive.install { enqueued++ }
        val download = Job()
        assertSame(download, TransferKeepAlive.started(download))
        assertEquals(1, enqueued)
        assertTrue(TransferKeepAlive.isRunning())

        val waiting = async { TransferKeepAlive.awaitAll(); "done" }
        yield()
        assertFalse(waiting.isCompleted)
        download.complete()
        assertEquals("done", waiting.await())
        assertFalse(TransferKeepAlive.isRunning())
    }

    @Test fun theJobWaitsForEveryTransferWhicheverEndsFirst() = runBlocking {
        val voice = Job()
        val model = Job()
        TransferKeepAlive.started(voice)
        TransferKeepAlive.started(model)
        val waiting = async { TransferKeepAlive.awaitAll() }
        yield()
        model.complete()
        yield()
        assertFalse(waiting.isCompleted)
        assertTrue(TransferKeepAlive.isRunning())
        voice.cancel()
        waiting.await()
        assertFalse(TransferKeepAlive.isRunning())
    }

    @Test fun aTransferStartedWhileWaitingIsWaitedForToo() = runBlocking {
        val first = Job()
        TransferKeepAlive.started(first)
        val waiting = async { TransferKeepAlive.awaitAll() }
        yield()
        val second = Job()
        TransferKeepAlive.started(second)
        first.complete()
        yield()
        assertFalse(waiting.isCompleted)
        second.complete()
        waiting.await()
    }

    @Test fun withNoTransferTheJobEndsAtOnceAndAFinishedOneEnqueuesNothing() = runBlocking {
        var enqueued = 0
        TransferKeepAlive.install { enqueued++ }
        TransferKeepAlive.started(Job().apply { complete() })
        assertEquals(0, enqueued)
        TransferKeepAlive.awaitAll()
        assertFalse(TransferKeepAlive.isRunning())
    }

    @Test fun aFailingEnqueueDoesNotStopTheTransfer() {
        TransferKeepAlive.install { error("WorkManager is not ready") }
        val download = Job()
        TransferKeepAlive.started(download)
        assertTrue(download.isActive)
        download.complete()
    }

    /** A registration that throws is recorded and tried once more while the transfer runs; the transfer is not restarted. */
    @Test fun aRegistrationThatThrowsIsRecordedAndTriedOnceMore() {
        var attempts = 0
        TransferKeepAlive.install { attempts++; error("WorkManager is not ready") }
        val download = Job()
        TransferKeepAlive.started(download)
        assertEquals(2, attempts, "tried again once, not in a loop")
        assertEquals("WorkManager is not ready", TransferKeepAlive.lastRegistrationFailure?.message)
        assertTrue(download.isActive)
        download.complete()
    }

    /** The system's registration failing later is recorded too, and registered again while the transfer runs. */
    @Test fun aRegistrationThatFailsLaterIsRecordedAndTriedOnceMore() {
        val later = mutableListOf<(Throwable?) -> Unit>()
        TransferKeepAlive.install { onResult -> later += onResult }
        val download = Job()
        TransferKeepAlive.started(download)
        assertEquals(1, later.size)
        kotlin.test.assertNull(TransferKeepAlive.lastRegistrationFailure)
        later[0](IllegalStateException("database full"))
        assertEquals("database full", TransferKeepAlive.lastRegistrationFailure?.message)
        assertEquals(2, later.size, "registered again")
        // The second one failing too is recorded, with no third.
        later[1](IllegalStateException("still full"))
        assertEquals(2, later.size)
        assertEquals("still full", TransferKeepAlive.lastRegistrationFailure?.message)
        download.complete()
        // A finished transfer is not registered for again.
        later[0](IllegalStateException("late"))
        assertEquals(2, later.size)
    }

    /** The registration again (a call into WorkManager) runs outside the lock that records a result (2026-12-15). */
    @Test fun theRegistrationAgainRunsOutsideTheResultLock() {
        val resultLock = runCatching {
            TransferKeepAlive::class.java.getDeclaredField("resultLock").apply { isAccessible = true }.get(TransferKeepAlive)
        }.getOrNull()
        val heldAtCall = mutableListOf<Boolean>()
        TransferKeepAlive.install { onResult ->
            heldAtCall += Thread.holdsLock(TransferKeepAlive) || (resultLock != null && Thread.holdsLock(resultLock))
            if (heldAtCall.size == 1) onResult(IllegalStateException("database full"))
        }
        val download = Job()
        TransferKeepAlive.started(download)
        download.complete()
        assertEquals(listOf(false, false), heldAtCall, "registered, then registered again, each with no lock held")
    }

    @Test fun aRegistrationThatWorksClearsTheLastFailure() {
        TransferKeepAlive.install { error("the system is not ready") }
        val first = Job()
        TransferKeepAlive.started(first)
        first.complete()
        TransferKeepAlive.install { onResult -> onResult(null) }
        val second = Job()
        TransferKeepAlive.started(second)
        kotlin.test.assertNull(TransferKeepAlive.lastRegistrationFailure)
        second.complete()
    }

    /** Both tries failing at once: the last failure stays recorded (it was cleared as the first call returned). */
    @Test fun twoRegistrationsFailingAtOnceLeaveTheLastFailureRecorded() {
        var calls = 0
        TransferKeepAlive.install { onResult -> calls++; onResult(IllegalStateException("fail$calls")) }
        val download = Job()
        try {
            TransferKeepAlive.started(download)
            assertEquals(2, calls)
            assertEquals("fail2", TransferKeepAlive.lastRegistrationFailure?.message)
        } finally {
            download.cancel()
        }
    }

    /** A registration that failed later, then a second one that worked: the failure is cleared by the success. */
    @Test fun aRetryThatWorksAfterALaterFailureClearsIt() {
        val later = mutableListOf<(Throwable?) -> Unit>()
        TransferKeepAlive.install { onResult -> later += onResult }
        val download = Job()
        try {
            TransferKeepAlive.started(download)
            later[0](IllegalStateException("database full"))
            assertEquals(2, later.size)
            later[1](null)
            kotlin.test.assertNull(TransferKeepAlive.lastRegistrationFailure)
        } finally {
            download.cancel()
        }
    }

    /** An older registration's failure that arrives after a newer one worked is not recorded, and registers nothing. */
    @Test fun anOlderFailureArrivingLateIsNotRecorded() {
        val later = mutableListOf<(Throwable?) -> Unit>()
        TransferKeepAlive.install { onResult -> later += onResult }
        val first = Job()
        val second = Job()
        try {
            TransferKeepAlive.started(first)
            TransferKeepAlive.started(second)
            later[1](null)
            later[0](IllegalStateException("late"))
            kotlin.test.assertNull(TransferKeepAlive.lastRegistrationFailure)
            assertEquals(2, later.size, "nothing registered again for the stale failure")
        } finally {
            first.cancel()
            second.cancel()
        }
    }
}
