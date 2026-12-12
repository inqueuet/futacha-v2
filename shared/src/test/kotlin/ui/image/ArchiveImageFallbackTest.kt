package com.valoser.futacha.shared.ui.image

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import coil3.network.okhttp.asNetworkClient
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import coil3.PlatformContext
import coil3.memory.MemoryCache
import coil3.request.*
import com.valoser.futacha.shared.ui.toshiaki.fetchCompatArchiveThreadPage
import kotlinx.coroutines.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.*

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class ArchiveImageFallbackTest {
    private val forest = "https://futabaforest.net/b/src/123.jpg"
    private val futapo = "https://kako.futakuro.com/futa/may_b/456/123.jpg"
    private val bytes = ByteArrayOutputStream().apply {
        ImageIO.write(BufferedImage(32, 24, BufferedImage.TYPE_INT_RGB).apply {
            for (x in 0 until width) for (y in 0 until height) setRGB(x, y, 0x33cc55)
        }, "png", this)
    }.toByteArray()

    private fun loader(client: FakeHttp) = buildFutachaImageLoader(
        platformContext = org.robolectric.RuntimeEnvironment.getApplication(),
        fetcherDispatcher = Dispatchers.IO,
        decoderDispatcher = Dispatchers.Default,
        memoryCache = MemoryCache.Builder().maxSizeBytes(1024 * 1024L).build(),
        diskCache = null,
        pressureGate = AdaptiveImageRequestGate(ImageMemoryPressurePolicy(ImageMemoryPressureLevel.NORMAL, 2, 1024 * 1024L, 1)),
        imageHttpClient = com.valoser.futacha.shared.media.transport.CoilImageNetwork(client.okHttpClient!!.asNetworkClient(), null)
    )

    @Test fun futapoPlaceholderIsRecoveredAsDecodedImageFromForest() = runBlocking {
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val source = "https://kako.futakuro.com/futa/may_b/456/"
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            requests += request.url
            when (request.url) {
                source -> respond("""<div class="thre"><span class="cno">No.456</span>
                    <a href="$futapo">123.jpg</a><a href="http://kako.futakuro.com/futa/404.png">
                    <img src="http://kako.futakuro.com/futa/404s.png"></a><blockquote>OP</blockquote></div>""")
                futapo -> respond("missing", 404)
                forest -> respond(bytes, headers = mapOf("Content-Type" to "image/png"))
                else -> error("Unexpected request: ${request.url}")
            }
        }
        val loader = loader(client)
        try {
            val post = fetchCompatArchiveThreadPage(client.http, source).posts.single()
            for (url in listOf(post.thumbnailUrl, post.imageUrl)) {
                val result = loader.execute(ImageRequest.Builder(org.robolectric.RuntimeEnvironment.getApplication()).data(url).build())
                assertIs<SuccessResult>(result, (result as? ErrorResult)?.throwable.toString())
                assertEquals(32, result.image.width)
                assertEquals(24, result.image.height)
            }
            assertTrue(forest in requests)
            assertFalse(requests.any { "/404" in it })
        } finally { loader.shutdown(); client.close() }
    }

    @Test fun forestMissingThumbnailUsesSameThumbnailOnArchive() = runBlocking {
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val thumb = forest.replace("/src/123.jpg", "/thumb/123s.jpg")
        val target = "https://may.inqueuet.com/b/thumb/123s.jpg"
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            requests += request.url
            if (request.url == target) respond(bytes)
            else respond("gone", 410)
        }
        val loader = loader(client)
        try {
            val result = loader.execute(ImageRequest.Builder(org.robolectric.RuntimeEnvironment.getApplication()).data(thumb).build())
            assertIs<SuccessResult>(result)
            assertEquals(listOf(thumb, target), requests)
        } finally { loader.shutdown(); client.close() }
    }

    @Test fun retainedLiveImageUrlAlsoRecoversAfterThreadHasDisappeared() = runBlocking {
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val live = "https://may.2chan.net/b/src/123.jpg"
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            requests += request.url
            if (request.url == forest) respond(bytes)
            else respond("missing", 404)
        }
        val loader = loader(client)
        try {
            val result = loader.execute(ImageRequest.Builder(org.robolectric.RuntimeEnvironment.getApplication()).data(live).build())
            assertIs<SuccessResult>(result)
            assertEquals(live, requests.first())
            assertEquals(forest, requests.last())
            assertEquals(listOf(live, forest), requests)
        } finally { loader.shutdown(); client.close() }
    }

    @Test fun liveExtensionRecoveryStillWorksWithoutRepeatingArchiveSearch() = runBlocking {
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val live = "https://may.2chan.net/b/src/123.jpg"
        val png = live.replace(".jpg", ".png")
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            requests += request.url
            if (request.url == png) respond(bytes)
            else respond("missing", 404)
        }
        val loader = loader(client)
        try {
            val result = loader.execute(ImageRequest.Builder(org.robolectric.RuntimeEnvironment.getApplication()).data(live)
                .futabaExtensionFallbackPolicy(FutabaExtensionFallbackPolicy(allowVideoFallback = false)).build())
            assertIs<SuccessResult>(result)
            assertEquals(png, requests.last())
            assertEquals(archiveImageFallbackCandidates(live), requests.filterNot { "may.2chan.net" in it })
        } finally { loader.shutdown(); client.close() }
    }

    @Test fun nonMissingFailuresDoNotProbeMirrors() = runBlocking {
        for (status in listOf(403, 500)) {
            val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
            val client = FakeHttp(HttpStack.OkHttp) { request ->
                requests += request.url
                respond("failure", status)
            }
            val loader = loader(client)
            try {
                assertIs<ErrorResult>(loader.execute(ImageRequest.Builder(org.robolectric.RuntimeEnvironment.getApplication()).data(forest).build()))
                // The transport may retry a 500 at the original URL.
                assertEquals(listOf(forest), requests.distinct())
            } finally { loader.shutdown(); client.close() }
        }
    }

    @Test fun cancellationStopsMirrorRequest() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        // OkHttp runs the fake on its own thread, which a cancelled call does not interrupt (MockEngine's handler was
        // cancelled with the request): the mirror request waits until its OkHttp call is cancelled instead.
        val mirrorCall = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>()
        val client = FakeHttp(HttpStack.OkHttp, okHttp = {
            addInterceptor { chain ->
                if (chain.request().url.host != "kako.futakuro.com") mirrorCall.set(chain.call())
                chain.proceed(chain.request())
            }
        }) { request ->
            if (request.host == "kako.futakuro.com") respond("missing", 404)
            else {
                started.complete(Unit)
                withTimeoutOrNull(10_000) { while (!mirrorCall.get()!!.isCanceled()) delay(10) }
                    ?.let { cancelled.complete(Unit) }
                respondError(404)
            }
        }
        val loader = loader(client)
        try {
            val job = launch { loader.execute(ImageRequest.Builder(org.robolectric.RuntimeEnvironment.getApplication()).data(futapo).build()) }
            withTimeout(3_000) { started.await() }
            job.cancelAndJoin()
            withTimeout(3_000) { cancelled.await() }
        } finally { loader.shutdown(); client.close() }
    }

    @Test fun missingOnEveryMirrorReturnsErrorWithoutExtensionFanOut() = runBlocking {
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            requests += request.url
            respond("missing", 404)
        }
        val loader = loader(client)
        try {
            assertIs<ErrorResult>(loader.execute(ImageRequest.Builder(org.robolectric.RuntimeEnvironment.getApplication()).data(futapo).build()))
            assertEquals(listOf(futapo) + archiveImageFallbackCandidates(futapo), requests)
        } finally { loader.shutdown(); client.close() }
    }

    @Test fun candidateMappingsKeepBoardFileAndThumbnailAndExcludeUnrelatedUrls() {
        assertEquals(listOf(forest, "https://may.inqueuet.com/b/src/123.jpg",
            "https://dev2.ftbucket.info/scdev2/cont/may.2chan.net_b_res_456/img/123.jpg"), archiveImageFallbackCandidates(futapo))
        assertEquals(listOf("https://img.inqueuet.com/b/thumb/123s.jpg"),
            archiveImageFallbackCandidates("https://dev2.ftbucket.info/scdev2/cont/img.2chan.net_b_res_456/thumb/123s.jpg"))
        for (url in listOf("https://example.com/b/src/123.jpg", "$forest?token=secret",
            "https://futabaforest.net.evil.test/b/src/123.jpg", forest.replace("jpg", "webm"),
            "https://kako.futakuro.com/futa/404.png", "file:///b/src/123.jpg")) {
            assertEquals(emptyList(), archiveImageFallbackCandidates(url), url)
        }
    }
}
