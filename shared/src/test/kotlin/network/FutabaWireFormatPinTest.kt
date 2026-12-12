package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpBodySpec
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.createRootOkHttpClient
import com.valoser.futacha.shared.network.http.decodeResponseText
import com.valoser.futacha.shared.network.http.get
import com.valoser.futacha.shared.network.http.readBytesCapped
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import java.net.InetAddress
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import com.valoser.futacha.shared.media.transport.createAndroidImageTransport

/**
 * 10-4 step 1: pins what today's Futaba and image clients put on the wire (header names and values the stack adds
 * on its own; Ktor 3.6 sent Accept but no Accept-Charset) and how a response body becomes text, against a real socket.
 * 10-9: the Futaba and image ports on OkHttp (the Ktor stack is gone); the wire is still the one pinned on Ktor.
 */
class FutabaWireFormatPinTest {
    private val server = MockWebServer()
    private val seen = Collections.synchronizedList(mutableListOf<RecordedRequest>())

    private fun serve(handler: (RecordedRequest) -> MockResponse = { MockResponse.Builder().body("ok").build() }) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse { seen += request; return handler(request) }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    private val base get() = "http://127.0.0.1:${server.port}"
    private val storage = PersistentCookieStorage(InMemoryFileSystem(), "cookies.json")

    private fun futaba(): FutachaHttp = createFutabaHttpClients(null, storage, createRootOkHttpClient()).http

    private suspend fun FutachaHttp.text(url: String): String =
        get(url) { decodeResponseText(it.readBytesCapped(Long.MAX_VALUE), it.headers["Content-Type"]) }

    @AfterTest fun tearDown() = server.close()

    /** The headers the stack adds itself (no caller headers): names in order, Host/User-Agent values excluded. */
    private fun RecordedRequest.stackHeaders(): Map<String, String> =
        headers.names().associateWith { headers[it]!! } - setOf("Host", "User-Agent")

    @Test fun getSendsTheKtorDefaultHeaders() = runBlocking {
        serve()
        futaba().text("$base/b/res/1.htm")
        assertEquals(
            mapOf(
                "Accept" to "*/*",
                "Connection" to "Keep-Alive",
                "Accept-Encoding" to "gzip",
            ),
            seen.single().stackHeaders(),
        )
        assertEquals("ktor-client", seen.single().headers["User-Agent"])
    }

    @Test fun imageGetSendsTheSameDefaultHeaders() = runBlocking {
        serve()
        val images = createAndroidImageTransport(storage, createRootOkHttpClient())
        try { images.http.text("$base/b/src/1.jpg") } finally { images.close() }
        assertEquals(
            mapOf("Accept" to "*/*", "Connection" to "Keep-Alive", "Accept-Encoding" to "gzip"),
            seen.single().stackHeaders(),
        )
    }

    @Test fun formPostSendsUtf8FormEncoding() = runBlocking {
        serve()
        futaba().execute(HttpRequestSpec(HttpMethodName.POST, "$base/b/futaba.php", body = HttpBodySpec.Form(listOf("com" to "本文 a+b*~")))) {
            it.readBytesCapped(Long.MAX_VALUE)
        }
        val r = seen.single()
        assertEquals("application/x-www-form-urlencoded; charset=UTF-8", r.headers["Content-Type"])
        assertEquals("*/*", r.headers["Accept"])
        assertNull(r.headers["Accept-Charset"])
        assertEquals("com=%E6%9C%AC%E6%96%87+a%2Bb%2A~", r.body!!.utf8())
    }

    @Test fun cookiesGoOutAsOneHeader() = runBlocking {
        serve { MockResponse.Builder().addHeader("Set-Cookie", "a=1; Path=/").addHeader("Set-Cookie", "b=2").body("ok").build() }
        futaba().let { c ->
            c.text("$base/b/")
            c.text("$base/b/res/1.htm")
        }
        assertNull(seen[0].headers["Cookie"])
        assertEquals("a=1; b=2", seen[1].headers["Cookie"])
    }

    @Test fun shiftJisBodyIsDecodedByItsCharsetAndUtf8WithoutOne() = runBlocking {
        val sjis = "ふたば".toByteArray(charset("Shift_JIS"))
        serve { r ->
            val b = MockResponse.Builder().body(Buffer().write(sjis))
            if (r.url.encodedPath == "/sjis") b.addHeader("Content-Type", "text/html; charset=Shift_JIS")
            else b.addHeader("Content-Type", "text/html")
            b.build()
        }
        futaba().let { c ->
            assertEquals("ふたば", c.text("$base/sjis"))
            assertEquals(sjis.decodeToString(), c.text("$base/none"))
        }
    }
}
