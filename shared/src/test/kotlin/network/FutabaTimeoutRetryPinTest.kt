package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.HopTimeoutException
import com.valoser.futacha.shared.network.http.HttpTimeouts
import com.valoser.futacha.shared.network.http.createRootOkHttpClient
import com.valoser.futacha.shared.network.http.get
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * 10-5 (check of 10-4 deviation 5): what the Futaba client does with a GET that times out, pinned on both stacks.
 * Ktor's HttpTimeout request timeout ends the whole call, so HttpRequestRetry never resent it; the per-hop watchdog
 * of the OkHttp stack does the same. A socket (read) timeout is an ordinary IOException and is retried twice on both.
 */
class FutabaTimeoutRetryPinTest {
    private fun slowServer() = MockWebServer().apply {
        repeat(5) { enqueue(MockResponse.Builder().body("x").headersDelay(2, TimeUnit.SECONDS).build()) }
        start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @Test fun aRequestTimeoutIsNotRetried() = runBlocking {
        slowServer().use { server ->
            val c = createFutabaHttpClients(null, memoryCookies(), createRootOkHttpClient()).http
            val e = runCatching { c.get("http://127.0.0.1:${server.port}/x", timeouts = HttpTimeouts(requestMillis = 500)) { it.status } }
                .exceptionOrNull()
            // 10-7: on the OkHttp stack the hop watchdog is the only request timeout (no Ktor HttpTimeout race).
            assertIs<HopTimeoutException>(e)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun aSocketTimeoutIsRetriedTwice() = runBlocking {
        slowServer().use { server ->
            val c = createFutabaHttpClients(null, memoryCookies(), createRootOkHttpClient()).http
            val e = runCatching { c.get("http://127.0.0.1:${server.port}/x", timeouts = HttpTimeouts(socketMillis = 500)) { it.status } }
                .exceptionOrNull()
            assertIs<SocketTimeoutException>(e)
            assertEquals(3, server.requestCount)
        }
    }
}
