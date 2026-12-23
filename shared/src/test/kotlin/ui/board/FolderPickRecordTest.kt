package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.ui.LastingWork
import com.valoser.futacha.shared.util.WorkQueue
import com.valoser.futacha.shared.util.WorkQueueFull
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A picked folder's record as a setting ([recordFolderPickInTurn]): leaving the screen never cuts it, a newer pick asked
 * before its turn makes it record nothing, and the newest folder is the one that stays.
 */
class FolderPickRecordTest {
    private val lasting = LastingWork.onTheTestsScope(CoroutineScope(SupervisorJob() + Dispatchers.Default))

    /** The screen's scope is cancelled while the record runs (the settings closed): the folder is still recorded. */
    @Test
    fun aRecordGoesOnWhenTheScreenGoes() = runBlocking {
        val queue = WorkQueue("folder-test", 8)
        val running = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val recorded = CompletableDeferred<String>()
        val screen = CoroutineScope(Job() + Dispatchers.Default)
        screen.launch {
            val _ = recordFolderPickInTurn(lasting, queue, stillWanted = { true }) {
                running.complete(Unit)
                release.await()
                recorded.complete("picked")
            }
        }
        withTimeout(WAIT_MILLIS) { running.await() }
        screen.cancel()
        // The screen's work has ended (its cancel reached everything it holds) before the record may go on.
        withTimeout(WAIT_MILLIS) { screen.coroutineContext[Job]!!.join() }
        release.complete(Unit)
        assertEquals("picked", withTimeout(WAIT_MILLIS) { recorded.await() })
    }

    /**
     * Three picks, each asked while the one before it records: the one already recording ends (it may have written), the
     * one a newer pick replaced before its turn records nothing, and the newest records last.
     */
    @Test
    fun aPickReplacedBeforeItsTurnRecordsNothingAndTheNewestLandsLast() = runBlocking {
        val queue = WorkQueue("folder-test", 8)
        val latest = AtomicInteger(0)
        val recorded = Collections.synchronizedList(mutableListOf<String>())
        val firstRunning = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fun pick(name: String, @com.valoser.futacha.shared.util.OutlivesTheScreen record: suspend () -> Unit) =
            latest.incrementAndGet().let { number ->
                async(Dispatchers.Default) { recordFolderPickInTurn(lasting, queue, stillWanted = { latest.get() == number }) { record(); recorded += name } }
            }
        val first = pick("first") { firstRunning.complete(Unit); release.await() }
        withTimeout(WAIT_MILLIS) { firstRunning.await() }
        val second = pick("second") {}
        // The second has its place in the queue before the third is asked.
        delay(SETTLE_MILLIS)
        val third = pick("third") {}
        delay(SETTLE_MILLIS)
        release.complete(Unit)
        assertEquals(true, withTimeout(WAIT_MILLIS) { first.await() }.getOrThrow())
        assertEquals(false, withTimeout(WAIT_MILLIS) { second.await() }.getOrThrow())
        assertEquals(true, withTimeout(WAIT_MILLIS) { third.await() }.getOrThrow())
        assertEquals(listOf("first", "third"), recorded.toList())
    }

    /** With the queue full, a record is refused at once and records nothing: a failed answer, never a wait. */
    @Test
    fun aFullQueueRefusesAtOnce() = runBlocking {
        val queue = WorkQueue("folder-test", 1)
        val running = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var secondRan = false
        val first = async(Dispatchers.Default) {
            recordFolderPickInTurn(lasting, queue, stillWanted = { true }) { running.complete(Unit); release.await() }
        }
        withTimeout(WAIT_MILLIS) { running.await() }
        val second = withTimeout(WAIT_MILLIS) { recordFolderPickInTurn(lasting, queue, stillWanted = { true }) { secondRan = true } }
        assertIs<WorkQueueFull>(second.exceptionOrNull())
        release.complete(Unit)
        assertTrue(withTimeout(WAIT_MILLIS) { first.await() }.getOrThrow())
        assertEquals(false, secondRan)
    }

    private companion object {
        const val WAIT_MILLIS = 10_000L
        const val SETTLE_MILLIS = 100L
    }
}
