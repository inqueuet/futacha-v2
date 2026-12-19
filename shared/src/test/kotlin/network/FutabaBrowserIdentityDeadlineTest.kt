package com.valoser.futacha.shared.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The browser answers on the main thread, which may be stuck: every caller waits at most the deadline, callers share one
 * ask without a lock, an ask that does not end keeps the only place (a next one is refused at once), and an answer that
 * comes after the browser was replaced is not kept.
 */
class FutabaBrowserIdentityDeadlineTest {
    private val agent = "Mozilla/5.0 (Linux; Android 15; wv) Mobile Safari/537.36"

    private class Browser(val answer: suspend () -> String) : PostingBrowser {
        val asked = AtomicInteger()
        override suspend fun userAgent(): String { asked.incrementAndGet(); return answer() }
        override suspend fun evaluate(pageUrl: String, html: String, script: String) = ""
    }

    /** Stuck where a stop is not seen: the main thread inside WebSettings.getDefaultUserAgent. */
    private fun stuckBrowser(release: CountDownLatch, value: String = agent) = Browser {
        release.await(60, TimeUnit.SECONDS)
        value
    }

    private val threads = Executors.newFixedThreadPool(8)

    @AfterTest fun reset() {
        threads.shutdownNow()
        FutabaBrowserIdentity.resetForTest()
    }

    private fun now() = System.nanoTime() / 1_000_000

    @Test fun callersAtOnceShareOneAsk() {
        val gate = CompletableDeferred<Unit>()
        val browser = Browser { gate.await(); agent }
        FutabaBrowserIdentity.resetForTest(browser)
        val answers = List(8) { threads.submit<String?> { FutabaBrowserIdentity.userAgentBlocking() } }
        Thread.sleep(200)
        gate.complete(Unit)
        assertTrue(answers.all { it.get(10, TimeUnit.SECONDS) == agent })
        assertEquals(1, browser.asked.get())
    }

    @Test fun aBrowserThatNeverAnswersFreesEveryCallerAtTheDeadlineAndHoldsOnePlace() {
        val release = CountDownLatch(1)
        val browser = stuckBrowser(release)
        FutabaBrowserIdentity.resetForTest(browser)
        val started = now()
        val answers = List(6) { threads.submit<String?> { FutabaBrowserIdentity.userAgentBlocking() } }
        answers.forEach { assertNull(it.get(USER_AGENT_TIMEOUT_MILLIS + 3_000, TimeUnit.MILLISECONDS)) }
        val took = now() - started
        assertTrue(took < USER_AGENT_TIMEOUT_MILLIS + 2_000, "took $took ms")
        assertEquals(1, browser.asked.get())
        assertEquals(1, FutabaBrowserIdentity.unansweredForTest())
        // The stuck ask still holds the place: a new ask is refused at once, without asking the browser again.
        val again = now()
        assertNull(FutabaBrowserIdentity.userAgentBlocking())
        assertTrue(now() - again < 1_000, "a refusal waited ${now() - again} ms")
        assertEquals(1, browser.asked.get())
        release.countDown()
        runBlocking { withTimeout(5_000) { while (FutabaBrowserIdentity.unansweredForTest() != 0) delay(10) } }
        // Once it ended, the next caller asks again (the late answer of a timed-out ask is not taken as kept).
        assertEquals(agent, FutabaBrowserIdentity.userAgentBlocking())
    }

    @Test fun aCutOffAnswerIsNotKeptAndTheNextCallerAsksAgain() {
        val calls = AtomicInteger()
        val browser = Browser { if (calls.incrementAndGet() == 1) throw java.io.IOException("renderer gone") else agent }
        FutabaBrowserIdentity.resetForTest(browser)
        assertNull(FutabaBrowserIdentity.userAgentBlocking())
        assertEquals(agent, FutabaBrowserIdentity.userAgentBlocking())
        assertEquals(agent, FutabaBrowserIdentity.userAgentBlocking())
        assertEquals(2, browser.asked.get())
    }

    @Test fun aLateAnswerAfterTheBrowserWasReplacedIsNotKept() {
        val release = CountDownLatch(1)
        FutabaBrowserIdentity.resetForTest(stuckBrowser(release, "old agent"))
        val first = threads.submit<String?> { FutabaBrowserIdentity.userAgentBlocking() }
        Thread.sleep(200)
        val newer = Browser { "new agent" }
        FutabaBrowserIdentity.resetForTest(newer)
        release.countDown()
        first.get(USER_AGENT_TIMEOUT_MILLIS + 3_000, TimeUnit.MILLISECONDS)
        runBlocking { withTimeout(5_000) { while (FutabaBrowserIdentity.unansweredForTest() != 0) delay(10) } }
        assertEquals("new agent", FutabaBrowserIdentity.userAgentBlocking())
        assertEquals("new agent", runBlocking { FutabaBrowserIdentity.userAgent() })
    }

    @Test fun aPostToABrowserThatNeverAnswersFailsAtTheDeadlineInsteadOfGoingOutAsSomethingElse() = runBlocking {
        val release = CountDownLatch(1)
        val unregistered = stuckBrowser(release)
        val started = now()
        val result = FutabaBrowserIdentity.userAgentFor(unregistered)
        assertTrue(result.isFailure)
        assertTrue(now() - started < USER_AGENT_TIMEOUT_MILLIS + 2_000)
        release.countDown()
        withTimeout(5_000) { while (FutabaBrowserIdentity.unansweredForTest() != 0) delay(10) }
        FutabaBrowserIdentity.resetForTest(Browser { agent })
        val registered = FutabaBrowserIdentity.userAgentFor(Browser { "other" })
        assertEquals("other", registered.getOrThrow())
    }
}
