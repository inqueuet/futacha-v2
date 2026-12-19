package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.get
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Ktor's plain get() buffers the whole body before returning, so head-only
 * reads and size limits have to run on a streamed response. These bodies never
 * end: a buffering implementation would never return.
 */
class HttpBoardApiStreamingTest {
    private val fakes = mutableListOf<FakeHttp>()
    private val released = CountDownLatch(1)

    @AfterTest fun stopBodies() {
        released.countDown()
        fakes.forEach { it.close() }
    }

    /**
     * A body that starts with [prefix] and then never ends: [next] gives each following piece, or null for a body
     * that stalls (it waits until the test ends). It runs on the reading thread, so a pause in [next] is a slow server.
     */
    private fun endlessClient(prefix: String, next: () -> ByteArray?): FakeHttp {
        val body = object : okio.Source {
            private var pending = prefix.encodeToByteArray()
            override fun read(sink: okio.Buffer, byteCount: Long): Long {
                while (pending.isEmpty()) {
                    pending = next() ?: run {
                        released.await(30, TimeUnit.SECONDS)
                        throw IOException("stalled body released")
                    }
                }
                val n = minOf(byteCount, pending.size.toLong()).toInt()
                sink.write(pending, 0, n)
                pending = pending.copyOfRange(n, pending.size)
                return n.toLong()
            }
            override fun timeout() = okio.Timeout.NONE
            override fun close() {}
        }
        return FakeHttp(HttpStack.OkHttp) { respondStream(body, status = 200) }.also { fakes += it }
    }

    private fun request(mode: HttpBoardApiTextReadMode) = HttpBoardApiTextGetRequest(
        url = "https://may.2chan.net/b/res/1.htm",
        referer = null,
        errorLabel = "thread",
        maxResponseSize = 1_000_000L,
        readMode = mode,
        maxLines = 3
    )

    private suspend fun get(client: FakeHttp, request: HttpBoardApiTextGetRequest, maxBytes: Int = 1_000_000) =
        executeHttpBoardApiTextGet(
            client = client.http,
            request = request,
            userAgent = "test",
            accept = "*/*",
            acceptLanguage = "ja",
            readSmallResponseSummary = { null },
            readResponseBodyAsString = { response ->
                readHttpBoardApiResponseBodyAsString(response, maxBytes, 8_192, 3, 10L, 10_000L)
            },
            readResponseHeadAsString = { response, maxLines ->
                readHttpBoardApiResponseHeadAsString(response, maxLines, maxBytes, 8_192, 3, 10L, 10_000L)
            }
        )

    @Test
    fun headReadReturnsAfterTheFirstLinesOfAnEndlessBody(): Unit = runBlocking {
        val client = endlessClient("line1\nline2\nline3\nline4\n") { null }
        try {
            val head = withTimeout(5_000) { get(client, request(HttpBoardApiTextReadMode.HEAD)) }
            assertTrue(head.startsWith("line1\nline2"), head)
        } finally { client.close() }
    }

    @Test
    fun bodyLimitStopsAnOversizedStreamWhileReceiving(): Unit = runBlocking {
        val chunk = ByteArray(64 * 1024) { 'a'.code.toByte() }
        val client = endlessClient("") { chunk }
        try {
            withTimeout(10_000) {
                assertFailsWith<NetworkException> { get(client, request(HttpBoardApiTextReadMode.BODY), maxBytes = 256 * 1024) }
            }
        } finally { client.close() }
    }

    @Test
    fun readBudgetExpiryIsANetworkFailureNotACancellation(): Unit = runBlocking {
        // A body that keeps trickling never trips the idle timeout, only the total budget.
        val client = endlessClient("") {
            Thread.sleep(20)
            byteArrayOf('a'.code.toByte())
        }
        try {
            val failure = withTimeout(5_000) {
                client.http.get("https://example.com/slow") { response ->
                    runCatching { readBoundedHttpResponseBytes(response, BodyStatuses.SuccessOnly, 1_000_000, totalTimeoutMillis = 200L) }
                        .exceptionOrNull()
                }
            }
            assertTrue(failure is NetworkException, "was $failure")
            assertTrue(failure.cause is IOException, "cause was ${failure.cause}")
        } finally { client.close() }
    }

    @Test
    fun prefixReadReturnsCompleteLinesFromAnEndlessBody(): Unit = runBlocking {
        val line = "<input type=\"hidden\" name=\"chrenc\" value=\"文字\">\n".encodeToByteArray()
        val client = endlessClient("") { line }
        try {
            val prefix = withTimeout(5_000) {
                client.http.get("https://may.2chan.net/b/res/1.htm") { response ->
                    readHttpBoardApiResponsePrefixAsString(response, 1_000, 256, 3, 10L, 5_000L)
                }
            }
            assertTrue(prefix.length <= 1_000)
            assertTrue(prefix.endsWith("\n"), prefix)
            assertTrue(prefix.lines().filter { it.isNotEmpty() }.all { it == line.decodeToString().trimEnd() }, prefix)
        } finally { client.close() }
    }
}
