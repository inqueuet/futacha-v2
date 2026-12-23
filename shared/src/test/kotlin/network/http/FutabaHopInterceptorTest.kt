package com.valoser.futacha.shared.network.http

import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.network.StoredCookie
import com.valoser.futacha.shared.media.transport.isRetryableImageConnectionFailure
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 10-4: what the OkHttp hop interceptor adds over the 9-6 pins (per-hop timeout, retries, cookie transactions). */
class FutabaHopInterceptorTest {
    private val server = MockWebServer()

    @AfterTest fun tearDown() = server.close()

    private fun serve(handler: (RecordedRequest) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = handler(request)
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    private val base get() = "http://127.0.0.1:${server.port}"
    private fun storage() = PersistentCookieStorage(InMemoryFileSystem(), "cookies.json")
    private fun get(url: String, retry: RetryOwner = RetryOwner.Client) = HttpRequestSpec(HttpMethodName.GET, url, retry = retry)

    private fun http(interceptor: FutabaHopInterceptor) =
        OkHttpFutachaHttp(rootOkHttpBuilder().addInterceptor(interceptor).build())

    @Test fun theRequestTimeoutCountsPerHopNotForTheWholeCall() = runBlocking {
        // Three hops of 250 ms each pass a 400 ms per-hop limit (750 ms in all).
        serve { r ->
            val b = MockResponse.Builder().headersDelay(250, TimeUnit.MILLISECONDS)
            when (r.url.encodedPath) {
                "/a" -> b.code(302).addHeader("Location", "/b").build()
                "/b" -> b.code(302).addHeader("Location", "/c").build()
                else -> b.body("ok").build()
            }
        }
        val h = http(FutabaHopInterceptor(null, defaultHopTimeoutMillis = 400))
        assertEquals("ok", h.execute(get("$base/a")) { it.readBytesCapped(10).decodeToString() })
    }

    /** A cookie save that fails closes the response it read the cookies from (it was saved before the response's try). */
    @Test fun aCookieSaveThatFailsClosesTheResponse() {
        serve { MockResponse.Builder().addHeader("Set-Cookie", "a=b; Path=/").body("ok").build() }
        val closed = AtomicInteger()
        val failingSave = object : CookieStore {
            override suspend fun cookiesFor(url: String): List<StoredCookie> = emptyList()
            override fun snapshotFor(url: String): List<StoredCookie> = emptyList()
            override suspend fun save(requestUrl: String, setCookieHeaders: List<String>, transaction: Long?) =
                throw IllegalStateException("the cookie file could not be written")
        }
        // After the hop interceptor: what it gets back records its close.
        val recordsClose = okhttp3.Interceptor { chain ->
            val response = chain.proceed(chain.request())
            val body = response.body
            response.newBuilder().body(object : okhttp3.ResponseBody() {
                override fun contentType() = body.contentType()
                override fun contentLength() = body.contentLength()
                override fun source() = body.source()
                override fun close() { closed.incrementAndGet(); body.close() }
            }).build()
        }
        val h = OkHttpFutachaHttp(rootOkHttpBuilder().addInterceptor(FutabaHopInterceptor(failingSave)).addInterceptor(recordsClose).build())
        assertFailsWith<IOException> { runBlocking { h.execute(get("$base/set")) { it.status } } }
        assertEquals(1, closed.get(), "the response was closed once")
    }

    @Test fun aHopOverTheRequestTimeoutFails() {
        serve { MockResponse.Builder().headersDelay(2, TimeUnit.SECONDS).body("late").build() }
        val h = http(FutabaHopInterceptor(null, defaultHopTimeoutMillis = 300, retryDelayMillis = { 1L }))
        val start = System.nanoTime()
        assertFailsWith<IOException> { runBlocking { h.execute(get("$base/slow")) { it.status } } }
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2), "failed by the hop timeout, not the server")
    }

    @Test fun aFailedReadIsRetriedTwiceUnlessTheCallerRetries() = runBlocking {
        val sends = AtomicInteger()
        serve { sends.incrementAndGet(); MockResponse.Builder().code(503).build() }
        val h = http(FutabaHopInterceptor(null, retryDelayMillis = { 1L }))
        assertEquals(503, h.execute(get("$base/x")) { it.status })
        assertEquals(3, sends.get())
        sends.set(0)
        assertEquals(503, h.execute(get("$base/x", RetryOwner.Caller)) { it.status })
        assertEquals(1, sends.get())
    }

    @Test fun cookiesStayInsideTheirTransactionAndHandoverHeadersNeverLeave() = runBlocking {
        val cookies = mutableListOf<String?>()
        serve { r ->
            cookies += r.headers["Cookie"]
            assertNull(r.headers["X-Futacha-Cookie-Transaction"])
            assertNull(r.headers["X-Futacha-Retry-Owner"])
            MockResponse.Builder().addHeader("Set-Cookie", "posttime=1; Path=/").body("ok").build()
        }
        // 10-9: the port only (the Ktor facade over the same OkHttpClient goes with Ktor).
        run {
            cookies.clear()
            val jar = storage()
            val ok = rootOkHttpBuilder().futabaUse(jar).build()
            val port = OkHttpFutachaHttp(ok)
            suspend fun fetch() = port.execute(get("$base/p")) { "ok" }
            // A failed transaction drops what it received; a second request inside it already sends it.
            runCatching {
                jar.commitOnSuccess {
                    fetch()
                    fetch()
                    error("posting failed")
                }
            }
            assertEquals(listOf(null, "posttime=1"), cookies)
            assertTrue(jar.listCookies().isEmpty())
            jar.commitOnSuccess { fetch() }
            assertEquals(listOf("posttime"), jar.listCookies().map { it.name })
        }
    }

    @Test fun anImageRedirectToAScriptIsRefusedAndNotRetried() = runBlocking {
        FakeHttp(HttpStack.OkHttp, okHttp = { imageUse(null) }) { r ->
            if (r.url.endsWith(".jpg")) respond("", 302, mapOf("Location" to "/b/futaba.php?mode=del")) else respond("x")
        }.use { f ->
            val e = assertFailsWith<ImageRedirectRejectedException> { f.http.execute(get("https://may.2chan.net/b/src/1.jpg")) { it.status } }
            assertFalse(isRetryableImageConnectionFailure(e))
            assertEquals(1, f.requests.size)
        }
    }

    // Audit 27: the pause before an automatic retry slept on an OkHttp dispatcher thread, holding one of the host's
    // five call slots for seconds. Through the port it is now waited out by the coroutine, with no call running.
    @Test fun thePauseBeforeARetryHoldsNoOkHttpCall() = runBlocking {
        val sends = AtomicInteger()
        serve { if (sends.incrementAndGet() == 1) MockResponse.Builder().code(503).build() else MockResponse.Builder().body("ok").build() }
        val ok = rootOkHttpBuilder().addInterceptor(FutabaHopInterceptor(null, retryDelayMillis = { 1_500L })).build()
        val port = OkHttpFutachaHttp(ok)
        val result = async(Dispatchers.IO) { port.execute(get("$base/x")) { it.readBytesCapped(10).decodeToString() } }
        val waitStarted = System.nanoTime()
        while (sends.get() < 1 && System.nanoTime() - waitStarted < TimeUnit.SECONDS.toNanos(5)) Thread.sleep(10)
        Thread.sleep(500)
        assertEquals(1, sends.get(), "still in the pause")
        assertEquals(0, ok.dispatcher.runningCallsCount(), "no OkHttp call is held during the pause")
        assertEquals("ok", result.await())
        assertEquals(2, sends.get())
    }

    @Test fun cancellingDuringThePauseSendsNoRetry() = runBlocking {
        val sends = AtomicInteger()
        serve { sends.incrementAndGet(); MockResponse.Builder().code(503).build() }
        val port = http(FutabaHopInterceptor(null, retryDelayMillis = { 2_000L }))
        val job = launch(Dispatchers.IO) { port.execute(get("$base/x")) { it.status } }
        val waitStarted = System.nanoTime()
        while (sends.get() < 1 && System.nanoTime() - waitStarted < TimeUnit.SECONDS.toNanos(5)) Thread.sleep(10)
        Thread.sleep(200)
        job.cancelAndJoin()
        Thread.sleep(2_200)
        assertEquals(1, sends.get())
    }

    @Test fun aRetryAfterARedirectKeepsTheFinalUrlAndTheSendLimit() = runBlocking {
        val sends = AtomicInteger()
        serve { r ->
            sends.incrementAndGet()
            when (r.url.encodedPath) {
                "/a" -> MockResponse.Builder().code(302).addHeader("Location", "/b").build()
                else -> MockResponse.Builder().code(503).build()
            }
        }
        val port = http(FutabaHopInterceptor(null, retryDelayMillis = { 5L }))
        val (status, finalUrl) = port.execute(get("$base/a")) { it.status to it.finalUrl }
        assertEquals(503, status)
        assertTrue(finalUrl.endsWith("/b"))
        // One redirect, then the hop and its two retries: as before the wait moved to the caller.
        assertEquals(4, sends.get())
    }

    /** An OkHttp cancel does not interrupt the thread: the pause looks at the cancel, and frees the thread within moments. */
    @Test fun aCancelDuringALongPauseFreesTheThreadAtOnce() {
        val sends = AtomicInteger()
        serve { sends.incrementAndGet(); MockResponse.Builder().code(503).build() }
        val ok = rootOkHttpBuilder().addInterceptor(FutabaHopInterceptor(null, retryDelayMillis = { 61_000L })).build()
        val call = ok.newCall(okhttp3.Request.Builder().url("$base/x").build())
        val ended = java.util.concurrent.CompletableFuture<Throwable?>()
        val thread = Thread { ended.complete(runCatching { call.execute().close() }.exceptionOrNull()) }.apply { start() }
        val waitStarted = System.nanoTime()
        while (sends.get() < 1 && System.nanoTime() - waitStarted < TimeUnit.SECONDS.toNanos(5)) Thread.sleep(10)
        Thread.sleep(100)
        val cancelledAt = System.nanoTime()
        call.cancel()
        val failure = ended.get(5, TimeUnit.SECONDS)
        val tookMillis = (System.nanoTime() - cancelledAt) / 1_000_000L
        thread.join(1_000)
        assertTrue(failure is IOException, "the call fails as cancelled: $failure")
        assertTrue(tookMillis < 1_000L, "the thread was freed $tookMillis ms after the cancel")
        assertEquals(1, sends.get())
    }

    @Test fun okHttpUsedDirectlyStillRetriesAfterAPause() {
        val sends = AtomicInteger()
        serve { if (sends.incrementAndGet() == 1) MockResponse.Builder().code(503).build() else MockResponse.Builder().body("ok").build() }
        val ok = rootOkHttpBuilder().addInterceptor(FutabaHopInterceptor(null, retryDelayMillis = { 5L })).build()
        ok.newCall(okhttp3.Request.Builder().url("$base/x").build()).execute().use { assertEquals(200, it.code) }
        assertEquals(2, sends.get())
    }

    // SEC-01: a RuntimeException out of the interceptor was rethrown by OkHttp on its dispatcher thread for an enqueued
    // call, killing the process. A malformed Location (URLBuilder.takeFrom throws) must fail the call as an IOException.
    @Test fun aMalformedRedirectLocationFailsTheCallAsAnIOException() {
        serve { MockResponse.Builder().code(302).addHeader("Location", "http://127.0.0.1:abc/x").build() }
        val ok = rootOkHttpBuilder().addInterceptor(FutabaHopInterceptor(null, retryDelayMillis = { 1L })).build()
        assertFailsWith<IOException> { ok.newCall(okhttp3.Request.Builder().url("$base/a").build()).execute().close() }
        assertFailsWith<IOException> { runBlocking { http(FutabaHopInterceptor(null, retryDelayMillis = { 1L })).execute(get("$base/a")) { it.status } } }
    }

    // SEC-01: a stored cookie value OkHttp refuses in a request header (control or non-ASCII characters) made every
    // request to its host throw. Such a value is skipped on send; the call and the other cookies go through.
    @Test fun aStoredCookieWithAnUnsendableValueIsSkippedOnSend() {
        val received = mutableListOf<String?>()
        serve { r -> received += r.headers["Cookie"]; MockResponse.Builder().body("ok").build() }
        val store = object : CookieStore {
            private val all = listOf(
                StoredCookie(name = "bad", value = "a\u0001b", domain = "127.0.0.1", path = "/"),
                StoredCookie(name = "wide", value = "\u00e9", domain = "127.0.0.1", path = "/"),
                StoredCookie(name = "good", value = "1\t2", domain = "127.0.0.1", path = "/"),
            )
            override suspend fun cookiesFor(url: String) = all
            override suspend fun save(requestUrl: String, setCookieHeaders: List<String>, transaction: Long?) = Unit
            override fun snapshotFor(url: String) = all
        }
        val ok = rootOkHttpBuilder().addInterceptor(FutabaHopInterceptor(store)).build()
        ok.newCall(okhttp3.Request.Builder().url("$base/p").build()).execute().use { assertEquals(200, it.code) }
        assertEquals(listOf<String?>("good=1\t2"), received)
    }

    // SEC-01: a Set-Cookie value with non-ASCII or (URI-decoded) control characters is not stored, so it can never be
    // sent back; the next request to the host still works.
    @Test fun aSetCookieValueWithUnsendableCharactersIsNotStored() = runBlocking {
        val received = mutableListOf<String?>()
        serve { r ->
            received += r.headers["Cookie"]
            MockResponse.Builder()
                .addHeaderLenient("Set-Cookie", "wide=\u00e9; Path=/")
                .addHeader("Set-Cookie", "enc=%01; \$x-enc=URI_ENCODING; Path=/")
                .addHeader("Set-Cookie", "ok=1; Path=/")
                .body("ok").build()
        }
        val jar = storage()
        val ok = rootOkHttpBuilder().futabaUse(jar).build()
        repeat(2) { ok.newCall(okhttp3.Request.Builder().url("$base/p").build()).execute().use { assertEquals(200, it.code) } }
        assertEquals(listOf("ok"), jar.listCookies().map { it.name })
        assertEquals(listOf(null, "ok=1"), received)
    }
}
