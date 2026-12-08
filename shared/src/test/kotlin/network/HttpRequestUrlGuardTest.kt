package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.get
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.network.web.Url
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** S4-1: request URLs that Ktor would send to a host other than the one they appear to name. */
class HttpRequestUrlGuardTest {
    private val requestedHosts = mutableListOf<String>()

    /** The app's port on OkHttp: it refuses an ambiguous URL itself before the call is made. */
    private fun guardedClient() = FakeHttp(HttpStack.OkHttp) { request ->
        requestedHosts += request.host
        respond("ok", status = 200)
    }

    private suspend fun FakeHttp.get(url: String): String = http.get(url) { it.body.readUtf8() }

    @Test fun ktorSendsTheBackslashBypassToTheHostBeforeTheBackslash() {
        // Documents why the string checks must refuse `\`: the request host is evil.com.
        assertEquals("evil.com", Url("https://evil.com\\@may.2chan.net/b/res/1.htm").host)
    }

    @Test fun ambiguousRequestUrlsFailWithoutReachingAnyHost() = runBlocking {
        val client = guardedClient()
        try {
            listOf(
                "https://evil.com\\@may.2chan.net/b/res/1.htm",
                "https://evil.com\\may.2chan.net/b/res/1.htm",
                "https://evil.com@may.2chan.net/b/res/1.htm",
                "https://may.2chan.net@evil.com/b/res/1.htm",
                "https://user:pass@may.2chan.net/b/res/1.htm",
                "https://may.2chan.net/\\evil.com/b/res/1.htm",
                "https://may.2chan.net/%5Cevil.com/b/res/1.htm",
                "https://may.2chan.net/%5cevil.com/b/res/1.htm",
                "https://evil.com%5C%40may.2chan.net/b/res/1.htm",
                "https://evil.com%40may.2chan.net/b/res/1.htm",
                "https://evil.com\u0001.2chan.net/b/res/1.htm"
            ).forEach { url ->
                assertFailsWith<AmbiguousRequestUrlException>(url) { client.get(url) }
            }
            // The URL parser already refuses whitespace in a host.
            assertFailsWith<Exception> { client.get("https://evil.com\t.2chan.net/b/res/1.htm") }
            assertTrue(requestedHosts.isEmpty(), "requested=$requestedHosts")
        } finally { client.close() }
    }

    @Test fun ordinaryRequestUrlsStillLoad() = runBlocking {
        val client = guardedClient()
        try {
            assertEquals("ok", client.get("https://may.2chan.net/b/res/1.htm"))
            assertEquals("ok", client.get("https://may.2chan.net/b/futaba.php?mode=cat&q=a%5Cb%40c"))
            assertEquals("ok", client.get("https://example.com:8443/test/futaba.php"))
            assertEquals(listOf("may.2chan.net", "may.2chan.net", "example.com"), requestedHosts)
        } finally { client.close() }
    }
}
