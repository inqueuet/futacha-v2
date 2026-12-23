package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.LastingWork
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A toshiaki store write runs to its end when the screen that asked goes away, and its failure is told. */
class ToshiakiStoreWorkTest {
    @Test
    fun aWriteGoesOnAfterTheScreenThatAskedIsGone() = runBlocking<Unit> {
        val lasting = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val written = CompletableDeferred<String>()
        val work = ToshiakiStoreWork(LastingWork.onTheTestsScope(lasting), "Test", defaultMessage = "保存に失敗しました") {}
        // The screen's own scope asks for the write and is then cancelled (the screen left).
        val screen = launch(Dispatchers.Default) {
            work.launchTold("write") { started.complete(Unit); release.await(); written.complete("saved") }
        }
        withTimeout(5_000) { started.await() }
        screen.cancelAndJoin()
        release.complete(Unit)
        assertEquals("saved", withTimeout(5_000) { written.await() })
        lasting.coroutineContext[Job]?.cancel()
    }

    @Test
    fun aWriteTheAppMakesGoesOnWhenItsWaiterIsCancelledAndAFailureIsNotThrown() = runBlocking<Unit> {
        val lasting = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val written = CompletableDeferred<String>()
        val told = mutableListOf<String>()
        val work = ToshiakiStoreWork(LastingWork.onTheTestsScope(lasting), "Test", defaultMessage = "言わない") { told += it }
        // A patrol (or a restarted effect) waits for its write and is cancelled while it waits.
        val loop = launch(Dispatchers.Default) {
            work.persist("timestamps") { started.complete(Unit); release.await(); written.complete("saved") }
        }
        withTimeout(5_000) { started.await() }
        loop.cancelAndJoin()
        release.complete(Unit)
        assertEquals("saved", withTimeout(5_000) { written.await() })
        // A failure is logged for the app's own work: the waiter goes on, and nothing is told to the person.
        work.persist("broken") { error("full") }
        assertEquals(emptyList(), told)
        lasting.coroutineContext[Job]?.cancel()
    }

    @Test
    fun aFailureIsToldWithTheCallersWordsOrTheDefaultOnes() = runBlocking<Unit> {
        val lasting = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val told = mutableListOf<String>()
        val work = ToshiakiStoreWork(LastingWork.onTheTestsScope(lasting), "Test", defaultMessage = "設定の保存に失敗しました") {
            synchronized(told) { told += it }
        }
        work.launchTold("own words", "NGの保存に失敗しました") { error("full") }.join()
        work.launchTold("default words") { error("gone") }.join()
        assertEquals(listOf("NGの保存に失敗しました: full", "設定の保存に失敗しました: gone"), synchronized(told) { told.toList() })
        work.launchUnasked("a scroll position") { error("full") }.join()
        assertEquals(2, synchronized(told) { told.size }, "nobody asked for it, nobody is told")
        lasting.coroutineContext[Job]?.cancel()
    }

    @Test
    fun theDroppedListClosedDuringADeleteStaysClosed() {
        assertNull(toshiakiDroppedListAfterDelete(shown = null, left = listOf("left")))
        assertEquals(listOf("left"), toshiakiDroppedListAfterDelete(shown = listOf("old", "left"), left = listOf("left")))
    }
}
