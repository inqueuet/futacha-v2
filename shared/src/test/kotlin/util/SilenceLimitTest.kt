package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.OkHttpFutachaHttp
import com.valoser.futacha.shared.network.http.readBytesCapped
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [withSilenceLimitOrNull] itself, and the two places that tell it: the parsing threads and every request's bytes. */
class SilenceLimitTest {
    private suspend fun heard() = currentCoroutineContext()[SilenceLimit]!!.heard()

    @Test fun silenceEndsItAtTheLimit() = runTest {
        assertNull(withSilenceLimitOrNull(4_000) { awaitCancellation() })
        assertEquals(4_000, currentTime)
    }

    @Test fun aPageThatKeepsArrivingIsNeverGivenUp() = runTest {
        assertEquals("whole", withSilenceLimitOrNull(4_000) { repeat(20) { delay(3_900); heard() }; "whole" })
        assertEquals(78_000, currentTime)
    }

    @Test fun silenceAfterSomethingArrivedCountsAnew() = runTest {
        assertNull(withSilenceLimitOrNull(4_000) { delay(3_000); heard(); awaitCancellation() })
        assertEquals(7_000, currentTime)
    }

    @Test fun parsingAndTheWaitForItsTurnAreNotCounted() = runBlocking {
        // Both parsing threads are taken for 300 ms, then the page's own parse takes 300 ms more: six limits' worth.
        val others = List(2) { launch(AppDispatchers.parsing) { Thread.sleep(300) } }
        assertEquals("parsed", withSilenceLimitOrNull(100) { withContext(AppDispatchers.parsing) { Thread.sleep(300); "parsed" } })
        others.forEach { it.join() }
    }

    @Test fun silenceAfterTheParsingStillEndsIt() = runBlocking {
        val ended = withTimeout(10_000) { withSilenceLimitOrNull(100) { withContext(AppDispatchers.parsing) { Thread.sleep(50) }; awaitCancellation() } }
        assertNull(ended)
    }

    @Test fun aLimitCalledFromTheParsingThreadsStillEnds() = runBlocking {
        // The watch's own turns on those threads are no work of the page.
        val ended = withTimeout(10_000) { withContext(AppDispatchers.parsing) { withSilenceLimitOrNull(100) { withContext(Dispatchers.IO) { awaitCancellation() } } } }
        assertNull(ended)
    }

    @Test fun whatTheInnerLimitHearsReachesTheOuterOne() = runTest {
        assertEquals("whole", withSilenceLimitOrNull(4_000) {
            withSilenceLimitOrNull(5_000) { repeat(5) { delay(3_900); heard() }; "whole" }
        })
    }

    @Test fun theInnerLimitsEndIsNotTheOuters() = runTest {
        assertEquals("next", withSilenceLimitOrNull(10_000) { withSilenceLimitOrNull(4_000) { awaitCancellation() } ?: "next" })
        // The outer one's end goes through the inner one as a cancel, and is null only outside.
        assertNull(withSilenceLimitOrNull(4_000) { withSilenceLimitOrNull(10_000) { awaitCancellation() }; "not reached" })
    }

    @Test fun aCancelOfTheCallerStaysACancel() = runTest {
        var given: Any? = "nothing"
        val work = launch { given = withSilenceLimitOrNull(4_000) { awaitCancellation() } }
        delay(1_000)
        work.cancelAndJoin()
        assertEquals("nothing", given)
        assertEquals(1_000, currentTime)
    }

    @Test fun failuresAndTheBlocksOwnCancelsGoOn() = runTest {
        assertFailsWith<IllegalStateException> { withSilenceLimitOrNull(4_000) { error("failed") } }
        assertFailsWith<CancellationException> { withSilenceLimitOrNull(4_000) { throw CancellationException("left") } }
        assertNull(withSilenceLimitOrNull<String?>(4_000) { null })
    }

    /** Taken for a cancel, the end of a limit inside left the catalog loading for ever. */
    @Test fun theEndOfATimeLimitInsideIsAFailureAndTheCallersOwnIsNot() = runTest {
        assertFailsWith<SilenceLimitException> { withSilenceLimit(1_000) { withTimeout(10) { kotlinx.coroutines.awaitCancellation() } } }
        val callers = assertFailsWith<kotlinx.coroutines.TimeoutCancellationException> {
            withTimeout(10) { withSilenceLimit(1_000) { kotlinx.coroutines.awaitCancellation() } }
        }
        assertFalse(callers.message.isNullOrBlank())
    }

    /** Work that ends without a wait gives its answer in the same turn: a screen drew once more for every load under a limit. */
    @Test fun anAnswerThatIsThereTakesNoTurnOfTheCallersThread() = runTest {
        val turns = mutableListOf<String>()
        val caller = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            turns += withSilenceLimit(1_000) { "answer" }
            turns += withSilenceLimitOrNull(1_000) { "answer or null" }!!
        }
        turns += "the caller's thread goes on"
        caller.join()
        assertEquals(listOf("answer", "answer or null", "the caller's thread goes on"), turns)
        // The watch left nothing waiting for the limit.
        assertEquals(0L, testScheduler.currentTime)
        testScheduler.advanceUntilIdle()
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test fun theWorkIsEndedBeforeTheLimitAnswers() = runTest {
        var ended = false
        assertNull(withSilenceLimitOrNull(4_000) { try { awaitCancellation() } finally { ended = true } })
        assertTrue(ended)
    }

    /** One answer over a real socket, its body in [pieces] with [gapMillis] before each; then silent for good when [hang]. */
    private fun <T> served(pieces: Int, gapMillis: Long, hang: Boolean, use: suspend (String) -> T): T = ServerSocket(0).use { server ->
        val done = CompletableDeferred<Unit>()
        val serving = thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    while (!input.readLine().isNullOrEmpty()) Unit
                    val out = socket.getOutputStream()
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: ${pieces * 10 + if (hang) 10 else 0}\r\n\r\n".toByteArray()); out.flush()
                    repeat(pieces) { Thread.sleep(gapMillis); out.write(ByteArray(10)); out.flush() }
                    runBlocking { done.await() }
                }
            }
        }
        try { runBlocking { use("http://127.0.0.1:${server.localPort}/") } } finally { done.complete(Unit); serving.join(5_000) }
    }

    private suspend fun fetched(url: String): Int = OkHttpFutachaHttp(OkHttpClient()).execute(HttpRequestSpec(HttpMethodName.GET, url)) { it.readBytesCapped(1_000).size }

    @Test fun aSlowRealBodyThatKeepsComingIsReadWhole() {
        // 1.2 s in all under a limit of 600 ms: only a gap that long would end it.
        assertEquals(80, served(pieces = 8, gapMillis = 150, hang = false) { url -> withContext(Dispatchers.Default) { withSilenceLimitOrNull(600) { fetched(url) } } })
    }

    @Test fun aRealBodyThatStopsPartWayIsGivenUp() {
        assertNull(served(pieces = 2, gapMillis = 50, hang = true) { url -> withTimeout(10_000) { withContext(Dispatchers.Default) { withSilenceLimitOrNull(300) { fetched(url) } } } })
    }

    @Test fun aHundredCancelsRacingTheEndLeaveOneAnswerEach() = runBlocking(Dispatchers.Default) {
        repeat(100) { round ->
            val answer = async { withSilenceLimitOrNull(1) { delay(round % 3L); "done" } }.await()
            assertFalse(answer != null && answer != "done")
        }
    }
}
