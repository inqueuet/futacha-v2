package com.valoser.futacha.shared.network.http

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.BufferedSource
import okio.buffer
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 14 stage 4 (11-S4): cancelling the coroutine while the call waits cancels the OkHttp call, and a response that
 * arrives after the cancel is closed (the same with the hand-written await and with OkHttp's executeAsync).
 */
class OkHttpCallCancellationTest {
    private val server = MockWebServer()

    @AfterTest fun tearDown() = server.close()

    private fun get(url: String) = HttpRequestSpec(HttpMethodName.GET, url)

    @Test fun cancellingWhileWaitingForTheHeadersCancelsTheCall() = runBlocking {
        server.enqueue(MockResponse.Builder().headersDelay(10, TimeUnit.SECONDS).body("late").build())
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        val ok = rootOkHttpBuilder().build()
        val port = OkHttpFutachaHttp(ok)
        val job = launch(Dispatchers.IO) { port.execute(get("http://127.0.0.1:${server.port}/x")) { it.status } }
        server.takeRequest(5, TimeUnit.SECONDS)
        val started = System.nanoTime()
        withTimeout(3_000) { job.cancelAndJoin() }
        assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(3), "the wait ends with the cancel")
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (ok.dispatcher.runningCallsCount() > 0 && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals(0, ok.dispatcher.runningCallsCount(), "the OkHttp call is cancelled too")
    }

    @Test fun aResponseArrivingAfterTheCancelIsClosed() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = AtomicBoolean(false)
        val ok = rootOkHttpBuilder().addInterceptor { chain ->
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(TrackedBody("late".toResponseBody(), closed))
                .build()
        }.build()
        val port = OkHttpFutachaHttp(ok)
        val job = launch(Dispatchers.IO) { port.execute(get("http://127.0.0.1:9/x")) { it.status } }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        withTimeout(3_000) { job.cancelAndJoin() }
        release.countDown()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!closed.get() && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue(closed.get(), "the late response's body is closed")
    }

    /**
     * A reader cancelled while its read is blocked in a silent body ends at once, and the body is never closed on the
     * reader's own thread (it closed it there, at times the main thread, while the read was blocked on another).
     */
    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun aReaderCancelledInABlockedReadNeverClosesTheBodyOnItsThread() = runBlocking {
        server.enqueue(MockResponse.Builder().bodyDelay(10, TimeUnit.SECONDS).body("late").build())
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        val closedOn = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val ok = rootOkHttpBuilder().addInterceptor { chain ->
            val response = chain.proceed(chain.request())
            val inner = response.body
            val source = object : okio.ForwardingSource(inner.source()) {
                override fun close() { closedOn += com.valoser.futacha.shared.util.currentThreadName(); super.close() }
            }.buffer()
            response.newBuilder().body(object : ResponseBody() {
                override fun contentType() = inner.contentType()
                override fun contentLength() = inner.contentLength()
                override fun source(): BufferedSource = source
                override fun close() { closedOn += com.valoser.futacha.shared.util.currentThreadName(); inner.close() }
            }).build()
        }.build()
        val port = OkHttpFutachaHttp(ok)
        val reading = CountDownLatch(1)
        kotlinx.coroutines.newSingleThreadContext("reader-caller").use { caller ->
            val job = launch(caller) {
                port.execute(get("http://127.0.0.1:${server.port}/x")) { view ->
                    reading.countDown()
                    view.readBodyChunk(ByteArray(16))
                }
            }
            assertTrue(reading.await(5, TimeUnit.SECONDS))
            Thread.sleep(200) // the read is blocked in the silent body
            val started = System.nanoTime()
            withTimeout(3_000) { job.cancelAndJoin() }
            assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(3), "the read ends with the cancel")
        }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (closedOn.isEmpty() && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue(closedOn.isNotEmpty(), "the body is closed")
        assertTrue(closedOn.none { it.startsWith("reader-caller") }, "closed on: $closedOn")
    }

    private class TrackedBody(private val inner: ResponseBody, private val closed: AtomicBoolean) : ResponseBody() {
        override fun contentType() = inner.contentType()
        override fun contentLength() = inner.contentLength()
        override fun source(): BufferedSource = inner.source()
        override fun close() { closed.set(true); inner.close() }
    }
}
