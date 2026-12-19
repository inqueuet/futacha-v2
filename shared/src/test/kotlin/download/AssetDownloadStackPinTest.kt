package com.valoser.futacha.shared.download

import com.valoser.futacha.shared.network.http.testing.BothStacksTest
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import okio.IOException
import okio.Source
import okio.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Phase 10 design 10-6 step 1: pins what the asset and model download client does today, on both stacks. Since 10-9
 * only the asset use of the root OkHttp setup ([assetDownloadFake]).
 */
class AssetDownloadStackPinTest(stack: HttpStack) : BothStacksTest(stack) {
    private val spec = AssetDistribution("https://model.test/model", 5, "model".encodeUtf8().sha256().hex())

    private fun run(handler: suspend FakeHttpScope.(FakeRequest) -> FakeResponse, block: suspend (HttpAssetDownloader, FakeHttp) -> Unit) {
        val fake = assetDownloadFake(stack, handler)
        runBlocking { HttpAssetDownloader(fake.http).use { block(it, fake) } }
        fake.close()
    }

    @Test fun redirectsAreFollowedWithoutCookiesAndAskForIdentityEncoding() = run({ r ->
        when {
            r.url.endsWith("/model") -> respondHeaders("", 302, listOf("Location" to "https://cdn.test/file", "Set-Cookie" to "s=1"))
            else -> respond("model", headers = mapOf("Content-Length" to "5"))
        }
    }) { d, fake ->
        val sink = Buffer()
        d.download(spec, sink)
        assertEquals("model", sink.readUtf8())
        assertEquals(listOf("https://model.test/model", "https://cdn.test/file"), fake.requests.map { it.url })
        fake.requests.forEach {
            assertEquals("identity", it.header("Accept-Encoding"))
            assertNull(it.header("Cookie"))
            assertNull(it.header("Range"))
        }
    }

    /** A Location that cannot be read, or that leaves https or carries a password, fails as a download (IOException). */
    @Test fun anUnusableRedirectIsAFailedDownload() {
        for (location in listOf("https://cdn.test:99999999/file", "http://cdn.test/file", "https://user:pw@cdn.test/file")) {
            run({ r ->
                if (r.url.endsWith("/model")) respondHeaders("", 302, listOf("Location" to location)) else respond("model")
            }) { d, fake ->
                val failure = assertFailsWith<IOException>(location) { d.download(spec, Buffer()) }
                assertEquals("モデル配布先の転送先が不正です", failure.message, location)
                assertEquals(1, fake.requests.size, location)
            }
        }
    }

    @Test fun aBodyLongerThanTheAssetIsStoppedWhileReading() = run({ respond("model and more") }) { d, _ ->
        val sink = Buffer()
        assertFailsWith<IOException> { d.download(spec, sink) }
        assertTrue(sink.size <= spec.bytes, "wrote ${sink.size} bytes past the cap")
    }

    @Test fun aBodyCutOffIsAnIOExceptionNotASuccess() = run({ respondStream(cutAfter("mo")) }) { d, _ ->
        val sink = Buffer()
        assertFailsWith<IOException> { d.download(spec, sink) }
        assertTrue(sink.size <= 2) // the part before the cut, if it was read before the failure
    }

    @Test fun resumeSendsRangeAndAppends() = run({ r ->
        assertEquals("bytes=2-", r.header("Range"))
        respond("del", 206, mapOf("Content-Range" to "bytes 2-4/5", "Content-Length" to "3"))
    }) { d, _ ->
        val sink = Buffer().writeUtf8("mo")
        d.resumeDownload(spec, sink, 2L)
        assertEquals("model", sink.readUtf8())
    }

    @Test fun cancellingStopsTheDownloadPromptly() {
        val started = CompletableDeferred<Unit>()
        run({ respondStream(stalled(started)) }) { d, _ ->
            val job = kotlinx.coroutines.coroutineScope {
                val job = async(Dispatchers.IO) { d.download(spec, Buffer()) }
                withTimeout(10_000) { started.await() }
                job.cancelAndJoin()
                job
            }
            assertTrue(job.isCancelled)
        }
    }

    private fun cutAfter(text: String): Source = object : Source {
        private var sent = false
        override fun read(sink: Buffer, byteCount: Long): Long {
            if (!sent) { sent = true; sink.writeUtf8(text); return text.length.toLong() }
            throw IOException("connection reset")
        }
        override fun timeout() = Timeout.NONE
        override fun close() {}
    }

    /** Sends one byte, then stalls (until closed, at most 3 s) as a silent server does. */
    private fun stalled(started: CompletableDeferred<Unit>): Source = object : Source {
        private var sent = false
        @Volatile private var isClosed = false
        override fun read(sink: Buffer, byteCount: Long): Long {
            if (!sent) { sent = true; sink.writeUtf8("m"); started.complete(Unit); return 1 }
            val until = System.currentTimeMillis() + 3_000
            while (!isClosed && System.currentTimeMillis() < until) Thread.sleep(20)
            throw IOException("closed")
        }
        override fun timeout() = Timeout.NONE
        override fun close() { isClosed = true }
    }
}

/** The asset download client of [stack] on a fake server. */
internal fun assetDownloadFake(
    stack: HttpStack,
    handler: suspend FakeHttpScope.(FakeRequest) -> FakeResponse,
): FakeHttp = FakeHttp(stack, okHttp = { assetDownloadUse() }, handler = handler)

class AssetDownloadOkHttpUseTest {
    @Test fun theOkHttpUseKeepsTodaysValues() {
        val c = com.valoser.futacha.shared.network.http.rootOkHttpBuilder().assetDownloadUse().build()
        assertEquals(30_000, c.connectTimeoutMillis); assertEquals(30_000, c.readTimeoutMillis); assertEquals(0, c.callTimeoutMillis)
        kotlin.test.assertFalse(c.followRedirects); kotlin.test.assertFalse(c.followSslRedirects); assertTrue(c.retryOnConnectionFailure)
        assertEquals(okhttp3.CookieJar.NO_COOKIES, c.cookieJar)
        assertTrue(c.interceptors.any { it === com.valoser.futacha.shared.network.MainThreadSafeResponseCloseInterceptor })
    }
}
