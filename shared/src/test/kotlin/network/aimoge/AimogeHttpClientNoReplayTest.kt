package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.network.http.HttpBodySpec
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * AM-B4: the あいもげ client never sends a write twice. A local server reads each request and drops the connection
 * without an answer (the way a dropped line looks); every write shape must reach it exactly once.
 */
class AimogeHttpClientNoReplayTest {
    @Test
    fun aDroppedConnectionIsNotRetriedForAnyWriteShape() = runBlocking {
        val shapes = listOf(
            HttpMethodName.POST to "/threads/x/posts",        // a reply
            HttpMethodName.POST to "/uploads/presign",        // presign
            HttpMethodName.DELETE to "/posts/x",              // self-delete
            HttpMethodName.PUT to "/posts/x/reactions/up",    // そうだね
            HttpMethodName.PUT to "/posts/x/del",             // del
        )
        for ((method, path) in shapes) {
            val received = AtomicInteger()
            val server = MockWebServer()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    received.incrementAndGet()
                    // Read the request, then drop the line with no answer.
                    return MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
                }
            }
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val client = createAimogeFutachaHttp("test")
            try {
                val failed = runCatching {
                    client.execute(
                        HttpRequestSpec(method, "http://127.0.0.1:${server.port}$path", body = HttpBodySpec.Text("{\"requestId\":\"r\"}")),
                    ) { it.status }
                }.isFailure
                assertTrue(failed, "$method $path should fail")
                assertEquals(1, received.get(), "$method $path reached the server ${received.get()} times")
            } finally {
                server.close()
            }
        }
    }
}
