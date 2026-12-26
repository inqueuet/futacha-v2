package com.valoser.futacha.shared.network.http

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Futaba closes its idle connections together, without a word: a page read a little later was asked for on one of them,
 * and the retry on the next, so a thread sometimes did not open though the network was fine.
 */
class IdleConnectionsTest {
    /** A server that keeps connections open until [closeIdle], as Futaba's does. */
    private class Site : AutoCloseable {
        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val open = Collections.synchronizedList(mutableListOf<Socket>())
        val connections = AtomicInteger()
        var together: CountDownLatch? = null
        val url = "http://127.0.0.1:${server.localPort}/"

        init {
            thread(isDaemon = true) {
                runCatching { while (true) { val socket = server.accept(); connections.incrementAndGet(); open += socket; thread(isDaemon = true) { serve(socket) } } }
            }
        }

        private fun serve(socket: Socket) = runCatching {
            val lines = socket.getInputStream().bufferedReader()
            while (true) {
                while ((lines.readLine() ?: return@runCatching).isNotEmpty()) Unit
                together?.run { countDown(); await() }
                socket.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".encodeToByteArray()); flush() }
            }
        }

        fun closeIdle() { synchronized(open) { open.forEach { it.close() }; open.clear() } }
        override fun close() { server.close(); closeIdle() }
    }

    private fun get(client: OkHttpClient, url: String) = client.newCall(Request.Builder().url(url).build()).execute().use { it.body.string() }

    /** [count] idle connections of [client], all closed by the site. */
    private fun Site.leaveDead(client: OkHttpClient, count: Int) {
        together = CountDownLatch(count)
        val reads = List(count) { thread { get(client, url) } }
        reads.forEach(Thread::join)
        together = null
        assertEquals(count, client.connectionPool.idleConnectionCount(), "idle connections were left")
        closeIdle()
        Thread.sleep(50)
    }

    @Test fun oneMoreTryIsEnoughHoweverManyConnectionsTheSiteClosed() {
        for (count in 1..5) Site().use { site ->
            val client = createRootOkHttpClient()
            site.leaveDead(client, count)
            // A caller with one retry of its own, as a thread's read has.
            val answer = runCatching { get(client, site.url) }.recoverCatching { if (it is IOException) get(client, site.url) else throw it }
            assertEquals("ok", answer.getOrNull(), "$count closed connections: ${answer.exceptionOrNull()}")
            assertEquals(count + 1, site.connections.get(), "$count closed connections: one new one is made")
        }
    }

    @Test fun aCancelledReadLeavesTheIdleConnections() {
        Site().use { site ->
            val client = createRootOkHttpClient()
            site.together = CountDownLatch(2)
            List(2) { thread { get(client, site.url) } }.forEach(Thread::join)
            val hold = CountDownLatch(2)
            site.together = hold
            val call: Call = client.newCall(Request.Builder().url(site.url).build())
            val read = thread { runCatching { call.execute().close() } }
            while (hold.count == 2L) Thread.sleep(5)
            call.cancel()
            read.join()
            hold.countDown()
            assertEquals(1, client.connectionPool.idleConnectionCount(), "the other one is still good")
        }
    }

    @Test fun everyUseOfTheRootHasTheRuleAndTheShortTime() {
        assertTrue(IDLE_CONNECTION_KEEP_ALIVE_SECONDS < 17, "Futaba closes an idle connection after 17 to 20 seconds")
        val root = createRootOkHttpClient()
        val uses = mapOf(
            "root" to root,
            "Futaba" to root.newBuilder().futabaUse(null).build(),
            "pictures" to root.newBuilder().imageUse(null).build(),
        )
        uses.forEach { (name, client) -> assertTrue(IdleConnectionsLeaveWithAFailedOne in client.networkInterceptors, name) }
    }
}
