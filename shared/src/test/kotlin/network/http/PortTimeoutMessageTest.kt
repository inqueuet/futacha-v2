package com.valoser.futacha.shared.network.http

import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.service.withMediaSaveSource
import kotlinx.coroutines.runBlocking
import java.io.InterruptedIOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * 10-7c: the save paths read through the port. A request timeout is the hop watch's HopTimeoutException (an
 * InterruptedIOException; Ktor's HttpRequestTimeoutException went with Ktor in 10-9); it keeps the user-facing
 * 「ダウンロードがタイムアウトしました」. Any other InterruptedIOException is not a timeout message.
 */
class PortTimeoutMessageTest {
    private fun failing(error: Throwable) = object : FutachaHttp {
        override suspend fun <T> execute(request: HttpRequestSpec, block: suspend (HttpResponseView) -> T): T = throw error
    }

    private val url = "https://may.2chan.net/b/src/1.jpg"

    @Test fun hopTimeoutIsTheDownloadTimeout(): Unit = runBlocking {
        val cause = HopTimeoutException(url, 1)
        val error = assertFailsWith<IllegalStateException> {
            withMediaSaveSource(failing(cause), InMemoryFileSystem(), url) { }
        }
        assertEquals("ダウンロードがタイムアウトしました", error.message)
        assertSame(cause, error.cause)
    }

    @Test fun anotherInterruptedReadIsNotRenamed(): Unit = runBlocking {
        val cause = InterruptedIOException("timeout")
        val error = assertFailsWith<InterruptedIOException> {
            withMediaSaveSource(failing(cause), InMemoryFileSystem(), url) { }
        }
        assertSame(cause, error)
    }

    @Test fun timeoutClassification() {
        assertTrue(isHttpRequestTimeout(HopTimeoutException(url, 1)))
        assertFalse(isHttpRequestTimeout(java.net.SocketTimeoutException()))
    }
}
