package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.get
import com.valoser.futacha.shared.network.http.testing.BothStacksTest
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.ui.toshiaki.fetchCompatPostNetworkInfo
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.Source
import okio.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A body read of an answer says which statuses it takes ([BodyStatuses], no default). A read of successes only refuses
 * any other status before a byte of the body is read; a read of any status gives the body whatever the status.
 */
class BodyStatusesTest(stack: HttpStack) : BothStacksTest(stack) {
    /** A body that counts the bytes taken from it. */
    private class CountingSource(text: String) : Source {
        private val inner = Buffer().writeUtf8(text)
        var read = 0L
        override fun read(sink: Buffer, byteCount: Long): Long = inner.read(sink, byteCount).also { if (it > 0) read += it }
        override fun timeout(): Timeout = Timeout.NONE
        override fun close() = Unit
    }

    @Test fun aReadOfSuccessesOnlyRefusesEveryOtherStatusBeforeReading() = runBlocking {
        for (status in listOf(200, 201, 204, 299, 300, 304, 404, 429, 500, 503)) {
            val body = CountingSource("short1")
            FakeHttp(stack) { respondStream(body, status = status) }.use { fake ->
                val text = runCatching {
                    fake.http.get("https://example.com/") { readBoundedHttpResponseText(it, BodyStatuses.SuccessOnly, 1024) }
                }
                if (status in 200..299) {
                    assertEquals("short1", text.getOrThrow(), "HTTP $status")
                } else {
                    val failure = text.exceptionOrNull()
                    assertTrue(failure is HttpStatusException && failure.status == status, "HTTP $status: $failure")
                    assertEquals(0L, body.read, "HTTP $status: the body was read")
                }
            }
            // And the bytes form the same.
            FakeHttp(stack) { respond("short1", status = status) }.use { fake ->
                val bytes = runCatching {
                    fake.http.get("https://example.com/") { readBoundedHttpResponseBytes(it, BodyStatuses.SuccessOnly, 1024) }
                }
                assertEquals(status in 200..299, bytes.isSuccess, "HTTP $status bytes: $bytes")
            }
        }
    }

    @Test fun aReadOfAnyStatusGivesTheBody() = runBlocking {
        for (status in listOf(200, 404, 503)) {
            FakeHttp(stack) { respond("why: busy", status = status) }.use { fake ->
                val text = fake.http.get("https://example.com/") {
                    readBoundedHttpResponseText(it, BodyStatuses.AnyStatus("the test reads every status"), 1024)
                }
                assertEquals("why: busy", text, "HTTP $status")
            }
        }
    }

    /**
     * The network information asked of the post screen: a failure's short body that looks like a host name (a 503's
     * "abc123") is never taken as the host; the next service is asked. Before, the first service's failure body was used.
     */
    @Test fun aFailureBodyIsNeverTakenForTheHostName() = runBlocking {
        val failures = listOf(503, 404, 500, 302)
        for (status in failures) {
            FakeHttp(stack) { request ->
                if ("ipinfo" in request.url) respond("abc123", status = status) else respond("198.51.100.7")
            }.use { fake ->
                val info = fetchCompatPostNetworkInfo(fake.http, "test")
                assertFalse("abc123" in info, "HTTP $status: $info")
                assertTrue("198.51.100.7" in info, "HTTP $status, then the next service: $info")
            }
            FakeHttp(stack) { respond("abc123", status = status) }.use { fake ->
                val info = fetchCompatPostNetworkInfo(fake.http, "test")
                assertFalse("abc123" in info, "HTTP $status from both: $info")
            }
        }
        FakeHttp(stack) { respond("host-1.example.net") }.use { fake ->
            assertTrue("host-1.example.net" in fetchCompatPostNetworkInfo(fake.http, "test"))
        }
    }
}
