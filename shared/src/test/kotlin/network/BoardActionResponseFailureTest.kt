package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.ui.toshiaki.toCompatUserMessage
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.*

/**
 * A 2xx answer to a deletion, a del request or a vote whose body cannot be read
 * says nothing about whether the server applied it (L83). No real server is used.
 */
class BoardActionResponseFailureTest {
    private val board = "https://may.2chan.net/b/"
    private val fakes = mutableListOf<FakeHttp>()

    @AfterTest fun closeFakes() = fakes.forEach { it.close() }

    private fun apiOver(handler: suspend FakeHttpScope.(com.valoser.futacha.shared.network.http.testing.FakeRequest) -> FakeResponse): HttpBoardApi =
        HttpBoardApi(FakeHttp(HttpStack.OkHttp, handler = handler).also { fakes += it }.http)

    @Test fun ownDeletionWithUnreadableBodyIsNotReportedAsDone(): Unit = runBlocking {
        for (oversized in listOf(false, true)) {
            var requests = 0
            val api = api(oversized) { requests++ }
            try {
                val error = assertFailsWith<NetworkException>("oversized=$oversized") {
                    api.deleteByUser(board, "555", "321", "pass1234", imageOnly = false)
                }
                assertTrue(error.message.orEmpty().contains("本人削除の結果を確認できませんでした"), error.message)
                assertTrue(error.message.orEmpty().contains("再読み込みして確認"), error.message)
                assertNotNull(error.cause)
                assertEquals(1, requests, "A deletion must never be resent")
                // としあき(仮) shows a fixed text for its failures; this one must not read "削除できませんでした".
                val shown = error.toCompatUserMessage("削除できませんでした")
                assertNotEquals("削除できませんでした", shown)
                assertTrue(shown.contains("結果を確認できませんでした"), shown)
            } finally { api.close() }
        }
    }

    @Test fun delRequestWithUnreadableBodyIsNotReportedAsSent(): Unit = runBlocking {
        for (oversized in listOf(false, true)) {
            var requests = 0
            val api = api(oversized) { requests++ }
            try {
                val error = assertFailsWith<NetworkException>("oversized=$oversized") {
                    api.requestDeletion(board, "777", "123", "110")
                }
                assertTrue(error.message.orEmpty().contains("del依頼の結果を確認できませんでした"), error.message)
                assertEquals(1, requests)
                val shown = error.toCompatUserMessage("削除依頼を送信できませんでした")
                assertTrue(shown.contains("結果を確認できませんでした"), shown)
                assertFalse(shown.contains("del"), "The toshiaki text must not name del (it may say 通報): $shown")
            } finally { api.close() }
        }
    }

    @Test fun saidaneWithUnreadableBodyIsNotReportedAsFailed(): Unit = runBlocking {
        for (oversized in listOf(false, true)) {
            var requests = 0
            val api = api(oversized) { requests++ }
            try {
                val error = assertFailsWith<NetworkException>("oversized=$oversized") {
                    api.voteSaidane(board, "777", "123")
                }
                val message = error.message.orEmpty()
                assertTrue(message.contains("そうだねの結果を確認できませんでした"), message)
                assertTrue(message.contains("加算されている可能性があります"), message)
                assertFalse(message.contains("失敗しました"), message)
                assertEquals(1, requests, "A vote must never be resent")
            } finally { api.close() }
        }
    }

    @Test fun readableAnswersKeepTheirMeaning(): Unit = runBlocking {
        // An empty but complete body is still a successful deletion and a failed vote.
        val api = apiOver { respond("") }
        try {
            api.deleteByUser(board, "555", "321", "pass1234", imageOnly = false)
            api.requestDeletion(board, "777", "123", "110")
            val error = assertFailsWith<NetworkException> { api.voteSaidane(board, "777", "123") }
            assertTrue(error.message.orEmpty().contains("そうだね投票に失敗しました"), error.message)
            assertFalse(error.message.orEmpty().contains("確認できませんでした"), error.message)
        } finally { api.close() }
    }

    @Test fun cancellationWhileReadingTheBodyIsPropagated(): Unit = runBlocking {
        val cancelled = CancellationException("caller cancelled")
        val api = apiOver {
            respondStream(failingSource(cancelled), status = 200)
        }
        try {
            assertFailsWith<CancellationException> {
                api.deleteByUser(board, "555", "321", "pass1234", imageOnly = false)
            }
            assertFailsWith<CancellationException> { api.requestDeletion(board, "777", "123", "110") }
            assertFailsWith<CancellationException> { api.voteSaidane(board, "777", "123") }
        } finally { api.close() }
    }

    private fun api(oversized: Boolean, onRequest: () -> Unit): HttpBoardApi =
        apiOver { _ ->
            onRequest()
            unreadable(oversized)
        }

    // Both a dropped connection and the 64 KiB reader's own refusal happen after
    // the HTTP 200 headers have arrived.
    private fun FakeHttpScope.unreadable(oversized: Boolean): FakeResponse =
        if (oversized) respond("", status = 200, headers = mapOf("Content-Length" to "65537"))
        else respondStream(failingSource(IOException("response connection lost")), status = 200)

    /** A body that fails on the first read (Ktor: a cancelled ByteChannel). */
    private fun failingSource(error: Throwable) = object : okio.Source {
        override fun read(sink: okio.Buffer, byteCount: Long): Long = throw error
        override fun timeout() = okio.Timeout.NONE
        override fun close() {}
    }
}
