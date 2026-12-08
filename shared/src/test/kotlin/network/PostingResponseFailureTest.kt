package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.*

/** Headers alone cannot establish whether a post was accepted. No real server is used. */
class PostingResponseFailureTest {
    private val form = """<form id="fm"><input name="resto" value="123"><input name="mode" value="regist"><input name="chrenc" value="UTF-8"><input name="hash" value="server-hash"><input name="ptua" value="1"><input name="email"><textarea name="com"></textarea><input name="pwd"></form>"""

    @Test fun replyWithUnreadableBodyWarnsToCheckTheThreadBeforeResending(): Unit = runBlocking {
        unreadableBody(create = false)
    }

    @Test fun threadCreationWithUnreadableBodyWarnsToCheckTheThreadBeforeResending(): Unit = runBlocking {
        unreadableBody(create = true)
    }

    private suspend fun unreadableBody(create: Boolean) {
        for (oversized in listOf(false, true)) {
            var posts = 0
            val fake = FakeHttp(HttpStack.OkHttp) { request ->
                if (request.method == "GET") {
                    respond(form, headers = mapOf("Content-Type" to "text/html; charset=UTF-8"))
                } else {
                    posts++
                    // Both a transport error and the bounded reader's own rejection
                    // happen after the HTTP 200 headers reach execute { response -> }.
                    val source = failingSource(IOException("response connection lost"))
                    if (oversized) respond("", status = 200,
                        headers = mapOf("Content-Length" to "20971521"))
                    else respondStream(source, status = 200)
                }
            }
            try {
                val error = assertFailsWith<NetworkException> { post(HttpBoardApi(fake.http), create) }
                assertTrue(error.message.orEmpty().contains("送信結果を確認できませんでした"), "$create/$oversized: ${error.message}")
                assertTrue(error.message.orEmpty().contains("スレッドを確認してから再送"), error.message)
                assertNotNull(error.cause)
                assertEquals(1, posts, "A post must never be retried")
            } finally { fake.close() }
        }
    }

    @Test fun explicitServerRefusalKeepsItsOwnMessage(): Unit = runBlocking {
        for (create in listOf(false, true)) {
            var posts = 0
            val fake = FakeHttp(HttpStack.OkHttp) { request ->
                if (request.method == "GET") respond(form)
                else { posts++; respond("""{"status":"error","message":"書き込み規制中です"}""",
                    headers = mapOf("Content-Type" to "application/json; charset=UTF-8")) }
            }
            try {
                val error = assertFailsWith<NetworkException> { post(HttpBoardApi(fake.http), create) }
                assertTrue(error.message.orEmpty().contains("書き込み規制中"), error.message)
                assertFalse(error.message.orEmpty().contains("送信結果を確認できませんでした"), error.message)
                assertEquals(1, posts)
            } finally { fake.close() }
        }
    }

    @Test fun cancellationWhileReadingTheBodyIsPropagated(): Unit = runBlocking {
        val cancelled = CancellationException("caller cancelled")
        val fake = FakeHttp(HttpStack.OkHttp) { request ->
            if (request.method == "GET") respond(form)
            else respondStream(failingSource(cancelled), status = 200)
        }
        try {
            assertFailsWith<CancellationException> { post(HttpBoardApi(fake.http), false) }
        } finally { fake.close() }
    }

    /** A body that fails on the first read (Ktor: a cancelled ByteChannel). */
    private fun failingSource(error: Throwable) = object : okio.Source {
        override fun read(sink: okio.Buffer, byteCount: Long): Long = throw error
        override fun timeout() = okio.Timeout.NONE
        override fun close() {}
    }

    private suspend fun post(api: HttpBoardApi, create: Boolean): String? =
        if (create) api.createThread("https://may.2chan.net/b/", "", "", "", "draft", "key", null, true)
        else api.replyToThread("https://may.2chan.net/b/", "123", "", "", "", "draft", "key", null, true)
}
