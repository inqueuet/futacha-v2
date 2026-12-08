package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.FutabaHopInterceptor
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.test.runTest
import com.valoser.futacha.shared.network.http.get
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** ふたばへの通信は、読む・画像・投稿のどれも端末のブラウザと同じUA（2026-11-13）。 */
class FutabaBrowserIdentityTest {
    private val seen = mutableListOf<Pair<String, Map<String, String?>>>()
    private var asked = 0
    private val browser = object : PostingBrowser {
        override suspend fun userAgent(): String { asked++; return "Mozilla/5.0 (Linux; Android 15; wv) Mobile Safari/537.36" }
        override suspend fun evaluate(pageUrl: String, html: String, script: String) = ""
    }
    private val fakes = mutableListOf<FakeHttp>()
    private fun client(): FutachaHttp = FakeHttp(HttpStack.OkHttp, okHttp = { addInterceptor(FutabaHopInterceptor(null)) }) { request ->
        seen += request.host to mapOf(
            "ua" to request.header("User-Agent"),
            "lang" to request.header("Accept-Language")
        )
        respond("")
    }.also { fakes += it }.http

    private suspend fun FutachaHttp.fetch(url: String, userAgent: String? = null) =
        get(url, listOfNotNull(userAgent?.let { "User-Agent" to it })) { it.status }

    @AfterTest fun reset() {
        fakes.forEach { it.close() }
        FutabaBrowserIdentity.resetForTest()
    }

    @Test fun everyFutabaRequestGoesOutAsTheBrowser() = runTest {
        FutabaBrowserIdentity.resetForTest(browser)
        val c = client()
        // A read that still names the old desktop Chrome, a picture with no UA, the site root.
        c.fetch("https://may.2chan.net/b/futaba.php?mode=cat", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/152")
        c.fetch("https://may.2chan.net/b/src/1.jpg")
        c.fetch("https://www.2chan.net/")
        assertTrue(seen.all { it.second["ua"] == "Mozilla/5.0 (Linux; Android 15; wv) Mobile Safari/537.36" }, "$seen")
        assertTrue(seen.all { it.second["lang"] == FUTABA_BROWSER_ACCEPT_LANGUAGE })
        assertEquals(1, asked, "the browser is asked once")
    }

    @Test fun otherSitesAndNoBrowserAreLeftAlone() = runTest {
        FutabaBrowserIdentity.resetForTest(browser)
        val c = client()
        c.fetch("https://nijiurachan.net/api/boards", "futacha/14.2")
        c.fetch("https://evil2chan.net/", "x")
        assertEquals("futacha/14.2", seen[0].second["ua"])
        assertEquals("x", seen[1].second["ua"])
        FutabaBrowserIdentity.resetForTest(null)
        seen.clear()
        client().fetch("https://may.2chan.net/b/", "desktop")
        assertEquals("desktop", seen[0].second["ua"])
    }
}
