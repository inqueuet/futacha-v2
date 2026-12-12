package com.valoser.futacha

import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_MAX_RESPONSE_BYTES
import com.valoser.futacha.shared.classic.ArchiveReportResponse
import com.valoser.futacha.shared.classic.NormalizedArchiveThread
import com.valoser.futacha.shared.classic.buildArchiveReportPayload
import com.valoser.futacha.shared.network.MainThreadSafeResponseCloseInterceptor
import com.valoser.futacha.shared.network.http.OkHttpFutachaHttp
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/** 10-9: on the port over the report's own OkHttpClient against a local server (was Ktor's MockEngine). */
class ArchiveReportSenderTest {
    private fun <T> withServer(block: suspend (MockWebServer, ArchiveReportSender) -> T): T {
        val server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        // The report's own client, less the main-thread close interceptor (it needs the Android main Looper, which a
        // plain JVM unit test does not have).
        val client = createArchiveReportOkHttpClient().newBuilder()
            .apply { interceptors().remove(MainThreadSafeResponseCloseInterceptor) }
            .build()
        return try {
            runBlocking {
                block(server, ArchiveReportSender(
                    OkHttpFutachaHttp(client),
                    endpoint = server.url("/api/v1/viewed-threads").toString(),
                    allowTestEndpoint = true
                ))
            }
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
            server.close()
        }
    }

    @Test
    fun senderUsesOnlyPermittedApplicationHeadersAndExactPayloadBytes() = withServer { server, sender ->
        val payload = requireNotNull(
            buildArchiveReportPayload(
                "12345678-http",
                listOf(NormalizedArchiveThread("may/b/1", "https://may.2chan.net/b/res/1.htm"))
            )
        )
        server.enqueue(
            MockResponse.Builder().code(202)
                .addHeader("Content-Type", "application/json")
                .body("{\"accepted\":true,\"received\":1,\"retry_after_seconds\":0}")
                .build()
        )
        val result = sender.send(payload, 1_000L)
        val request = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("application/json", request.headers["Content-Type"])
        assertEquals("application/json", request.headers["Accept"])
        assertEquals("Futacha/5", request.headers["User-Agent"])
        assertNull(request.headers["Cookie"])
        assertNull(request.headers["Authorization"])
        assertNull(request.headers["Referer"])
        assertNull(request.headers["Origin"])
        assertEquals(202, result.status)
        assertEquals(ArchiveReportResponse(accepted = true, received = 1, retryAfterSeconds = 0), result.response)
        assertArrayEquals(payload.bytes, request.body?.toByteArray())
    }

    @Test
    fun senderHonorsRetryAfterAndRejectsOversizedResponseBody() = withServer { server, sender ->
        val payload = requireNotNull(
            buildArchiveReportPayload(
                "12345678-limit",
                listOf(NormalizedArchiveThread("may/b/2", "https://may.2chan.net/b/res/2.htm"))
            )
        )
        server.enqueue(
            MockResponse.Builder().code(429)
                .addHeader("Retry-After", "600")
                .body("{\"accepted\":false,\"reason\":\"rate_limited\",\"retry_after_seconds\":1}")
                .build()
        )
        server.enqueue(MockResponse.Builder().code(202).body("x".repeat(ARCHIVE_REPORT_MAX_RESPONSE_BYTES + 1)).build())
        val limited = sender.send(payload, 1_000L)
        assertEquals(600_000L, limited.retryAfterMillis)
        assertEquals("rate_limited", limited.response?.reason)
        val oversized = sender.send(payload, 1_000L)
        assertEquals(202, oversized.status)
        assertNull(oversized.response)
        assertTrue(server.requestCount == 2)
    }

    /** Audit 57: an HTTP-date Retry-After counts from when the response arrived, not from before the request. */
    @Test
    fun retryAfterCountsFromTheResponseTime() {
        val server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        val client = createArchiveReportOkHttpClient().newBuilder()
            .apply { interceptors().remove(MainThreadSafeResponseCloseInterceptor) }
            .build()
        try {
            val respondedAt = 999_995_000L // 5 s after the request started at 999_990_000
            val sender = ArchiveReportSender(
                OkHttpFutachaHttp(client),
                endpoint = server.url("/api/v1/viewed-threads").toString(),
                allowTestEndpoint = true,
                nowMillis = { respondedAt }
            )
            val payload = requireNotNull(
                buildArchiveReportPayload("12345678-date", listOf(NormalizedArchiveThread("may/b/3", "https://may.2chan.net/b/res/3.htm")))
            )
            // 1_000_000_000 ms since the epoch.
            server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "Mon, 12 Jan 1970 13:46:40 GMT").body("{}").build())
            val result = runBlocking { sender.send(payload, 999_990_000L) }
            assertEquals(respondedAt, result.respondedAtMillis)
            assertEquals(5_000L, result.retryAfterMillis)
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
            server.close()
        }
    }
}
