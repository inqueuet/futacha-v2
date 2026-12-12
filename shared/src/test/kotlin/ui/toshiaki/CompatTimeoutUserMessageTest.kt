package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.network.createFutabaHttpClients
import com.valoser.futacha.shared.network.memoryCookies
import com.valoser.futacha.shared.network.http.HttpTimeouts
import com.valoser.futacha.shared.network.http.createRootOkHttpClient
import com.valoser.futacha.shared.network.http.get
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Audit 2: after Ktor went (10-9) a socket timeout reaches the screens as OkHttp's own SocketTimeoutException, not
 * Ktor's "Socket timeout has expired"; the user must still read 「通信がタイムアウトしました」, not the fallback.
 */
class CompatTimeoutUserMessageTest {
    @Test fun anOkHttpSocketTimeoutSaysTheConnectionTimedOut() = runBlocking {
        MockWebServer().apply {
            repeat(5) { enqueue(MockResponse.Builder().body("x").headersDelay(2, TimeUnit.SECONDS).build()) }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }.use { server ->
            val c = createFutabaHttpClients(null, memoryCookies(), createRootOkHttpClient()).http
            val error = assertNotNull(runCatching {
                c.get("http://127.0.0.1:${server.port}/x", timeouts = HttpTimeouts(socketMillis = 300)) { it.status }
            }.exceptionOrNull())
            assertEquals("通信がタイムアウトしました", error.toCompatUserMessage("読み込めませんでした"), "${error::class.java.name}: ${error.message}")
        }
    }

    @Test fun platformTimeoutTextsSayTheConnectionTimedOut() {
        listOf(
            java.net.SocketTimeoutException("Read timed out"),
            java.net.SocketTimeoutException("Connect timed out"),
            java.net.SocketTimeoutException("failed to connect to may.2chan.net/1.2.3.4 (port 443) from /10.0.2.16 (port 4321) after 15000ms"),
        ).forEach { error ->
            assertEquals("通信がタイムアウトしました", error.toCompatUserMessage("読み込めませんでした"), error.message)
        }
    }
}

class CompatBoardMenuUpdateFailureNoticeTest {
    @Test fun okHttpTimeoutTextsAreATimeout() {
        listOf(
            java.net.SocketTimeoutException("Read timed out"),
            java.net.SocketTimeoutException("failed to connect to www.2chan.net/1.2.3.4 (port 443) from /10.0.2.16 (port 4321) after 15000ms"),
            IllegalStateException("Socket timeout has expired [url=x]"),
        ).forEach { assertEquals("通信タイムアウト", toshiakiBoardMenuUpdateFailureNotice(it), it.message) }
        assertEquals("Http 500 Error", toshiakiBoardMenuUpdateFailureNotice(IllegalStateException("Http 500 Error")))
        assertEquals("通信エラー", toshiakiBoardMenuUpdateFailureNotice(IllegalStateException()))
    }
}
