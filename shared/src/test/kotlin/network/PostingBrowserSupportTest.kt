package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.util.TextEncoding
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class PostingBrowserSupportTest {
    @Test
    fun officialShiftJisScriptsReachBrowserWithoutCorruptingJapanese() = runBlocking {
        var calls = 0
        val fake = FakeHttp(HttpStack.OkHttp) { request ->
            assertEquals("actual browser", request.header("User-Agent"))
            assertEquals("https://img.2chan.net/b/futaba.htm", request.header("Referer"))
            calls++
            respond(TextEncoding.encodeToShiftJis("// 日本語の準備処理\n"), status = 200,
                headers = mapOf("Content-Type" to "application/javascript"))
        }
        val browser = object : PostingBrowser {
            override suspend fun userAgent() = "actual browser"
            override suspend fun evaluate(pageUrl: String, html: String, script: String): String {
                assertTrue(script.contains("日本語の準備処理"))
                assertTrue(html.contains("form-action 'none'"))
                return """{"js":"on","ptua":"123","scsz":"390x844x24","pthc":"123","pthb":"","pthd":""}"""
            }
        }
        try {
            val prepared = prepareOfficialPostingEnvironment(fake.http, browser,
                "https://img.2chan.net/b/futaba.htm", HttpBoardApiPostingConfig(HttpBoardApiPostEncoding.SHIFT_JIS, "Shift_JIS"), "actual browser")
            assertEquals("on", prepared.environment["js"])
            assertEquals(2, calls)
        } finally { fake.close() }
    }
}
