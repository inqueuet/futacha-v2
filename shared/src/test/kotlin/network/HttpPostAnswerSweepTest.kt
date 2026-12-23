package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.ui.toshiaki.UpsUploadResultUnknown
import com.valoser.futacha.shared.ui.toshiaki.uploadCompatUps
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/** Only a 4xx is told as refused; whatever else comes back after a post went out is told as a result not known. No real server is used. */
class HttpPostAnswerSweepTest {
    private val form = """<form id="fm"><input name="resto" value="123"><input name="mode" value="regist"><input name="chrenc" value="UTF-8"><input name="hash" value="h"><input name="ptua" value="1"><input name="email"><textarea name="com"></textarea><input name="pwd"></form>"""

    /** What the server answers the post: a status, and where it sends the client on to (null: nowhere). */
    private val answers: List<Pair<Int, String?>> =
        listOf(300, 304, 305, 399, 400, 403, 404, 413, 429, 499, 500, 502, 503, 599).map { it to null } +
            listOf(301, 302, 303, 307, 308).flatMap { status ->
                listOf(null, "", "https://user@evil.example/x", "http://may.2chan.net/b/res/1.htm", "https://may.2chan.net\\@evil.example/").map { status to it }
            }

    private fun failureOf(status: Int, location: String?, send: suspend (com.valoser.futacha.shared.network.http.FutachaHttp) -> Unit): Pair<Throwable?, Int> {
        var posts = 0
        val fake = futabaFake(HttpStack.OkHttp, null) { request ->
            if (request.method == "POST") {
                posts++
                respondHeaders("", status, listOfNotNull(location?.let { "Location" to it }))
            } else respond(form, headers = mapOf("Content-Type" to "text/html; charset=UTF-8"))
        }
        return try {
            runBlocking { runCatching { send(fake.http) }.exceptionOrNull() } to posts
        } finally { fake.close() }
    }

    private fun check(name: String, unknown: (Throwable?) -> Boolean, send: suspend (com.valoser.futacha.shared.network.http.FutachaHttp) -> Unit) {
        val wrong = answers.mapNotNull { (status, location) ->
            val (failure, posts) = failureOf(status, location, send)
            val told = when { failure == null -> "sent"; unknown(failure) -> "unknown"; else -> "refused" }
            val due = if (status in 400..499) "refused" else "unknown"
            "$name $status $location: told $told, due $due, posts $posts ($failure)".takeIf { told != due || posts != 1 }
        }
        assertEquals(emptyList(), wrong)
    }

    @Test fun aReply() = check("reply", { it is PostResultUnknownException }) { http ->
        HttpBoardApi(http).replyToThread("https://may.2chan.net/b/", "123", "", "", "", "本文", "key", null, true)
    }

    @Test fun aNewThread() = check("thread", { it is PostResultUnknownException }) { http ->
        HttpBoardApi(http).createThread("https://may.2chan.net/b/", "", "", "", "本文", "key", null, true)
    }

    @Test fun anUpload() = check("upload", { it is UpsUploadResultUnknown }) { http ->
        uploadCompatUps(http, SanitizedAttachment.forTest(ImageData(byteArrayOf(1), "a.png")), "", "key", "", publishDelayMillis = 0L).getOrThrow()
    }
}
