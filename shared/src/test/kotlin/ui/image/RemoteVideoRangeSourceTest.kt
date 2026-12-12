package com.valoser.futacha.shared.ui.image

import com.valoser.futacha.shared.media.transport.FutachaImageTransport
import com.valoser.futacha.shared.media.transport.createAndroidImageTransport
import com.valoser.futacha.shared.network.http.createRootOkHttpClient
import com.valoser.futacha.shared.network.memoryCookies
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * 2026-12-09 (A1): a remote video's first frame is read in ranges through the app's image OkHttpClient, not an
 * HttpURLConnection: the image request policy and the URL guard refuse a request before it is sent, and every redirect
 * hop is checked by the same rules.
 */
@RunWith(RobolectricTestRunner::class)
class RemoteVideoRangeSourceTest {
    private lateinit var server: MockWebServer
    private lateinit var transport: FutachaImageTransport

    @BeforeTest fun setUp() {
        server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        transport = createAndroidImageTransport(memoryCookies(), createRootOkHttpClient())
    }

    @AfterTest fun tearDown() {
        transport.close()
        server.close()
    }

    private fun base() = "http://127.0.0.1:${server.port}"
    private fun source(url: String) = RemoteVideoRangeSource(url, job = null, client = transport.okHttp)

    @Test fun aRangeIsReadThroughTheImageClient() {
        val bytes = ByteArray(1000) { it.toByte() }
        server.enqueue(MockResponse.Builder().code(206)
            .setHeader("Content-Range", "bytes 0-999/5000")
            .body(Buffer().write(bytes)).build())
        val source = source("${base()}/b/src/1.mp4")
        val buffer = ByteArray(100)
        assertEquals(100, source.readAt(0, buffer, 0, 100))
        assertContentEquals(bytes.copyOf(100), buffer)
        assertEquals(5000, source.size)
        val sent = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("bytes=0-262143", sent.headers["Range"])
        assertEquals("identity", sent.headers["Accept-Encoding"])
        source.close()
    }

    @Test fun aRedirectToAnotherVideoIsFollowed() {
        server.enqueue(MockResponse.Builder().code(302).setHeader("Location", "/b/src/2.mp4?x").build())
        server.enqueue(MockResponse.Builder().code(206)
            .setHeader("Content-Range", "bytes 0-3/4")
            .body(Buffer().write(byteArrayOf(1, 2, 3, 4))).build())
        val source = source("${base()}/b/src/1.mp4")
        val buffer = ByteArray(4)
        assertEquals(4, source.readAt(0, buffer, 0, 4))
        assertEquals("/b/src/1.mp4", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath)
        assertEquals("/b/src/2.mp4", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath)
    }

    @Test fun aRedirectToAScriptIsRefusedBeforeItIsSent() {
        server.enqueue(MockResponse.Builder().code(302).setHeader("Location", "/b/futaba.php?res=1").build())
        server.enqueue(MockResponse.Builder().code(206).setHeader("Content-Range", "bytes 0-0/1").body("x").build())
        val source = source("${base()}/b/src/1.mp4")
        assertFailsWith<IOException> { source.readAt(0, ByteArray(1), 0, 1) }
        assertEquals(1, server.requestCount)
        assertNull(server.takeRequest(1, TimeUnit.SECONDS)?.takeIf { it.url.encodedPath.contains("futaba.php") })
    }

    @Test fun anAmbiguousRedirectHopIsRefused() {
        server.enqueue(MockResponse.Builder().code(302).setHeader("Location", "http://user@127.0.0.1:${server.port}/b/src/2.mp4").build())
        server.enqueue(MockResponse.Builder().code(206).setHeader("Content-Range", "bytes 0-0/1").body("x").build())
        val source = source("${base()}/b/src/1.mp4")
        assertFailsWith<IOException> { source.readAt(0, ByteArray(1), 0, 1) }
        assertEquals(1, server.requestCount)
    }

    @Test fun aDisallowedOrAmbiguousUrlNeverReachesTheServer() {
        for (url in listOf(
            "${base()}/b/futaba.php/1.mp4",
            "http://user@127.0.0.1:${server.port}/b/src/1.mp4",
            "${base()}/b/src/../futaba.php.mp4",
        )) {
            assertFailsWith<IOException>(url) { source(url).readAt(0, ByteArray(1), 0, 1) }
        }
        assertEquals(0, server.requestCount)
    }
}
