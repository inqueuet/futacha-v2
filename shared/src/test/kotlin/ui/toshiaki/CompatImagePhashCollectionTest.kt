package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.testing.NeverCalled
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import com.valoser.futacha.shared.classic.*
import kotlinx.coroutines.*
import java.lang.reflect.Proxy
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class CompatImagePhashCollectionTest {
    @get:Rule val never = NeverCalled()

    private val png: ByteArray = ByteArrayOutputStream().also { out ->
        val image = BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until 32) for (y in 0 until 32) image.setRGB(x, y, if ((x / 4 + y / 4) % 2 == 0) 0xFFFFFF else 0x000000)
        ImageIO.write(image, "png", out)
    }.toByteArray()

    private fun client(slowPaths: Set<String> = emptySet()) = FakeHttp(HttpStack.OkHttp) { request ->
        if (request.encodedPath.substringAfterLast('/') in slowPaths) delay(5_000)
        respond(png, 200, mapOf("Content-Type" to "image/png"))
    }

    /** Unique URLs per test: fetched hashes are cached process-wide by URL. */
    private fun candidates(count: Int): List<Pair<String, String>> {
        val run = Random.nextLong().toULong().toString(16)
        return (1..count).map { "$it" to "https://img.test/$run/$it.png" }
    }

    /**
     * A video is never downloaded for a bitmap hash: its thumbnail stands for it, and with none nothing is fetched. Before,
     * the threads and the gallery sent the video's own address, which was downloaded, failed to decode, and was asked for
     * again on every open.
     */
    @Test fun aVideosHashIsItsThumbnailsAndAVideoIsNeverDownloaded() = runBlocking {
        val run = Random.nextLong().toULong().toString(16)
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        val http = FakeHttp(HttpStack.OkHttp) { request ->
            asked += request.url
            respond(png, 200, mapOf("Content-Type" to "image/png"))
        }
        try {
            val video = "https://img.test/$run/src/1.webm"
            val thumbnail = "https://img.test/$run/thumb/1s.jpg"
            val none = fetchCompatImagePhash(http.http, video)
            assertTrue(none.exceptionOrNull() is NoImageHashOfAVideo, "a video with no thumbnail: ${none.exceptionOrNull()}")
            assertEquals(emptyList<String>(), asked.toList())
            assertTrue(fetchCompatImagePhash(http.http, video, fallbackImageUrl = thumbnail).isSuccess)
            assertEquals(listOf(thumbnail), asked.toList())
        } finally { http.close() }
        // The one rule for which address stands for a post's media.
        assertEquals("https://x/src/1.png", toshiakiPhashImageUrl("https://x/src/1.png", "https://x/thumb/1s.jpg"))
        assertEquals("https://x/thumb/1s.jpg", toshiakiPhashImageUrl("https://x/src/1.mp4", "https://x/thumb/1s.jpg"))
        assertEquals(null, toshiakiPhashImageUrl("https://x/src/1.mp4", null))
        assertEquals(null, toshiakiPhashImageUrl("https://x/src/1.mp4", "https://x/src/1.webm"))
        assertEquals("https://x/thumb/1s.jpg", toshiakiPhashImageUrl(null, "https://x/thumb/1s.jpg"))
        // A thread's video post is hashed by its thumbnail, still keyed by its own media address or number.
        val videoPost = ClassicPostSnapshot(position = 1, postNo = "7", timestamp = "t", messageHtml = "",
            imageUrl = "https://img.test/b/src/7.mp4", thumbnailUrl = "https://img.test/b/thumb/7s.jpg")
        assertEquals(mapOf("https://img.test/b/thumb/7s.jpg" to listOf("https://img.test/b/src/7.mp4")),
            toshiakiImagePhashIdsByUrl(listOf(videoPost), keyByMediaUrl = true))
        assertEquals(mapOf("https://img.test/b/thumb/7s.jpg" to listOf("7")),
            toshiakiImagePhashIdsByUrl(listOf(videoPost), keyByMediaUrl = false))
    }

    private val anyRule = ClassicNgRule("any", ClassicNgKind.THREAD_IMAGE_PHASH, "*", "0123456789abcdef", 0L)

    @Test fun cancellingThreadHashingPersistsCompletedResultsBelowTheUiBatchSize() = runBlocking {
        val secondEntered = CompletableDeferred<Unit>()
        val urls = candidates(2)
        val saved = linkedMapOf<String, String>()
        val store = Proxy.newProxyInstance(ClassicStore::class.java.classLoader,
            arrayOf(ClassicStore::class.java)) { _, method, arguments ->
            when (method.name) {
                "loadImagePhashes" -> emptyMap<String, String>()
                "saveImagePhashes" -> { saved.putAll(arguments[0] as Map<String, String>); Unit }
                else -> error("Unexpected store method: ${method.name}")
            }
        } as ClassicStore
        val http = FakeHttp(HttpStack.OkHttp) { request ->
            if (request.url == urls[1].second) { secondEntered.complete(Unit); awaitCancellation() }
            respond(png, 200, mapOf("Content-Type" to "image/png"))
        }
        try {
            val posts = urls.mapIndexed { index, (id, url) -> ClassicPostSnapshot(index, id, timestamp = "", messageHtml = "", imageUrl = url) }
            // Sequential on purpose: with several slots the hang of the second image could be
            // entered before the first one is decoded (the concurrent case is covered below).
            val job = launch { judgeCompatPictures(http.http, store, posts, listOf(anyRule), 0, fetch = ImagePhashFetch(concurrency = 1)) {} }
            withTimeout(10_000) { secondEntered.await() }
            job.cancelAndJoin()
            assertTrue(saved.containsKey(classicImagePhashCachePreferenceKey(urls[0].second)))
            assertEquals(1, saved.size)
        } finally { http.close() }
    }

    @Test
    fun partialResultsArePublishedInBatchesAndAtTheEnd() = runBlocking {
        val partials = mutableListOf<Int>()
        val http = client()
        try {
            val result = collectCompatImagePhashes(http.http, candidates(5), publishEvery = 2, onPartial = { partials += it.size })

            assertEquals(5, result.size)
            assertEquals(listOf(2, 4, 5), partials)
        } finally { http.close() }
    }

    @Test
    fun batchBudgetReturnsWhatWasFoundInsteadOfWaitingForEveryImage() = runBlocking {
        val http = client(slowPaths = setOf("3.png", "4.png", "5.png"))
        try {
            val result = withTimeout(3_000) {
                collectCompatImagePhashes(http.http, candidates(5), batchTimeoutMillis = 800, requestTimeoutMillis = 10_000)
            }

            assertEquals(setOf("1", "2"), result.keys)
        } finally { http.close() }
    }

    @Test
    fun theCatalogKeepsFetchingPastTheBudgetAndPublishesWhatArrivedWhenItRunsOut() = runBlocking {
        // may 1449247320: a picture still loading when the 15 s budget ran out was never judged, so its NG did not apply.
        val http = client(slowPaths = setOf("3.png"))
        val partials = mutableListOf<Set<String>>()
        try {
            val result = withTimeout(15_000) {
                collectCompatImagePhashes(http.http, candidates(3), batchTimeoutMillis = 800, requestTimeoutMillis = 10_000,
                    publishEvery = 100, continueAfterBudget = true, onPartial = { partials += it.keys })
            }
            assertEquals(setOf("1", "2", "3"), result.keys)
            // At the budget the first two are shown at once; the slow one is added later without a reload.
            assertEquals(setOf("1", "2"), partials.first())
            assertEquals(setOf("1", "2", "3"), partials.last())
        } finally { http.close() }
    }

    @Test
    fun slowImagesAreSkippedByTheRequestLimit() = runBlocking {
        val http = client(slowPaths = setOf("2.png"))
        try {
            // Initialize the HTTP/decoder/hash path before measuring the mock
            // response delay. Use a different URL so the measured images still
            // go through fetching and decoding instead of the process-wide cache.
            assertEquals(1, collectCompatImagePhashes(http.http, candidates(1),
                requestTimeoutMillis = 10_000).size)
            val result = collectCompatImagePhashes(http.http, candidates(3), batchTimeoutMillis = 10_000, requestTimeoutMillis = 300)

            assertEquals(setOf("1", "3"), result.keys)
        } finally { http.close() }
    }

    private fun recordingStore(saved: MutableMap<String, String>, stored: Map<String, String> = emptyMap()) =
        Proxy.newProxyInstance(ClassicStore::class.java.classLoader,
            arrayOf(ClassicStore::class.java)) { _, method, arguments ->
            when (method.name) {
                "loadImagePhashes" -> (arguments[0] as Collection<String>).mapNotNull { key -> stored[key]?.let { key to it } }.toMap()
                "saveImagePhashes" -> { saved.putAll(arguments[0] as Map<String, String>); Unit }
                else -> error("Unexpected store method: ${method.name}")
            }
        } as ClassicStore

    @Test
    fun concurrentCollectionFetchesSeveralImagesAtOnceAndFindsTheSameHashesAsOneByOne() = runBlocking {
        // The engine's handlers run on several threads: the counters must be atomic.
        val inFlight = java.util.concurrent.atomic.AtomicInteger()
        val maxInFlight = java.util.concurrent.atomic.AtomicInteger()
        val http = FakeHttp(HttpStack.OkHttp) {
            val now = inFlight.incrementAndGet()
            maxInFlight.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            try {
                delay(200)
                respond(png, 200, mapOf("Content-Type" to "image/png"))
            } finally { inFlight.decrementAndGet() }
        }
        try {
            val concurrent = candidates(6)
            val sequential = concurrent.map { (id, url) -> id to url.replace("/$id.png", "/s$id.png") }
            val a = collectCompatImagePhashes(http.http, concurrent, batchTimeoutMillis = 20_000)
            val concurrentMax = maxInFlight.get()
            val b = collectCompatImagePhashes(http.http, sequential, batchTimeoutMillis = 20_000, concurrency = 1)
            assertTrue(concurrentMax in 2..TOSHIAKI_PHASH_FETCH_CONCURRENCY, "max in flight was $concurrentMax")
            assertEquals(6, a.size)
            assertEquals(b, a)
        } finally { http.close() }
    }

    @Test
    fun cancellingAConcurrentBatchStillHandsOverTheResultsThatAlreadyArrived() = runBlocking {
        val urls = candidates(3)
        val secondEntered = CompletableDeferred<Unit>()
        val http = FakeHttp(HttpStack.OkHttp) { request ->
            if (request.url != urls[0].second) { secondEntered.complete(Unit); awaitCancellation() }
            respond(png, 200, mapOf("Content-Type" to "image/png"))
        }
        try {
            // Warm the process-wide hash cache so the first image completes without a suspension.
            assertTrue(fetchCompatImagePhash(http.http, urls[0].second).isSuccess)
            val got = linkedMapOf<String, String>()
            val job = launch { collectCompatImagePhashes(http.http, urls, onComputed = { id, hash -> got[id] = hash }) }
            withTimeout(10_000) { secondEntered.await() }
            job.cancelAndJoin()
            assertEquals(setOf("1"), got.keys)
        } finally { http.close() }
    }

    @Test
    fun catalogStyleCollectionRunsConcurrentlyAndHandsEachResultToASuspendingSaver() = runBlocking {
        // Mirrors the Toshiaki catalog loop: concurrent fetch, results arrive one at a time
        // in the calling coroutine and are saved in batches by a suspending callback.
        val inFlight = java.util.concurrent.atomic.AtomicInteger()
        val maxInFlight = java.util.concurrent.atomic.AtomicInteger()
        val http = FakeHttp(HttpStack.OkHttp) {
            val now = inFlight.incrementAndGet()
            maxInFlight.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            try {
                delay(200)
                respond(png, 200, mapOf("Content-Type" to "image/png"))
            } finally { inFlight.decrementAndGet() }
        }
        try {
            val missing = candidates(6).map { (id, url) -> id to url.replace("/$id.png", "/c$id.png") }
            val urlById = missing.toMap()
            val computed = linkedMapOf<String, String>()
            val unsaved = linkedMapOf<String, String>()
            val saved = linkedMapOf<String, String>()
            val progress = mutableListOf<Int>()
            collectCompatImagePhashesConcurrently(
                httpClient = http.http,
                candidates = missing,
                batchTimeoutMillis = 20_000,
                publishEvery = 1,
                onComputed = { id, phash ->
                    computed[id] = phash
                    unsaved[classicImagePhashCachePreferenceKey(urlById.getValue(id))] = phash
                    if (unsaved.size >= 2) { delay(1); saved.putAll(unsaved); unsaved.clear() }
                },
                onPublish = { progress += computed.size }
            )
            saved.putAll(unsaved)
            assertTrue(maxInFlight.get() in 2..TOSHIAKI_PHASH_FETCH_CONCURRENCY, "max in flight was ${maxInFlight.get()}")
            assertEquals(6, computed.size)
            assertEquals(urlById.values.map(::classicImagePhashCachePreferenceKey).toSet(), saved.keys)
            assertEquals(6, progress.last())
        } finally { http.close() }
    }

    @Test
    fun hiddenPostCollectionPersistsNewHashesAndReusesPersistedOnes() = runBlocking {
        val http = client()
        try {
            val urls = candidates(3)
            val posts = urls.mapIndexed { index, (id, url) ->
                ClassicPostSnapshot(index, id, timestamp = "", messageHtml = "", imageUrl = url)
            } + ClassicPostSnapshot(3, "4", timestamp = "", messageHtml = "", imageUrl = urls[0].second)
            // From another address of the same picture: a hash already in memory is neither fetched nor saved again.
            val phash = fetchCompatImagePhash(http.http, candidates(1).single().second).getOrThrow()
            val rule = ClassicNgRule(id = "r", kind = ClassicNgKind.THREAD_IMAGE_PHASH, scopeKey = "",
                normalizedValue = phash, createdAtEpochMillis = 0L)
            val saved = linkedMapOf<String, String>()
            var hidden = emptySet<String>()
            judgeCompatPictures(http.http, recordingStore(saved), posts, listOf(rule), 0) { hidden = it.hidden }
            assertEquals(setOf("1", "2", "3", "4"), hidden)
            assertEquals(urls.map { classicImagePhashCachePreferenceKey(it.second) }.toSet(), saved.keys)

            // A pass after a restart is served from the persisted hashes: no request reaches the network. The addresses are
            // new ones, as the hashes of the ones above are still in this process's memory.
            val offline = FakeHttp(HttpStack.OkHttp) { never("must not fetch") }
            val laterUrls = candidates(3)
            val stored = laterUrls.associate { (_, url) -> classicImagePhashCachePreferenceKey(url) to phash }
            val laterPosts = laterUrls.mapIndexed { index, (id, url) ->
                ClassicPostSnapshot(index, id, timestamp = "", messageHtml = "", imageUrl = url)
            } + ClassicPostSnapshot(3, "4", timestamp = "", messageHtml = "", imageUrl = laterUrls[0].second)
            val saved2 = linkedMapOf<String, String>()
            var again = emptySet<String>()
            judgeCompatPictures(offline.http, recordingStore(saved2, stored), laterPosts, listOf(rule), 0) { again = it.hidden }
            assertEquals(setOf("1", "2", "3", "4"), again)
            // By media address, as the viewer and the gallery ask.
            var addresses = emptySet<String>()
            judgeCompatPictures(offline.http, recordingStore(saved2, stored), laterPosts, listOf(rule), 0, keyByMediaUrl = true) { addresses = it.hidden }
            assertEquals(laterUrls.map { it.second }.toSet(), addresses)
            assertTrue(saved2.isEmpty())
            offline.close()
        } finally { http.close() }
    }
}
