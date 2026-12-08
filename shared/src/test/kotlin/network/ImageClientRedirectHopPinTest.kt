package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.get
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Runs the real Android image client setup (the image use of the OkHttp stack) on the in-process fake. */
class ImageClientRedirectHopPinTest {
    private val stack = HttpStack.OkHttp
    private var fake: com.valoser.futacha.shared.network.http.testing.FakeHttp? = null
    private val seen get() = fake!!.requests

    private class FakeBrowser : PostingBrowser {
        override suspend fun userAgent() = "TestWebView/1.0"
        override suspend fun evaluate(pageUrl: String, html: String, script: String) = ""
    }

    @BeforeTest fun setUp() = FutabaBrowserIdentity.resetForTest(FakeBrowser())
    @AfterTest fun tearDown() = FutabaBrowserIdentity.resetForTest(null)

    private fun client(location: String) = imageFake(stack) {
        if (fake!!.requests.size == 1) respond("", 302, mapOf("Location" to location)) else respond("img")
    }.also { fake = it }

    // 10-1 (decision 4): an ambiguous redirect hop of an image request is refused, not followed.
    @Test fun ambiguousImageRedirectHopIsRefused() {
        val c = client("https://user@evil.example/b/src/1.jpg")
        assertFailsWith<AmbiguousRequestUrlException> { runBlocking { c.http.get("https://may.2chan.net/b/src/1.jpg") { it.status } } }
        assertEquals(1, seen.size)
        c.close()
    }

    @Test fun plainImageRedirectHopIsFollowed() {
        val c = client("https://img.2chan.net/b/src/1.jpg")
        assertEquals(200, runBlocking { c.http.get("https://may.2chan.net/b/src/1.jpg") { it.status } })
        assertEquals(2, seen.size)
        c.close()
    }
}
