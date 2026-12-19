package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.network.http.FutabaHopInterceptor
import com.valoser.futacha.shared.network.http.get
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Uses the same retry policy as the Android/iOS/JVM clients. */
class HttpBoardApiAutomaticRetryTest {
    private var attempts = 0

    /** The Futaba client's own retry on OkHttp: the hop interceptor (reads retried twice on 5xx and failures). */
    private fun retryingClient(handler: suspend FakeHttpScope.(FakeRequest) -> FakeResponse) =
        FakeHttp(HttpStack.OkHttp, okHttp = { addInterceptor(FutabaHopInterceptor(null, retryDelayMillis = { 1L })) }, handler = handler)

    @Test
    fun saidaneVoteIsSentOnceEvenWhenTheResponseIsAServerError() = runBlocking {
        val client = retryingClient {
            attempts += 1
            respond("error", status = 500)
        }
        // Control: an ordinary GET is retried by this client.
        assertEquals("error", client.http.get("https://may.2chan.net/b/futaba.htm") { it.body.readUtf8() })
        assertEquals(3, attempts)

        attempts = 0
        val api = HttpBoardApi(client.http)
        try {
            assertFailsWith<NetworkException> {
                api.voteSaidane("https://may.2chan.net/b/futaba.php", "123", "456")
            }
            assertEquals(1, attempts)
        } finally {
            api.close()
            client.close()
        }
    }

    @Test
    fun goneProbeIsNotRetriedByTheClient() = runBlocking {
        val client = retryingClient {
            attempts += 1
            throw IOException("connection reset")
        }
        val api = HttpBoardApi(client.http)
        try {
            assertEquals(ThreadPresence.UNKNOWN, api.probeThread("https://may.2chan.net/b/res/123.htm"))
            assertEquals(1, attempts)
        } finally {
            api.close()
            client.close()
        }
    }

    @Test
    fun prePostConfigFetchIsSentOnceAndBoundedByItsOwnTimeout() = runBlocking {
        val client = retryingClient {
            attempts += 1
            delay(10_000L)
            respond("<input name=\"chrenc\" value=\"文字\">")
        }
        try {
            val error = assertFailsWith<NetworkException> {
                fetchHttpBoardApiPostingConfig(
                    client = client.http,
                    board = "https://may.2chan.net/b/futaba.php",
                    threadId = "123",
                    userAgent = "test",
                    accept = "*/*",
                    acceptLanguage = "ja",
                    cacheControl = "no-cache",
                    logTag = "HttpBoardApiAutomaticRetryTest",
                    fallbackChrencValue = "文字",
                    readSmallResponseSummary = { null },
                    readResponseBodyAsString = { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { it.body.readUtf8() } },
                    timeoutMillis = 50L
                )
            }
            assertTrue(error.message.orEmpty().contains("Timed out"))
            assertEquals(1, attempts)
        } finally {
            client.close()
        }
    }
}
