package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.HttpResponseView
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.*
import kotlin.test.*

private val GET = HttpRequestSpec(HttpMethodName.GET, "https://example.com")

private suspend fun HttpResponseView.text(): String =
    withContext(Dispatchers.IO) { body.readUtf8() }

class HttpBoardApiHeaderTimeoutTest {
    @Test fun stalledHeadersLeaveTimeForAnotherAttempt() = runBlocking {
        var attempts = 0
        // The fake answers on an OkHttp thread: a stalled answer waits for [stall] instead of awaitCancellation().
        val stall = CompletableDeferred<Unit>()
        val client = FakeHttp(HttpStack.OkHttp) { if (++attempts == 1) { stall.await(); respond("") } else respond("ok") }
        try {
            val body = withHttpBoardApiRetry("headers-test", 5_000, 2, 0, overallBudgetMillis = 5_000) {
                client.http.executeWithHeaderTimeout(GET, 50) { it.text() }
            }
            assertEquals("ok", body)
            assertEquals(2, attempts)
        } finally { stall.complete(Unit); client.close() }
    }

    @Test fun receivedHeadersDisableTheHeaderDeadlineForBodyProcessing() = runBlocking {
        val client = FakeHttp(HttpStack.OkHttp) { respond("ok") }
        try {
            val body = client.http.executeWithHeaderTimeout(GET, 100) {
                delay(200)
                it.text()
            }
            assertEquals("ok", body)
        } finally { client.close() }
    }

    @Test fun aSlowServerStillAnswersTheFirstRequestAfterTheHedgeDelay() = runBlocking {
        // Every request needs 300 ms for headers: a 150 ms header deadline failed
        // both attempts, the hedge keeps the first request and succeeds.
        var requests = 0
        val client = FakeHttp(HttpStack.OkHttp) { requests += 1; delay(300); respond("ok") }
        try {
            val body = withHttpBoardApiRetry("hedge-test", 2_000, 2, 0, overallBudgetMillis = 2_000) {
                executeWithHeaderHedge(150, client.http, GET) { it.text() }
            }
            assertEquals("ok", body)
            assertEquals(2, requests)
        } finally { client.close() }
    }

    @Test fun aStalledFirstRequestIsReplacedByTheHedge() = runBlocking {
        var requests = 0
        val stall = CompletableDeferred<Unit>()
        val client = FakeHttp(HttpStack.OkHttp) { if (++requests == 1) { stall.await(); respond("") } else respond("ok") }
        try {
            val body = withTimeout(5_000) {
                executeWithHeaderHedge(50, client.http, GET) { it.text() }
            }
            assertEquals("ok", body)
            assertEquals(2, requests)
        } finally { stall.complete(Unit); client.close() }
    }

    @Test fun aFailureBeforeTheHedgeDelayIsReportedWithoutASecondRequest() = runBlocking {
        var requests = 0
        val client = FakeHttp(HttpStack.OkHttp) { requests += 1; throw java.io.IOException("reset") }
        try {
            val error = assertFailsWith<java.io.IOException> {
                executeWithHeaderHedge(5_000, client.http, GET) { it.text() }
            }
            assertEquals("reset", error.message)
            assertEquals(1, requests)
        } finally { client.close() }
    }

    @Test fun whenBothRequestsFailTheLaterFailureIsThrown() = runBlocking {
        var requests = 0
        val client = FakeHttp(HttpStack.OkHttp) {
            val index = ++requests
            if (index == 1) { delay(300); throw java.io.IOException("first") }
            delay(400)
            throw java.io.IOException("second")
        }
        try {
            val error = assertFailsWith<java.io.IOException> {
                executeWithHeaderHedge(50, client.http, GET) { it.text() }
            }
            assertEquals("second", error.message)
            assertEquals(2, requests)
        } finally { client.close() }
    }
}
