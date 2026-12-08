package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.FutabaHopInterceptor
import com.valoser.futacha.shared.network.http.HttpBodySpec
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.get
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.network.web.HttpMethod
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Engine-independent check of the redirect cap every platform client installs (the OkHttp hop interceptor). */
class HttpRedirectLimitTest {
    private val stack = HttpStack.OkHttp
    private val methods = java.util.Collections.synchronizedList(mutableListOf<HttpMethod>())

    /** The hop interceptor (redirects and read retries of the platform factories). */
    private fun client(handler: suspend FakeHttpScope.(FakeRequest) -> FakeResponse): FakeHttp = FakeHttp(stack, okHttp = {
        addInterceptor(FutabaHopInterceptor(null, retryDelayMillis = { 1L }))
    }) { methods += HttpMethod.parse(it.method); handler(it) }

    private class Answer(val status: Int, val text: String)

    /** Ktor's submitForm: a urlencoded POST. */
    private suspend fun FakeHttp.submitForm(url: String, vararg fields: Pair<String, String>): Answer =
        http.execute(HttpRequestSpec(HttpMethodName.POST, url, body = HttpBodySpec.Form(fields.toList()))) {
            Answer(it.status, it.body.readUtf8())
        }

    private suspend fun FakeHttp.getText(url: String): String = http.get(url) { it.body.readUtf8() }

    private fun loopingClient(okAfter: Int = Int.MAX_VALUE) = client {
        if (methods.size > okAfter) respond("ok") else respond("", 302, mapOf("Location" to "/loop"))
    }

    /** POST answered 302; the redirected GET answers 500 for the first [failingGets] GETs. */
    private fun postRedirectingToFailingGetClient(failingGets: Int) = client { request ->
        when {
            request.method == "POST" -> respond("", 302, mapOf("Location" to "/b/res/1.htm"))
            methods.count { it == HttpMethod.Get } <= failingGets -> respond("busy", 500)
            else -> respond("ok")
        }
    }

    @Test fun getRedirectLoopFailsAfterTheSendLimit() = runBlocking {
        val client = loopingClient()
        try {
            assertTooManySends(stack) { client.getText("https://may.2chan.net/loop") }
            assertEquals(MAX_SENDS_PER_CALL, methods.size)
            assertEquals(20, MAX_SENDS_PER_CALL)
        } finally { client.close() }
    }

    @Test fun postFollowedAsGetIntoALoopAlsoStopsAtTheSendLimit() = runBlocking {
        val client = loopingClient()
        try {
            assertTooManySends(stack) {
                client.submitForm("https://may.2chan.net/b/futaba.php", "com" to "x")
            }
            assertEquals(MAX_SENDS_PER_CALL, methods.size)
            assertEquals(listOf(HttpMethod.Post), methods.filter { it == HttpMethod.Post })
        } finally { client.close() }
    }

    @Test fun postFollowedAsGetThroughAFurtherRedirectNeverResendsThePost() = runBlocking {
        val client = loopingClient(okAfter = 3)
        try {
            assertEquals("ok", client.submitForm("https://may.2chan.net/b/futaba.php", "com" to "x").text)
            assertEquals(listOf(HttpMethod.Post, HttpMethod.Get, HttpMethod.Get, HttpMethod.Get), methods)
        } finally { client.close() }
    }

    // F4-1: the retry used to see the redirected GET's 5xx, judge it safe and
    // resend its own sub-request, the POST with its body: P,G,P,G,P,G.
    @Test fun postWhoseRedirectedGetKeepsAnswering5xxIsSentExactlyOnce() = runBlocking {
        val client = postRedirectingToFailingGetClient(failingGets = Int.MAX_VALUE)
        try {
            val response = client.submitForm("https://may.2chan.net/b/futaba.php", "com" to "x")
            assertEquals(500, response.status)
            assertEquals(1, methods.count { it == HttpMethod.Post })
            assertEquals(listOf(HttpMethod.Post, HttpMethod.Get, HttpMethod.Get, HttpMethod.Get), methods)
        } finally { client.close() }
    }

    @Test fun postWhoseRedirectedGetRecoversAfterA5xxRetriesOnlyTheGet() = runBlocking {
        val client = postRedirectingToFailingGetClient(failingGets = 1)
        try {
            val response = client.submitForm("https://may.2chan.net/b/futaba.php", "com" to "x")
            assertEquals("ok", response.text)
            assertEquals(listOf(HttpMethod.Post, HttpMethod.Get, HttpMethod.Get), methods)
        } finally { client.close() }
    }

    @Test fun getAnswering5xxIsStillRetried() = runBlocking {
        val client = postRedirectingToFailingGetClient(failingGets = 2)
        try {
            assertEquals("ok", client.getText("https://may.2chan.net/b/res/1.htm"))
            assertEquals(listOf(HttpMethod.Get, HttpMethod.Get, HttpMethod.Get), methods)
        } finally { client.close() }
    }

    @Test fun ordinaryRedirectChainsBelowTheLimitStillSucceed() = runBlocking {
        val client = loopingClient(okAfter = MAX_SENDS_PER_CALL - 1)
        try {
            assertEquals("ok", client.getText("https://may.2chan.net/loop"))
            assertEquals(MAX_SENDS_PER_CALL, methods.size)
        } finally { client.close() }
    }
}
