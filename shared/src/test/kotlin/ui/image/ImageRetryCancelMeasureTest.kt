package com.valoser.futacha.shared.ui.image

import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.valoser.futacha.shared.network.FutabaBrowserIdentity
import com.valoser.futacha.shared.network.PostingBrowser
import com.valoser.futacha.shared.media.transport.coilImageNetwork
import com.valoser.futacha.shared.media.transport.createAndroidImageTransport
import com.valoser.futacha.shared.network.http.createRootOkHttpClient
import com.valoser.futacha.shared.network.memoryCookies
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertIs

/**
 * Phase 14 stage 3 (design 5, 12-B3): an image whose server answers 503 is retried after a pause, and the pause of the
 * image OkHttpClient sleeps on its OkHttp thread. Pages closed one after another cancel their requests during that
 * pause. Recorded: how long the next page's image takes, with 10 such cancelled requests before it and without them.
 * The design fixes the pause when the difference is half a retry pause or more (the first pause is 1–2 s).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageRetryCancelMeasureTest {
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

    @Test fun nextImageAfterCancelledRetries() = runBlocking<Unit> {
        val image = png()
        val failures = AtomicInteger()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.url.encodedPath.contains("/bad")) {
                    failures.incrementAndGet()
                    MockResponse.Builder().code(503).body("busy").build()
                } else {
                    MockResponse.Builder().code(200).addHeader("Content-Type", "image/png").body(Buffer().write(image)).build()
                }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        val base = "http://127.0.0.1:${server.port}/b/src/"
        val transport = createAndroidImageTransport(memoryCookies(), createRootOkHttpClient())
        val loader = buildFutachaImageLoader(
            platformContext = app,
            fetcherDispatcher = Dispatchers.IO,
            decoderDispatcher = Dispatchers.Default,
            memoryCache = MemoryCache.Builder().maxSizeBytes(1024 * 1024L).build(),
            diskCache = null,
            // The app's gate in normal memory: 6 requests at once (DEFAULT_MAX_PARALLELISM).
            pressureGate = AdaptiveImageRequestGate(ImageMemoryPressurePolicy(ImageMemoryPressureLevel.NORMAL, 6, 1024 * 1024L, 1)),
            imageHttpClient = coilImageNetwork(transport, null)!!,
        )
        fun request(name: String) = ImageRequest.Builder(app).data(base + name).memoryCachePolicy(CachePolicy.DISABLED).build()
        try {
            fun timeNext(name: String): Long {
                val started = System.nanoTime()
                val result = runBlocking { loader.execute(request(name)) }
                assertIs<SuccessResult>(result)
                return (System.nanoTime() - started) / 1_000_000
            }
            timeNext("warm.png")
            val alone = (1..3).map { timeNext("alone$it.png") }

            // 10 pages opened and closed: each request has had its first 503 and is in the retry pause when cancelled.
            val jobs = (1..10).map { index -> async(Dispatchers.IO) { loader.execute(request("bad$index.png")) } }
            val deadline = System.currentTimeMillis() + 5_000
            while (failures.get() < 8 && System.currentTimeMillis() < deadline) delay(10)
            jobs.forEach { it.cancel() }
            val afterCancel = timeNext("next.png")
            val running = transport.okHttp?.dispatcher?.runningCallsCount()
            println("MEASURE|12-B3|alone=${alone}ms|afterCancel=${afterCancel}ms|firstFailures=${failures.get()}|okhttpRunningAfter=$running")
        } finally {
            loader.shutdown(); transport.close(); server.close()
        }
    }
}
