package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.ui.toshiaki.receivedOwnFileReadable
import com.valoser.futacha.shared.util.ImageData
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A share that arrives while the lock screen is shown is not read, and does not take back the picture offered before,
 * until the app is shown unlocked; a newer share meanwhile cancels it. A share of the app's own provider is read only
 * for a picture or video outside the never-shared folders.
 */
class IncomingShareUnderLockTest {
    @AfterTest fun clear() { IncomingSharedAttachment.withdrawAfterFailedShare() }

    @Test fun nothingHappensUntilTheAppIsShownUnlocked() = runBlocking {
        val earlier = ImageData(byteArrayOf(1), "earlier.png")
        IncomingSharedAttachment.offer(earlier)
        val unlocked = CompletableDeferred<Unit>()
        val asked = AtomicInteger()
        val newer = ImageData(byteArrayOf(2), "newer.png")
        val receiving = async(start = CoroutineStart.UNDISPATCHED) {
            IncomingSharedAttachment.receive(
                untilShownUnlocked = { unlocked.await() },
                allowed = { asked.incrementAndGet(); true },
                read = { asked.incrementAndGet(); newer },
            )
        }
        repeat(5) { yield() }
        assertEquals(0, asked.get(), "nothing is asked of the file under the lock")
        assertSame(earlier, IncomingSharedAttachment.pending.value, "the earlier picture stays offered")
        unlocked.complete(Unit)
        assertEquals(IncomingSharedAttachment.SHARE_RECEIVED_MESSAGE, receiving.await())
        assertEquals(2, asked.get())
        assertSame(newer, IncomingSharedAttachment.pending.value)
    }

    @Test fun aShareCancelledWhileItWaitsReadsNothingAndKeepsTheEarlierPicture() = runBlocking {
        val earlier = ImageData(byteArrayOf(1), "earlier.png")
        IncomingSharedAttachment.offer(earlier)
        val asked = AtomicInteger()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            IncomingSharedAttachment.receive(
                untilShownUnlocked = { CompletableDeferred<Unit>().await() },
                allowed = { asked.incrementAndGet(); true },
                read = { asked.incrementAndGet(); ImageData(byteArrayOf(3), "late.png") },
            )
        }
        waiting.cancel()
        assertTrue(runCatching { waiting.await() }.isFailure)
        assertEquals(0, asked.get())
        assertSame(earlier, IncomingSharedAttachment.pending.value)
    }

    @Test fun anOwnFileIsReadOnlyAsAPictureOrVideoOutsideTheNeverSharedFolders() {
        val shareable = File("/data/files/futacha/saved/a.png")
        val kept = File("/data/files/futacha/compat_post_attachments/a.png")
        val neverShared: (File) -> Boolean = { it.path.contains("/compat_post_attachments/") }
        assertTrue(receivedOwnFileReadable("image/png", shareable, neverShared))
        assertTrue(receivedOwnFileReadable("video/mp4", shareable, neverShared))
        assertFalse(receivedOwnFileReadable("image/png", kept, neverShared), "a never-shared picture")
        assertFalse(receivedOwnFileReadable("application/json", shareable, neverShared), "not a picture")
        assertFalse(receivedOwnFileReadable("image/png", null, neverShared), "no file found behind it")
        assertFalse(receivedOwnFileReadable("", shareable, neverShared), "no type")
    }

    /** The wait the app passes: suspends while the lock screen is shown, returns once the app is shown unlocked. */
    @Test fun theUnlockWaitHoldsWhileLocked() = runBlocking {
        val shown = com.valoser.futacha.shared.ui.AppShownUnlocked
        shown.resetForTest()
        try {
            val waiting = async(start = CoroutineStart.UNDISPATCHED) { shown.awaitShownUnlocked() }
            repeat(5) { yield() }
            assertFalse(waiting.isCompleted, "still locked")
            shown.report(true)
            waiting.await()
            shown.awaitShownUnlocked()
        } finally {
            shown.resetForTest()
        }
    }
}
