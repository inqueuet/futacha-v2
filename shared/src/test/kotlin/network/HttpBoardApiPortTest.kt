package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.Source
import okio.Timeout
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 10-7b: HttpBoardApi on the app's port, on both stacks (FakeHttp, the plain use without the Futaba plugins, as the
 * MockEngine tests ran). The requests it sends and the meaning of the answers are the same as on the Ktor client.
 */
class HttpBoardApiPortTest {
    private val board = "https://may.2chan.net/b/"

    private fun bothStacks(block: suspend (HttpStack) -> Unit) = runBlocking {
        for (stack in HttpStack.implemented) block(stack)
    }

    @Test fun threadReadSendsTheBrowserHeadersAndReadsTheBody() = bothStacks { stack ->
        FakeHttp(stack) { respond("<html>thread</html>", headers = mapOf("Content-Type" to "text/html; charset=utf-8")) }.use { fake ->
            val body = HttpBoardApi(fake.http).fetchThread(board, "123")
            assertEquals("<html>thread</html>", body, "$stack")
            val request = fake.requests.single()
            assertEquals("GET", request.method)
            assertEquals("https://may.2chan.net/b/res/123.htm", request.url)
            assertEquals("no-cache", request.header("Cache-Control"))
            assertEquals("https://may.2chan.net/b/", request.header("Referer"))
            assertTrue(request.header("Accept-Language").orEmpty().startsWith("ja-JP"), "$stack")
        }
    }

    @Test fun aRefusedReadIsAnHttpErrorWithItsStatus() = bothStacks { stack ->
        FakeHttp(stack) { respond("gone", status = 404) }.use { fake ->
            val error = assertFailsWith<NetworkException> { HttpBoardApi(fake.http).fetchThread(board, "123") }
            assertEquals(404, error.statusCode, "$stack")
        }
    }

    @Test fun probesUseHeadAndTellGoneFromUnknown() = bothStacks { stack ->
        var status = 404
        FakeHttp(stack) { respond("", status = status) }.use { fake ->
            val api = HttpBoardApi(fake.http)
            val url = "https://may.2chan.net/b/res/1.htm"
            assertEquals(ThreadPresence.GONE, api.probeThread(url), "$stack")
            status = 200
            assertEquals(ThreadPresence.ALIVE, api.probeThread(url), "$stack")
            status = 503
            assertEquals(ThreadPresence.UNKNOWN, api.probeThread(url), "$stack")
            assertTrue(fake.requests.all { it.method == "HEAD" })
        }
    }

    @Test fun ownDeletionWithACutBodyIsUnconfirmedAndSentOnce() = bothStacks { stack ->
        FakeHttp(stack) { respondStream(CutSource()) }.use { fake ->
            val error = assertFailsWith<NetworkException> {
                HttpBoardApi(fake.http).deleteByUser(board, "555", "321", "pass1234", imageOnly = false)
            }
            assertTrue(error.message.orEmpty().contains("本人削除の結果を確認できませんでした"), "$stack ${error.message}")
            assertEquals(1, fake.requests.size, "$stack: a deletion must never be resent")
            val request = fake.requests.single()
            assertEquals("POST", request.method)
            assertTrue(request.header("Content-Type").orEmpty().startsWith("application/x-www-form-urlencoded"), "$stack")
        }
    }

    @Test fun saidaneIsAGetSentOnceAndAnsweredByItsBody() = bothStacks { stack ->
        FakeHttp(stack) { respond("1") }.use { fake ->
            assertEquals("1", HttpBoardApi(fake.http).voteSaidaneResponse(board, "777", "123"))
            assertEquals("https://may.2chan.net/sd.php?b.123", fake.requests.single().url, "$stack")
            assertEquals("https://may.2chan.net/b/res/777.htm", fake.requests.single().header("Referer"))
        }
    }

    /** A 200 body cut off after a few bytes. */
    private class CutSource : Source {
        private var sent = false
        override fun read(sink: Buffer, byteCount: Long): Long {
            if (!sent) { sent = true; sink.writeUtf8("o"); return 1 }
            throw IOException("response connection lost")
        }
        override fun timeout() = Timeout.NONE
        override fun close() = Unit
    }
}
