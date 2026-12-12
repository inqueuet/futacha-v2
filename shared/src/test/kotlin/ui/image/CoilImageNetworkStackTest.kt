package com.valoser.futacha.shared.ui.image

import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.network.httpHeaders
import coil3.network.NetworkHeaders
import com.valoser.futacha.shared.media.transport.CoilImageNetwork
import com.valoser.futacha.shared.network.FutabaBrowserIdentity
import com.valoser.futacha.shared.media.transport.FutachaImageTransport
import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.network.PostingBrowser
import com.valoser.futacha.shared.media.transport.coilImageNetwork
import com.valoser.futacha.shared.network.http.createRootOkHttpClient
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.network.imageFake
import com.valoser.futacha.shared.media.transport.createAndroidImageTransport
import com.valoser.futacha.shared.network.memoryCookies
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.Path.Companion.toOkioPath
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * 10-8: Coil's network layer . OkHttpCoil = coil-network-okhttp over the image OkHttpClient
 * (10-8; the only mode since 10-9 removed the Ktor image transport and the Ktor Coil path). Requests, cookies, hop
 * rules, cache and cancellation.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoilImageNetworkStackTest(private val mode: Mode) {
    enum class Mode(val stack: HttpStack) {
        OkHttpCoil(HttpStack.OkHttp),
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun modes(): List<Array<Any>> = Mode.entries.map { arrayOf<Any>(it) }
    }

    private class FakeBrowser : PostingBrowser {
        override suspend fun userAgent() = "TestWebView/1.0"
        override suspend fun evaluate(pageUrl: String, html: String, script: String) = ""
    }

    @BeforeTest fun setUp() = FutabaBrowserIdentity.resetForTest(FakeBrowser())
    @AfterTest fun tearDown() = FutabaBrowserIdentity.resetForTest(null)

    private val app get() = org.robolectric.RuntimeEnvironment.getApplication()

    private fun png(): ByteArray = ByteArrayOutputStream().also {
        android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
            .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private fun transportOf(fake: FakeHttp): FutachaImageTransport =
        FutachaImageTransport(fake.http, fake.okHttpClient!!)

    private fun loader(network: CoilImageNetwork, diskCache: DiskCache? = null) = buildFutachaImageLoader(
        platformContext = app,
        fetcherDispatcher = Dispatchers.IO,
        decoderDispatcher = Dispatchers.Default,
        memoryCache = MemoryCache.Builder().maxSizeBytes(1024 * 1024L).build(),
        diskCache = diskCache,
        pressureGate = AdaptiveImageRequestGate(ImageMemoryPressurePolicy(ImageMemoryPressureLevel.NORMAL, 2, 1024 * 1024L, 1)),
        imageHttpClient = network,
    )

    private fun network(transport: FutachaImageTransport) = coilImageNetwork(transport, null)!!

    private fun request(url: String, referer: String? = null) = ImageRequest.Builder(app).data(url)
        .memoryCachePolicy(CachePolicy.DISABLED)
        .apply { if (referer != null) httpHeaders(NetworkHeaders.Builder().set("Referer", referer).build()) }
        .build()

    @Test fun futabaImageCarriesRefererCookieAndBrowserIdentity() = runBlocking<Unit> {
        val cookies: PersistentCookieStorage = memoryCookies()
        cookies.save("https://may.2chan.net/b/", listOf("cxyl=15x4x2; Path=/"), null)
        val image = png()
        val fake = imageFake(mode.stack, cookies) { respond(image, 200, mapOf("Content-Type" to "image/png")) }
        val loader = loader(network(transportOf(fake)))
        try {
            val result = loader.execute(request("https://may.2chan.net/b/thumb/1s.png", referer = "https://may.2chan.net/b/res/1.htm"))
            assertIs<SuccessResult>(result, (result as? ErrorResult)?.throwable?.toString())
            val sent = fake.requests.single()
            assertEquals("https://may.2chan.net/b/res/1.htm", sent.header("Referer"))
            assertEquals("cxyl=15x4x2", sent.header("Cookie"))
            assertEquals("TestWebView/1.0", sent.header("User-Agent"))
        } finally { loader.shutdown(); fake.close() }
    }

    @Test fun cacheOnlyMissNeverReachesTheNetwork() = runBlocking<Unit> {
        val fake = imageFake(mode.stack) { respond(png()) }
        val loader = loader(network(transportOf(fake)))
        try {
            val result = loader.execute(ImageRequest.Builder(app).data("https://may.2chan.net/b/thumb/2s.png")
                .networkCachePolicy(CachePolicy.DISABLED).build())
            assertIs<ImageNotCachedException>(assertIs<ErrorResult>(result).throwable)
            assertEquals(0, fake.requests.size)
        } finally { loader.shutdown(); fake.close() }
    }

    @Test fun imageRedirectToAnImageIsFollowedAndToAScriptIsRefused() = runBlocking<Unit> {
        val image = png()
        val fake = imageFake(mode.stack) { req ->
            when {
                req.url.endsWith("/a.png") -> respond("", 302, mapOf("Location" to "https://img.2chan.net/b/src/a.png?x"))
                req.url.contains("/b.png") -> respond("", 302, mapOf("Location" to "https://may.2chan.net/b/futaba.php?res=1"))
                else -> respond(image, 200, mapOf("Content-Type" to "image/png"))
            }
        }
        val loader = loader(network(transportOf(fake)))
        try {
            assertIs<SuccessResult>(loader.execute(request("https://may.2chan.net/b/src/a.png")))
            assertEquals(listOf("https://may.2chan.net/b/src/a.png", "https://img.2chan.net/b/src/a.png?x"), fake.requests.map { it.url })
            val refused = loader.execute(request("https://may.2chan.net/b/src/b.png"))
            assertIs<ErrorResult>(refused)
            // The php hop is never sent (and never retried by the hop rules).
            assertTrue(fake.requests.none { it.url.contains(".php") }, fake.requests.map { it.url }.toString())
        } finally { loader.shutdown(); fake.close() }
    }

    @Test fun aBodyCutOffMidwayIsAnImageFailureNotACancellation() = runBlocking<Unit> {
        val fake = imageFake(mode.stack) {
            respondStream(object : Source {
                var sent = false
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (!sent) { sent = true; sink.writeUtf8("\u0089PNG partial"); return 12 }
                    throw IOException("connection reset mid-body")
                }
                override fun timeout() = Timeout.NONE
                override fun close() {}
            }, 200, mapOf("Content-Type" to "image/png"))
        }
        val loader = loader(network(transportOf(fake)))
        try {
            // execute() would throw if the cut-off were reported as a cancellation.
            val result = loader.execute(request("https://may.2chan.net/b/src/c.png"))
            assertIs<ErrorResult>(result)
            assertTrue(result.throwable !is kotlinx.coroutines.CancellationException, result.throwable.toString())
        } finally { loader.shutdown(); fake.close() }
    }

    @Test fun cancellingTheImageRequestStopsTheCall() = runBlocking<Unit> {
        val server = MockWebServer()
        server.enqueue(MockResponse.Builder().headersDelay(30, TimeUnit.SECONDS).body("late").build())
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        val transport = createAndroidImageTransport(memoryCookies(), createRootOkHttpClient())
        val loader = loader(network(transport))
        try {
            val job = async(Dispatchers.IO) { loader.execute(request("http://127.0.0.1:${server.port}/b/src/d.png")) }
            assertTrue(server.takeRequest(10, TimeUnit.SECONDS) != null, "request never reached the server")
            val started = System.nanoTime()
            job.cancel()
            withTimeout(5_000) { job.join() }
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 5_000)
            transport.okHttp?.let { client ->
                val deadline = System.currentTimeMillis() + 5_000
                while (client.dispatcher.runningCallsCount() > 0 && System.currentTimeMillis() < deadline) Thread.sleep(20)
                assertEquals(0, client.dispatcher.runningCallsCount(), "the OkHttp call kept running after the cancel")
            }
        } finally { loader.shutdown(); transport.close(); server.close() }
    }

    /** 10-9: written by Coil on the image OkHttpClient (the Ktor writer of 10-8 is gone with Ktor). */
    @Test fun aDiskCacheWrittenEarlierIsReadOffline() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("coil-cache").toOkioPath()
        val image = png()
        val url = "https://may.2chan.net/b/thumb/9s.png"
        val writer = imageFake(HttpStack.OkHttp) { respond(image, 200, mapOf("Content-Type" to "image/png")) }
        val writeCache = DiskCache.Builder().directory(dir).maxSizeBytes(1024 * 1024L).build()
        val writeLoader = loader(network(transportOf(writer)), writeCache)
        assertIs<SuccessResult>(writeLoader.execute(request(url)))
        writeLoader.shutdown(); writeCache.shutdown(); writer.close()

        val reader = imageFake(mode.stack) { respondError(500) }
        val readCache = DiskCache.Builder().directory(dir).maxSizeBytes(1024 * 1024L).build()
        val readLoader = loader(network(transportOf(reader)), readCache)
        try {
            val result = readLoader.execute(ImageRequest.Builder(app).data(url).memoryCachePolicy(CachePolicy.DISABLED)
                .networkCachePolicy(CachePolicy.DISABLED).build())
            assertIs<SuccessResult>(result, (result as? ErrorResult)?.throwable?.toString())
            assertEquals(0, reader.requests.size)
        } finally { readLoader.shutdown(); readCache.shutdown(); reader.close() }
    }
}
