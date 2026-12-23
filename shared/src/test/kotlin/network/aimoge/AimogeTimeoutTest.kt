package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.network.http.HopTimeoutException
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 10-7b: on the port the あいもげ timeouts are OkHttp's call timeout (InterruptedIOException "timeout"), its read
 * timeout (SocketTimeoutException) or a hop watchdog's HopTimeoutException, no longer Ktor's
 * HttpRequestTimeoutException. A write must still say 「時間切れ」, a read must still say 「接続できませんでした」.
 */
class AimogeTimeoutTest {
    private val stack = HttpStack.OkHttp

    private val timeouts = listOf(
        { InterruptedIOException("timeout") },
        { SocketTimeoutException("Read timed out") },
        { HopTimeoutException("https://api.nijiurachan.net/altcha", 30_000) },
    )

    @Test fun aWriteThatTimesOutIsReportedAsATimeoutOnBothStacks() = runTest {
        for (make in timeouts) {
            FakeHttp(stack) { fail(make()) }.use { fake ->
                val e = assertFailsWith<AimogeNoAnswerException.Lost> { AimogeWriteApi(fake.http).altcha("aimg", "t") }
                assertTrue(e.timedOut, "$stack ${make()}")
            }
        }
    }

    /** Audit 2026-12-08 S05-01: only the signed PUT goes through the upload port; the API calls keep the 30 s one. */
    @Test fun onlyTheUploadGoesThroughTheUploadPort() = runTest {
        FakeHttp(stack) { respond("{}") }.use { main ->
            FakeHttp(stack) { respond("") }.use { upload ->
                val write = AimogeWriteApi(main.http, upload.http)
                write.altcha("aimg", "t")
                write.upload("https://upload.example/signed", "video/mp4", ByteArray(8))
                assertEquals(listOf("GET"), main.requests.map { it.method })
                assertEquals(listOf("PUT"), upload.requests.map { it.method })
            }
        }
    }

    /** A request refused before it left the phone is told apart from one that may have reached the server. */
    @Test fun aWriteRefusedBeforeItIsSentIsNotSent() = runTest {
        FakeHttp(stack) { fail(com.valoser.futacha.shared.network.RequestNotSentException("refused")) }.use { fake ->
            assertFailsWith<AimogeNoAnswerException.NotSent> { AimogeWriteApi(fake.http).altcha("aimg", "t") }
        }
    }

    @Test fun aWriteWithoutAConnectionIsNotATimeout() = runTest {
        FakeHttp(stack) { fail(IOException("connection refused")) }.use { fake ->
            val e = assertFailsWith<AimogeNoAnswerException.Lost> { AimogeWriteApi(fake.http).altcha("aimg", "t") }
            assertFalse(e.timedOut, "$stack")
        }
    }

    @Test fun aReadThatTimesOutKeepsTheConnectMessage() = runTest {
        for (make in timeouts) {
            FakeHttp(stack) { fail(make()) }.use { fake ->
                val e = assertFailsWith<NetworkException> { AimogeApi(fake.http).boards() }
                assertEquals("あいもげに接続できませんでした", e.message)
            }
        }
    }

    @Test fun aWrappedInterruptedReadIsATimeout() {
        assertTrue(isAimogeTimeout(IOException("wrapped", InterruptedIOException("timeout"))))
        assertFalse(isAimogeTimeout(IOException("Canceled")))
    }
}
