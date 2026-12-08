package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.network.*
import com.valoser.futacha.shared.network.http.putAttribute
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class FtutterPostingTransportTest {
    @Test fun replyAndNewThreadReachOfficialPreparationAndSubmitOverHttps() = runBlocking {
        for (reply in listOf(false, true)) {
            var submissions = 0
            var preparations = 0
            val client = FakeHttp(HttpStack.OkHttp) { request ->
                assertEquals("https", request.httpUrl.scheme)
                if (request.method == "POST") {
                    submissions++
                    respond("""{"status":"ok","thisno":124}""", 200,
                        mapOf("Content-Type" to "application/json"))
                } else if (request.encodedPath.startsWith("/bin/")) {
                    respond("// official script", 200)
                } else {
                    respond("""<form id="fm"><input name="mode" value="regist">
                        <input name="resto" value="${if (reply) "123" else ""}">
                        <input name="chrenc" value="文字"><input name="hash" value="fixture-hash"><input name="ptua" value="123"><input name="MAX_FILE_SIZE" value="3072000">
                        <input name="baseform"><input name="js"><input name="pthc"><input name="pthb">
                        <input name="pthd"><input name="scsz"><input name="email"><input name="pwd">
                        <textarea name="com"></textarea><input name="upfile"><input name="textonly"></form>""",
                        200, mapOf("Content-Type" to "text/html; charset=UTF-8"))
                }
            }
            client.http.putAttribute(PostingBrowserAttribute, object : PostingBrowser {
                override suspend fun userAgent() = "fixture browser"
                override suspend fun evaluate(pageUrl: String, html: String, script: String): String {
                    preparations++
                    assertEquals("https://img.2chan.net/b/${if (reply) "res/123.htm" else "futaba.htm"}", pageUrl)
                    return """{"js":"on","ptua":"123","scsz":"390x844x24","pthc":"123","pthb":"","pthd":""}"""
                }
            })
            try {
                val board = ftutterNetworkUrl("http://img.2chan.net/b/")
                val api = futabaBoardApiOver(client.http)
                if (reply) api.replyToThread(board, "123", "", "", "", "draft", "key", null, true)
                else api.createThread(board, "", "", "", "draft", "key", null, true)
                assertEquals(1, preparations)
                assertEquals(1, submissions)
            } finally { client.close() }
        }
    }
}
