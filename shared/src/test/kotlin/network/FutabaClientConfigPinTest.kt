package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.FutabaHopInterceptor
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.network.http.HttpBodySpec
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.get
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * Pins today's Futaba client behaviour by running the real setup on a fake server: the OkHttp stack (10-4) with
 * [FutabaHopInterceptor], through the app's port. The checks are the 9-6 ones.
 */
class FutabaClientConfigPinTest {
    private val stack = HttpStack.OkHttp
    private class FakeBrowser : PostingBrowser {
        override suspend fun userAgent() = "TestWebView/1.0"
        override suspend fun evaluate(pageUrl: String, html: String, script: String) = ""
    }

    @BeforeTest fun setUp() = FutabaBrowserIdentity.resetForTest(FakeBrowser())
    @AfterTest fun tearDown() = FutabaBrowserIdentity.resetForTest(null)

    private var fake: FakeHttp? = null
    private val seen: List<FakeRequest> get() = fake!!.requests

    private fun client(
        storage: PersistentCookieStorage? = null,
        handler: suspend FakeHttpScope.(FakeRequest) -> FakeResponse,
    ): FakeHttp = futabaFake(stack, storage, handler).also { fake = it }

    private fun FakeHttpScope.redirect(status: Int, to: String, vararg cookies: String) =
        respondHeaders("", status, listOf("Location" to to) + cookies.map { "Set-Cookie" to it })

    /** Ktor's submitForm through the port: a urlencoded POST; answers the final status. */
    private fun post(c: FakeHttp, url: String): Int = runBlocking {
        c.http.execute(HttpRequestSpec(HttpMethodName.POST, url, body = HttpBodySpec.Form(listOf("com" to "x")))) { it.status }
    }

    private fun FakeHttp.get(url: String): Int = runBlocking { http.get(url) { it.status } }

    @Test fun post302And303AreFollowedOnceAsBodylessGet() {
        for (status in listOf(302, 303, 301)) {
            val c = client { r -> if (r.method == "POST") redirect(status, "/b/res/1.htm") else respond("ok") }
            val response = post(c, "https://may.2chan.net/b/futaba.php")
            assertEquals(200, response, "status $status")
            assertEquals(listOf("POST", "GET"), seen.map { it.method })
            assertEquals(0, seen[1].body.size)
            assertNull(seen[1].header("Content-Type"))
            c.close()
        }
    }

    @Test fun post307And308AreReturnedUnfollowed() {
        for (status in listOf(307, 308)) {
            val c = client { redirect(status, "/b/res/1.htm") }
            assertEquals(status, post(c, "https://may.2chan.net/b/futaba.php"))
            assertEquals(listOf("POST"), seen.map { it.method })
            c.close()
        }
    }

    @Test fun post5xxIsSentOnce() {
        val c = client { respond("busy", 500) }
        assertEquals(500, post(c, "https://may.2chan.net/b/futaba.php"))
        assertEquals(1, seen.size)
        c.close()
    }

    @Test fun cookiesOfEveryHopAreStoredAndSentOnlyToMatchingHosts() {
        val storage = memoryCookies()
        val c = client(storage) { r ->
            when (java.net.URI(r.url).path) {
                "/b/futaba.php" -> redirect(302, "/b/hop", "first=1; Path=/")
                "/b/hop" -> redirect(302, "https://other.example/x", "second=2; Path=/")
                else -> respond("ok")
            }
        }
        post(c, "https://may.2chan.net/b/futaba.php")
        assertEquals("first=1", seen[1].header("Cookie"))
        assertEquals("other.example", java.net.URI(seen[2].url).host)
        assertNull(seen[2].header("Cookie"))
        c.close()
        // A new client on the same storage still sends both.
        val again = client(storage) { respond("ok") }
        again.get("https://may.2chan.net/b/res/1.htm")
        val cookie = seen.single().header("Cookie").orEmpty()
        assertEquals(setOf("first=1", "second=2"), cookie.split("; ").toSet())
        again.close()
    }

    @Test fun ambiguousUrlIsRefusedBeforeSending() {
        val c = client { respond("ok") }
        assertFailsWith<AmbiguousRequestUrlException> {
            c.get("https://user@may.2chan.net/b/res/1.htm")
        }
        assertEquals(0, seen.size)
        c.close()
    }

    // 10-1 (decision 4): an ambiguous redirect hop is refused, not followed; only the first request is sent.
    @Test fun ambiguousRedirectHopIsRefused() {
        val c = client { r -> if (r.method == "POST") redirect(302, "https://user@evil.example/x") else respond("ok") }
        assertFailsWith<AmbiguousRequestUrlException> { post(c, "https://may.2chan.net/b/futaba.php") }
        assertEquals(1, seen.size)
        c.close()
    }

    @Test fun ambiguousGetRedirectHopIsRefusedWithoutRetry() {
        val c = client { redirect(302, "https://evil.com%40may.2chan.net/b/res/1.htm") }
        assertFailsWith<AmbiguousRequestUrlException> { c.get("https://may.2chan.net/b/res/1.htm") }
        assertEquals(1, seen.size)
        c.close()
    }

    @Test fun httpsToHttpRedirectIsNotFollowed() {
        val c = client { redirect(302, "http://may.2chan.net/b/res/1.htm") }
        assertEquals(302, post(c, "https://may.2chan.net/b/futaba.php"))
        assertEquals(1, seen.size)
        c.close()
    }

    @Test fun browserIdentityIsSentOnEveryFutabaHopOnly() {
        val c = client { r ->
            when (java.net.URI(r.url).path) {
                "/b/futaba.php" -> redirect(302, "/b/res/1.htm")
                "/b/res/1.htm" -> redirect(302, "https://other.example/x")
                else -> respond("ok")
            }
        }
        post(c, "https://may.2chan.net/b/futaba.php")
        assertEquals(3, seen.size)
        seen.take(2).forEach {
            assertEquals("TestWebView/1.0", it.header("User-Agent"))
            assertEquals(FUTABA_BROWSER_ACCEPT_LANGUAGE, it.header("Accept-Language"))
        }
        assertEquals(null, seen[2].header("Accept-Language"))
        c.close()
    }

    @Test fun timeoutsAreTheFutabaValues() {
        val c = futabaFake(stack) { respond("ok") }.also { fake = it }
        val ok = c.okHttpClient!!
        assertEquals(15_000, ok.connectTimeoutMillis)
        assertEquals(45_000, ok.readTimeoutMillis)
        assertEquals(45_000, ok.writeTimeoutMillis)
        assertEquals(0, ok.callTimeoutMillis)
        assertEquals(75_000L, REQUEST_TIMEOUT_MS)
        assert(ok.interceptors.any { it is FutabaHopInterceptor })
        c.close()
    }
}
