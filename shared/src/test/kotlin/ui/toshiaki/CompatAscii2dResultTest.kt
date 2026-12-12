package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class CompatAscii2dResultTest {
    @Test
    fun resultUrlContainingTheLetterSIsNotCutShort() = runBlocking {
        for ((body, expected) in listOf(
            """<a href="https://ascii2d.net/search/color/abcsdefs">r</a>""" to "https://ascii2d.net/search/color/abcsdefs",
            """<a href="/search/bovw/xysz9">r</a>""" to "https://ascii2d.net/search/bovw/xysz9"
        )) {
            val client = FakeHttp(HttpStack.OkHttp) {
                respond(body, 200, mapOf("Content-Type" to "text/html"))
            }
            try {
                val result = searchCompatAscii2d(client.http, DEFAULT_COMPAT_ASCII2D_ENDPOINT, "https://may.2chan.net/b/src/example.jpg").getOrThrow()
                assertEquals(expected, result)
            } finally { client.close() }
        }
    }

    /** ascii2d.net answered a live search with an http:// result, which the in-app browser refuses as cleartext. */
    @Test
    fun cleartextResultIsUpgradedToHttps() = runBlocking {
        val redirect = FakeHttp(HttpStack.OkHttp) {
            respond("", 302, mapOf("Location" to "http://ascii2d.net/search/color/ca2c7c89"))
        } // a plain fake does not follow redirects (the old client set followRedirects = false)
        val page = FakeHttp(HttpStack.OkHttp) {
            respond("""<a href="http://ascii2d.net/search/bovw/ca2c7c89">r</a>""", 200,
                mapOf("Content-Type" to "text/html"))
        }
        try {
            assertEquals("https://ascii2d.net/search/color/ca2c7c89",
                searchCompatAscii2d(redirect.http, DEFAULT_COMPAT_ASCII2D_ENDPOINT, "https://may.2chan.net/b/src/example.jpg").getOrThrow())
            assertEquals("https://ascii2d.net/search/bovw/ca2c7c89",
                searchCompatAscii2d(page.http, DEFAULT_COMPAT_ASCII2D_ENDPOINT, "https://may.2chan.net/b/src/example.jpg").getOrThrow())
        } finally {
            redirect.close()
            page.close()
        }
    }
}
