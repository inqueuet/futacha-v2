package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.OkHttpFutachaHttp
import com.valoser.futacha.shared.network.http.rootOkHttpBuilder
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.CookieJar
import java.net.InetAddress
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * Pins the あいもげ client's setup (9-6): redirects returned not followed, no cookies, the app's User-Agent only,
 * timeouts 30 / 15 / 30 s. OkHttp (10-5, 10-9): the real client over the port against a socket, and the OkHttp use's
 * own values (the 30 s request timeout is the call timeout of [createAimogeFutachaHttp]).
 */
class AimogeClientConfigPinTest {
    private val stack = HttpStack.OkHttp
    private val wire = Collections.synchronizedList(mutableListOf<RecordedRequest>())

    private fun server(status: Int) = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                wire += request
                return MockResponse.Builder().code(status).addHeader("Location", "/next").addHeader("Set-Cookie", "a=1").build()
            }
        }
        start(InetAddress.getByName("127.0.0.1"), 0)
    }

    private suspend fun OkHttpFutachaHttp.get(url: String): Int =
        execute(HttpRequestSpec(HttpMethodName.GET, url)) { it.status }

    @Test fun redirectIsReturnedNotFollowedAndCookiesAreNotKept() = runBlocking {
        server(302).use { s ->
            val c = createAimogeFutachaHttp("9.9") as OkHttpFutachaHttp
            assertEquals(302, c.get("http://127.0.0.1:${s.port}/x"))
            c.get("http://127.0.0.1:${s.port}/y")
            assertEquals(listOf("/x", "/y"), wire.map { it.url.encodedPath })
            assertNull(wire[1].headers["Cookie"])
        }
    }

    /** Audit 2026-12-08 S05-01: the upload's port has no call timeout (a slow uplink was cut at 30 s), the rest stays. */
    @Test fun theUploadPortHasNoCallTimeoutAndTheSameStepTimeouts() = runBlocking {
        server(200).use { s ->
            val upload = createAimogeUploadFutachaHttp("9.9") as OkHttpFutachaHttp
            upload.get("http://127.0.0.1:${s.port}/x")
            assertEquals("futacha/9.9", wire.single().headers["User-Agent"])
            assertEquals(0, upload.client.callTimeoutMillis)
            assertEquals(15_000, upload.client.connectTimeoutMillis)
            assertEquals(30_000, upload.client.readTimeoutMillis)
            assertEquals(30_000, upload.client.writeTimeoutMillis)
            assertFalse(upload.client.followRedirects)
            assertFalse(upload.client.retryOnConnectionFailure)
        }
    }

    @Test fun userAgentIsTheAppOnlyAndTimeoutsAre30_15_30() = runBlocking {
        server(200).use { s ->
            val real = createAimogeFutachaHttp("9.9") as OkHttpFutachaHttp
            real.get("http://127.0.0.1:${s.port}/x")
            assertEquals("futacha/9.9", wire.single().headers["User-Agent"])
            assertNull(wire.single().headers["Accept-Language"])
            assertEquals(30_000, real.client.callTimeoutMillis)
            assertEquals(15_000, real.client.connectTimeoutMillis)
            assertEquals(30_000, real.client.readTimeoutMillis)
        }
        val ok = rootOkHttpBuilder().aimogeUse("9.9").build()
        assertEquals(15_000, ok.connectTimeoutMillis)
        assertEquals(30_000, ok.readTimeoutMillis)
        assertEquals(30_000, ok.writeTimeoutMillis)
        assertFalse(ok.followRedirects)
        assertFalse(ok.followSslRedirects)
        assertFalse(ok.retryOnConnectionFailure)
        assertSame(CookieJar.NO_COOKIES, ok.cookieJar)
    }
}
