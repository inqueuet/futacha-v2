package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.util.WorkQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The owner of the pasteboard's files: work runs to its end, one at a time, and a failure is told. */
class FutaberPasteboardFilesTest {
    private val logged = Collections.synchronizedList(mutableListOf<String>())
    private fun files() = FutaberPasteboardFiles(
        queue = WorkQueue("pasteboard-test", maxRequests = 8),
        logFailure = { what, failure -> logged += "$what: ${failure.message}" },
    )

    /** The screen that asked goes at once (its scope is cancelled): the work still runs to its end. */
    @Test fun workRunsToItsEndWhenTheScreenThatAskedGoes() = runBlocking {
        val files = files()
        val screen = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val ended = CompletableDeferred<Unit>()
        files.runToTheEnd("write") { started.complete(Unit); release.await(); delay(10); ended.complete(Unit) }
        withTimeout(5_000) { started.await() }
        screen.cancel()
        release.complete(Unit)
        withTimeout(5_000) { ended.await() }
    }

    /** Two screens' work (an old one and its recreated one) never runs side by side, and runs in the order asked. */
    @Test fun workRunsOneAtATimeInTheOrderAsked() = runBlocking {
        val files = files()
        val order = Collections.synchronizedList(mutableListOf<String>())
        val firstRelease = CompletableDeferred<Unit>()
        val firstStarted = CompletableDeferred<Unit>()
        val done = CompletableDeferred<Unit>()
        files.runToTheEnd("old screen") { order += "old start"; firstStarted.complete(Unit); firstRelease.await(); order += "old end" }
        withTimeout(5_000) { firstStarted.await() }
        files.runToTheEnd("new screen") { order += "new start"; order += "new end"; done.complete(Unit) }
        delay(100)
        assertEquals(listOf("old start"), order.toList())
        firstRelease.complete(Unit)
        withTimeout(5_000) { done.await() }
        assertEquals(listOf("old start", "old end", "new start", "new end"), order.toList())
    }

    /** A failure is logged with what was being done, and the next work goes on. */
    @Test fun aFailureIsToldAndTheNextGoesOn() = runBlocking {
        val files = files()
        val next = CompletableDeferred<Unit>()
        files.runToTheEnd("delete a picture") { throw IOException("disk gone") }
        files.runToTheEnd("next") { next.complete(Unit) }
        withTimeout(5_000) { next.await() }
        // The log is written by the asker's coroutine once the queue answers, which may come after the next work ran.
        withTimeout(5_000) { while (logged.isEmpty()) delay(5) }
        assertEquals(listOf("delete a picture: disk gone"), logged.toList())
    }

    /** The asker's thread is free at once: it only hands the work over. */
    @Test fun theAskerIsFreeAtOnce() = runBlocking<Unit> {
        val files = files()
        val release = CompletableDeferred<Unit>()
        val began = System.nanoTime()
        files.runToTheEnd("slow") { release.await() }
        assertTrue((System.nanoTime() - began) < 1_000_000_000L)
        release.complete(Unit)
    }
}
