package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpBodySpec
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.net.InetAddress
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * 10-5 step 1: what the あいもげ client puts on the wire, against a real socket: the header names and values the
 * stack adds on its own, the JSON POST's Content-Type (no "; charset=utf-8") and bytes, and the signed upload PUT.
 * The requests are built the way AimogeWrite / AimogeAuthApi build them (their base URL is fixed). Both stacks send
 * the same.
 */
class AimogeWireFormatPinTest {
    private fun newClient(): FutachaHttp = createAimogeFutachaHttp("9.9")

    private val server = MockWebServer()
    private val seen = Collections.synchronizedList(mutableListOf<RecordedRequest>())
    private lateinit var client: FutachaHttp

    private fun serve() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                return MockResponse.Builder().body("{}").build()
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        client = newClient()
    }

    private val base get() = "http://127.0.0.1:${server.port}"

    @AfterTest fun tearDown() {
        server.close()
    }

    private fun RecordedRequest.headerMap(): Map<String, List<String>> =
        headers.names().associate { it.lowercase() to headers.values(it) }.toSortedMap()

    private val common = listOf("X-Api-Version" to AIMOGE_API_VERSION, "Accept" to "application/json", "X-Board-Key" to "b")

    private suspend fun send(method: HttpMethodName, url: String, headers: List<Pair<String, String>>, body: HttpBodySpec? = null) =
        client.execute(HttpRequestSpec(method, url, headers, body)) { it.status }

    @Test fun getSendsOnlyTheseHeaders() = runBlocking {
        serve()
        send(HttpMethodName.GET, "$base/boards", common)
        val h = seen.single().headerMap()
        assertEquals(
            listOf("accept", "accept-encoding", "connection", "host", "user-agent", "x-api-version", "x-board-key"),
            h.keys.toList(),
        )
        assertEquals(listOf("application/json"), h["accept"])
        assertEquals(listOf("futacha/9.9"), h["user-agent"])
        assertEquals(listOf("b"), h["x-board-key"])
        assertEquals(listOf("gzip"), h["accept-encoding"])
    }

    @Test fun jsonPostKeepsAPlainJsonContentTypeAndUtf8Bytes() = runBlocking {
        serve()
        val body = """{"comment":"あいう","requestId":"r"}"""
        send(HttpMethodName.POST, "$base/threads/x/posts", common + ("x-aimg-token" to "t"), HttpBodySpec.Text(body, "application/json"))
        val r = seen.single()
        assertEquals("application/json", r.headers["Content-Type"])
        assertEquals("t", r.headers["x-aimg-token"])
        assertContentEquals(body.encodeToByteArray(), r.body!!.toByteArray())
        assertEquals(body.encodeToByteArray().size.toString(), r.headers["Content-Length"])
        assertEquals("futacha/9.9", r.headers["User-Agent"])
    }

    @Test fun uploadPutSendsTheMimeAndTheBytes() = runBlocking {
        serve()
        val bytes = ByteArray(300) { it.toByte() }
        send(HttpMethodName.PUT, "$base/upload?sig=1", emptyList(), HttpBodySpec.Bytes(bytes, "image/png"))
        val r = seen.single()
        assertEquals("image/png", r.headers["Content-Type"])
        assertContentEquals(bytes, r.body!!.toByteArray())
        assertEquals("futacha/9.9", r.headers["User-Agent"])
        // The stack's own Accept stays as today.
        assertEquals(listOf("*/*"), r.headerMap()["accept"])
    }

    @Test fun theOkHttpUseAloneStillSendsTheAppUserAgent() {
        serve()
        val ok = com.valoser.futacha.shared.network.http.rootOkHttpBuilder().aimogeUse("9.9").build()
        ok.newCall(okhttp3.Request.Builder().url("$base/x").build()).execute().close()
        assertEquals("futacha/9.9", seen.single().headers["User-Agent"])
    }
}
