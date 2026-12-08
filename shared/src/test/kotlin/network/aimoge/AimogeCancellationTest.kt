package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.Source
import okio.Timeout
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Audit 2026-11-11 M4: a cancel while the body is being read must stay a cancel, not turn into
 * 「応答を読めませんでした」 (a runCatching around bodyAsText swallowed it).
 */
class AimogeCancellationTest {
    @Test
    fun aCancelWhileReadingTheBodyStaysACancel() = runTest {
        val started = CompletableDeferred<Unit>()
        // A body that never comes (the old test's ByteChannel nobody writes): blocks until the reader closes it.
        val body = object : Source {
            private val closed = CountDownLatch(1)
            override fun read(sink: Buffer, byteCount: Long): Long {
                closed.await(10, TimeUnit.SECONDS)
                throw IOException("closed")
            }
            override fun timeout() = Timeout.NONE
            override fun close() = closed.countDown()
        }
        val client = FakeHttp(HttpStack.OkHttp) { started.complete(Unit); respondStream(body, 200) }
        var caught: Throwable? = null
        withContext(Dispatchers.Default) {
            val job = launch {
                try { AimogeApi(client.http).boards() } catch (e: Throwable) { caught = e }
            }
            started.await()
            kotlinx.coroutines.delay(100)
            job.cancel()
            job.join()
        }
        client.close()
        assertTrue(caught is CancellationException, "got $caught")
    }
}
