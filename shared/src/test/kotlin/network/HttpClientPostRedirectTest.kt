package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpBodySpec
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.RetryOwner
import com.valoser.futacha.shared.network.http.createRootOkHttpClient
import com.valoser.futacha.shared.network.http.get
import kotlinx.coroutines.runBlocking
import com.valoser.futacha.shared.network.http.testing.HttpStack
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

/** Runs the platform Futaba client (real OkHttp engine) against a local MockWebServer (10-2). */
class HttpClientPostRedirectTest {
    private val stack = HttpStack.OkHttp
    private val server = MockWebServer()

    private fun futaba(): FutachaHttp = createFutabaHttpClients(null, memoryCookies(), createRootOkHttpClient()).http

    private class Answer(val status: Int, val text: String, val finalUrl: String)

    /** Ktor's submitForm through the port: a urlencoded POST. */
    private suspend fun FutachaHttp.submitForm(url: String, vararg fields: Pair<String, String>): Answer =
        execute(HttpRequestSpec(HttpMethodName.POST, url, body = HttpBodySpec.Form(fields.toList()))) {
            Answer(it.status, it.body.readUtf8(), it.finalUrl)
        }

    private fun serve(handler: (RecordedRequest) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = handler(request)
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    private val base get() = "http://127.0.0.1:${server.port}"

    private fun redirect(code: Int, location: String, vararg cookies: String) = MockResponse.Builder()
        .code(code).addHeader("Location", location)
        .apply { cookies.forEach { addHeader("Set-Cookie", it) } }
        .build()

    private fun status(code: Int) = MockResponse.Builder().code(code).build()

    @AfterTest fun tearDown() = server.close()

    @Test fun postAnswered302IsFollowedOnceWithBodylessGetCarryingCookies() = runBlocking {
        var followedMethod: String? = null
        var followedContentType: String? = "not reached"
        var followedBodySize = -1L
        var followedCookie: String? = null
        serve { r ->
            when (r.url.encodedPath) {
                "/futaba.php" -> redirect(302, "res/123.htm", "posted=yes; Path=/")
                "/res/123.htm" -> {
                    followedMethod = r.method
                    followedContentType = r.headers["Content-Type"]
                    followedBodySize = r.bodySize
                    followedCookie = r.headers["Cookie"]
                    MockResponse.Builder().code(200).body("ok").build()
                }
                else -> status(404)
            }
        }
        val client = futaba()
        try {
            val response = client.submitForm("$base/futaba.php?guid=on", "com" to "本文")
            assertEquals(200, response.status)
            assertEquals("ok", response.text)
            assertTrue(response.finalUrl.endsWith("/res/123.htm"))
            assertEquals("GET", followedMethod)
            assertNull(followedContentType)
            assertEquals(0L, followedBodySize)
            assertEquals("posted=yes", followedCookie)
        } finally { }
    }

    // F4-1: the platform client's read retry used to resend the POST (with its
    // body) when the GET it was redirected to answered 5xx: a duplicate reply.
    @Test fun postWhoseRedirectedGetAnswers5xxIsSentExactlyOnce() = runBlocking {
        val posts = AtomicInteger()
        val gets = AtomicInteger()
        serve { r ->
            when (r.url.encodedPath) {
                "/futaba.php" -> { if (r.method == "POST") posts.incrementAndGet(); redirect(302, "res/123.htm") }
                "/res/123.htm" -> { gets.incrementAndGet(); status(503) }
                else -> status(404)
            }
        }
        val client = futaba()
        try {
            val response = client.submitForm("$base/futaba.php?guid=on", "com" to "本文")
            assertEquals(503, response.status)
            assertEquals(1, posts.get())
            // The redirected GET itself is still an automatically retried read.
            assertEquals(3, gets.get())
        } finally { }
    }

    // S4-1: the URL names may.2chan.net to a string check but Ktor sends it to the host before `\`.
    @Test fun platformClientRefusesABackslashAuthorityBypass() = runBlocking {
        val hits = AtomicInteger()
        serve { hits.incrementAndGet(); status(200) }
        val client = futaba()
        try {
            assertFailsWith<AmbiguousRequestUrlException> {
                client.get("$base\\@may.2chan.net/b/res/1.htm") { it.status }
            }
            assertEquals(0, hits.get())
            assertEquals(200, client.get("$base/b/res/1.htm") { it.status })
            assertEquals(1, hits.get())
        } finally { }
    }

    @Test fun postAnswered307IsNotResent() = runBlocking {
        val posts = AtomicInteger()
        serve { posts.incrementAndGet(); redirect(307, "/futaba.php") }
        val client = futaba()
        try {
            val response = client.submitForm("$base/futaba.php", "com" to "x")
            assertEquals(307, response.status)
            assertEquals(1, posts.get())
        } finally { }
    }

    @Test fun redirectLoopStopsAtTheSendLimit() = runBlocking {
        val hits = AtomicInteger()
        serve { hits.incrementAndGet(); redirect(302, "/loop") }
        val client = futaba()
        try {
            assertTooManySends(stack) {
                client.get("$base/loop", retry = RetryOwner.Caller) { it.status }
            }
            assertTrue(hits.get() in 1..20, "hits=${hits.get()}")
        } finally { }
    }

    @Test fun postRedirectedIntoALoopStopsAtTheSendLimitWithoutResendingThePost() = runBlocking {
        val posts = AtomicInteger()
        val hits = AtomicInteger()
        serve { r ->
            hits.incrementAndGet()
            when (r.url.encodedPath) {
                "/futaba.php" -> posts.incrementAndGet()
                // Each hop after the POST must be a body-less GET, never the form again.
                else -> if (r.method != "GET" || r.bodySize > 0) posts.incrementAndGet()
            }
            redirect(302, "/loop")
        }
        val client = futaba()
        try {
            assertTooManySends(stack) {
                client.submitForm("$base/futaba.php", "com" to "x")
            }
            assertEquals(1, posts.get())
            assertEquals(MAX_SENDS_PER_CALL, hits.get())
        } finally { }
    }
}
