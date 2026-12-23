package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.ui.LastingWork
import java.util.Collections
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

/**
 * ふたちゃ's writes of a thread's page to its tab ([inFutachaThreadTabTurn]): leaving the thread never cuts one, and a page a
 * newer one replaced lands before the newer one's write, never after it.
 */
class FutachaThreadTabTurnTest {
    private val lasting = LastingWork.onTheTestsScope(CoroutineScope(SupervisorJob() + Dispatchers.Default))

    /** The thread's effect is cancelled while its write runs (the thread left): the write still ends. */
    @Test
    fun aWriteGoesOnWhenTheThreadIsLeft() = runBlocking {
        val running = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val written = CompletableDeferred<Unit>()
        val screen = CoroutineScope(Job() + Dispatchers.Default)
        screen.launch {
            val _ = inFutachaThreadTabTurn(lasting) { running.complete(Unit); release.await(); written.complete(Unit) }
        }
        withTimeout(WAIT_MILLIS) { running.await() }
        screen.cancel()
        // The screen's work has ended (its cancel reached everything it holds) before the record may go on.
        withTimeout(WAIT_MILLIS) { screen.coroutineContext[Job]!!.join() }
        release.complete(Unit)
        withTimeout(WAIT_MILLIS) { written.await() }
    }

    /**
     * An older page's write is under way when a newer page asks (the older effect is cancelled as the newer starts): the
     * newer writes after the older ended, so the newer page is the one that stays.
     */
    @Test
    fun aNewerPageWritesAfterTheOlderOneEnded() = runBlocking {
        val order = Collections.synchronizedList(mutableListOf<String>())
        val running = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val older = CoroutineScope(Job() + Dispatchers.Default)
        older.launch { val _ = inFutachaThreadTabTurn(lasting) { running.complete(Unit); release.await(); order += "older" } }
        withTimeout(WAIT_MILLIS) { running.await() }
        older.cancel()
        val newer = async(Dispatchers.Default) { inFutachaThreadTabTurn(lasting) { order += "newer" } }
        delay(SETTLE_MILLIS)
        release.complete(Unit)
        withTimeout(WAIT_MILLIS) { newer.await() }
        assertEquals(listOf("older", "newer"), order.toList())
    }

    private companion object {
        const val WAIT_MILLIS = 10_000L
        const val SETTLE_MILLIS = 100L
    }
}
