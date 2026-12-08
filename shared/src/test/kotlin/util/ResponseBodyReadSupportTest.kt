package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Ktor 3.6.1 reports a cut body as CancellationException("Receive failed"); the app must see an IOException. */
class ResponseBodyReadSupportTest {
    @Test fun aCancellationWrappingATransportFailureBecomesAnIoException(): Unit = runBlocking {
        val transport = IOException("connection lost")
        val error = assertFailsWith<IOException> {
            readResponseBody<Unit> { throw CancellationException("Receive failed", transport) }
        }
        // The transport exception itself, as Ktor 3.6.0 delivered it: retry checks that
        // look at the type or stop at a CancellationException in the chain keep working.
        assertSame(transport, error)
        assertTrue(error.suppressedExceptions.any { it is CancellationException })
    }

    @Test fun aPureCancellationStillPropagates(): Unit = runBlocking {
        val cancelled = CancellationException("caller cancelled")
        val error = assertFailsWith<CancellationException> { readResponseBody<Unit> { throw cancelled } }
        assertSame(cancelled, error)
    }

    @Test fun cancellingTheReaderIsNotTurnedIntoAFailure(): Unit = runBlocking {
        val reader = async(start = CoroutineStart.UNDISPATCHED) {
            readResponseBody<Unit> {
                try { awaitCancellation() } catch (e: CancellationException) {
                    throw CancellationException("Receive failed", IOException("closed by the cancel"))
                }
            }
        }
        yield()
        reader.cancel()
        assertFailsWith<CancellationException> { reader.await() }
    }

    @Test fun aTimeoutBehindTheCancellationKeepsItsKind(): Unit = runBlocking {
        val timeout = java.net.SocketTimeoutException("read timed out")
        val error = assertFailsWith<java.net.SocketTimeoutException> {
            readResponseBody<Unit> { throw CancellationException("Receive failed", timeout) }
        }
        assertSame(timeout, error)
    }

    @Test fun aSelfReferencingOrDeepCancellationChainEnds() {
        val self = object : CancellationException("loop") { override val cause: Throwable get() = this }
        kotlin.test.assertNull(transportCauseOf(self))
        var deep: Throwable = CancellationException("0")
        repeat(40) { deep = CancellationException("x", deep) }
        kotlin.test.assertNull(transportCauseOf(deep))
    }

    @Test fun aCutBodyReadThroughThePortFailsAsAnIoException(): Unit = runBlocking {
        val cut = object : okio.Source {
            override fun read(sink: okio.Buffer, byteCount: Long): Long = throw IOException("response connection lost")
            override fun timeout() = okio.Timeout.NONE
            override fun close() {}
        }
        val client = FakeHttp(HttpStack.OkHttp) { respondStream(cut, 200) }
        try {
            assertFailsWith<IOException> {
                client.http.execute(HttpRequestSpec(HttpMethodName.GET, "https://example.com/")) { response ->
                    readResponseBody { response.body.readUtf8() }
                }
            }
        } finally { client.close() }
    }
}
