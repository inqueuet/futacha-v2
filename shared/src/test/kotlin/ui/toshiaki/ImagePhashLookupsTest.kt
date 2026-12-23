package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.PictureVerdicts
import com.valoser.futacha.shared.classic.classicImagePhashCachePreferenceKey
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import java.lang.reflect.Proxy
import java.util.Collections
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * Image NG looks at every picture of a list: a hash already known (in memory or stored) applies wherever it stands, and
 * one pass tries all the unknown ones. Before, every mode cut the list to 256 (first the whole list, then what one pass
 * fetched), so a match past that was not hidden, or only once the thread was opened again.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class ImagePhashLookupsTest {
    private val ng = "0000000000000000"
    private val other = "ffffffffffffffff"

    /** Unique addresses per test: fetched hashes are cached process-wide by address. */
    private fun addresses(count: Int): List<Pair<String, String>> {
        val run = Random.nextLong().toULong().toString(16)
        return (1..count).map { "$it" to "https://img.test/$run/$it.png" }
    }

    private class CountedReader(private val stored: Map<String, String>) {
        val calls = mutableListOf<Int>()
        val read: suspend (List<String>) -> Map<String, String> = { keys ->
            calls += keys.size
            stored.filterKeys { it in keys }
        }
    }

    private fun storedFor(list: List<Pair<String, String>>, ids: Map<String, String>): Map<String, String> =
        list.filter { it.first in ids }.associate { (id, url) -> classicImagePhashCachePreferenceKey(url) to ids.getValue(id) }

    @Test fun aKnownHashAtThe256thAnd257thAppliesAndAllTheUnknownAreToBeFetched() = runBlocking {
        val list = addresses(300)
        val reader = CountedReader(storedFor(list, mapOf("256" to ng, "257" to ng, "300" to ng)))
        val lookups = lookUpImagePhashes(list, reader.read)

        assertEquals(mapOf("256" to ng, "257" to ng, "300" to ng), lookups.known)
        assertEquals(list.filterNot { it.first in lookups.known }, lookups.toFetch)
        // Every picture's stored hash is read, a chunk at a time.
        assertEquals(300, reader.calls.sum())
        assertTrue(reader.calls.all { it <= IMAGE_PHASH_READ_CHUNK }, "${reader.calls}")
    }

    @Test fun everyPictureIsReadInChunksAndNoneIsLeftOut() = runBlocking {
        for (size in listOf(0, 1, 255, 256, 257, 512, 513)) {
            val reader = CountedReader(emptyMap())
            val lookups = lookUpImagePhashes(addresses(size), reader.read)
            assertEquals(size, lookups.toFetch.size, "size $size")
            assertEquals((size + IMAGE_PHASH_READ_CHUNK - 1) / IMAGE_PHASH_READ_CHUNK, reader.calls.size, "size $size")
        }
    }

    @Test fun memoryIsAskedFirstAndOnlyValidHashesCount() = runBlocking {
        val list = addresses(4)
        val inMemory = mapOf(list[0].second to ng, list[1].second to "not a hash")
        val reader = CountedReader(storedFor(list, mapOf("2" to other, "3" to "0123")))
        val lookups = lookUpImagePhashes(list, reader.read, memory = inMemory::get)

        assertEquals(mapOf("1" to ng, "2" to other), lookups.known)
        assertEquals(listOf(list[2], list[3]), lookups.toFetch)
        // The one memory knew is not read from the store.
        assertEquals(listOf(3), reader.calls)
    }

    private fun store(stored: Map<String, String>) = Proxy.newProxyInstance(
        ClassicStore::class.java.classLoader, arrayOf(ClassicStore::class.java)
    ) { _, method, arguments ->
        when (method.name) {
            "loadImagePhashes" -> {
                @Suppress("UNCHECKED_CAST") val keys = arguments[0] as Collection<String>
                stored.filterKeys { it in keys }
            }
            "saveImagePhashes" -> Unit
            else -> error("Unexpected store method: ${method.name}")
        }
    } as ClassicStore

    private fun posts(list: List<Pair<String, String>>) =
        list.mapIndexed { index, (id, url) -> ClassicPostSnapshot(index, id, timestamp = "", messageHtml = "", imageUrl = url) }

    @Test fun aThreadHidesAStoredMatchPastThe256thAndFetchesOnlyTheUnknown() = runBlocking {
        val list = addresses(300)
        val stored = storedFor(list, mapOf("256" to ng, "257" to ng, "300" to ng))
        val knownUrls = list.filter { it.first in setOf("256", "257", "300") }.map { it.second }.toSet()
        val requested = Collections.synchronizedList(mutableListOf<String>())
        val http = FakeHttp(HttpStack.OkHttp) { request ->
            requested += request.url
            respond(ByteArray(0), 404, emptyMap())
        }
        try {
            val rule = ClassicNgRule("ng", ClassicNgKind.THREAD_IMAGE_PHASH, "*", ng, 0L)
            // Both keys the screens ask by: the post number (the thread rows) and the media address (the viewer and the gallery).
            for ((byAddress, expected) in listOf(false to setOf("256", "257", "300"), true to knownUrls)) {
                requested.clear()
                val answers = mutableListOf<PictureVerdicts>()
                judgeCompatPictures(http.http, store(stored), posts(list), listOf(rule), threshold = 0, keyByMediaUrl = byAddress) { answers += it }
                assertEquals(expected, answers.first().hidden, "by address $byAddress: hidden before anything is fetched")
                assertEquals(expected, answers.last().hidden, "by address $byAddress")
                // What was not looked at yet, and what could not be read, is told apart from what may be shown.
                assertEquals(297, answers.first().undecided.size)
                assertEquals(listOf(false, true), listOf(answers.first().ended, answers.last().ended))
                assertEquals(297, answers.last().undecided.size)
                assertEquals(297, requested.toSet().size, "one pass tries every unknown picture, none already known")
                assertTrue(requested.none { it in knownUrls })
            }
        } finally { http.close() }
    }

    /** The same picture in three posts: all three are hidden, from the store and once fetched, with one request. */
    @Test fun everyPostOfARepeatedPictureIsHidden() = runBlocking {
        val (knownUrl, newUrl) = addresses(2).map { it.second }
        val list = listOf("1" to knownUrl, "2" to newUrl, "3" to knownUrl, "4" to newUrl, "5" to knownUrl)
        val lookups = lookUpImagePhashes(list, { mapOf(classicImagePhashCachePreferenceKey(knownUrl) to ng) })
        assertEquals(mapOf("1" to ng, "3" to ng, "5" to ng), lookups.known)
        assertEquals(listOf("2" to newUrl), lookups.toFetch)
        val after = lookups.foundWith(mapOf(newUrl to other), ended = true)
        assertEquals(mapOf("1" to ng, "3" to ng, "5" to ng, "2" to other, "4" to other), after.hashes)
        assertEquals(emptySet(), after.undecided.toSet())
        assertEquals(setOf("2", "4"), lookups.foundWith(emptyMap(), ended = false).undecided.toSet())
    }

    /** The same through a screen's own way: its list of a picture's posts holds every one of them. */
    @Test fun aScreenHidesEveryPostOfARepeatedPicture() = runBlocking {
        val (knownUrl, otherUrl) = addresses(2).map { it.second }
        val list = posts(listOf("1" to knownUrl, "2" to otherUrl, "3" to knownUrl, "4" to knownUrl))
        assertEquals(mapOf(knownUrl to listOf("1", "3", "4"), otherUrl to listOf("2")), toshiakiImagePhashIdsByUrl(list, keyByMediaUrl = false))
        val stored = mapOf(classicImagePhashCachePreferenceKey(knownUrl) to ng, classicImagePhashCachePreferenceKey(otherUrl) to other)
        val answers = mutableListOf<PictureVerdicts>()
        val rule = ClassicNgRule("ng", ClassicNgKind.THREAD_IMAGE_PHASH, "*", ng, 0L)
        judgeCompatPictures(null, store(stored), list, listOf(rule), threshold = 0, keyByMediaUrl = false) { answers += it }
        assertEquals(setOf("1", "3", "4"), answers.last().hidden)
    }

    /** 256 pictures gone from the server at the head of the list: the same pass goes on to the rest and hides their matches. */
    @Test fun picturesThatCannotBeFetchedDoNotKeepTheRestFromBeingTried() = runBlocking {
        val list = addresses(300)
        val requested = Collections.synchronizedList(mutableListOf<String>())
        val http = FakeHttp(HttpStack.OkHttp) { request -> requested += request.url; respond(ByteArray(0), 404, emptyMap()) }
        try {
            findImagePhashes(http.http, null, "test", list) {}
            assertEquals(list.map { it.second }.toSet(), requested.toSet())
        } finally { http.close() }
    }

    /** The one match is the 256th, the 257th or the last of 300 pictures nobody has seen: one pass hides it. */
    @Test fun oneOpeningHidesAMatchWhereverItStands() = runBlocking {
        val plain = pngOf { _, _ -> 0xffffff }
        val matching = pngOf { x, y -> if ((x / 8 + y / 8) % 2 == 0) 0x202020 else 0xe0e0e0 }
        for (at in listOf(256, 257, 300)) {
            val list = addresses(300)
            val sought = list[at - 1].second
            val http = FakeHttp(HttpStack.OkHttp) { request ->
                respond(if (request.url == sought || request.url.endsWith("/sample.png")) matching else plain, 200, mapOf("Content-Type" to "image/png"))
            }
            try {
                val rule = ClassicNgRule("ng", ClassicNgKind.THREAD_IMAGE_PHASH, "*",
                    fetchCompatImagePhash(http.http, sought.replaceAfterLast('/', "sample.png")).getOrThrow(), 0L)
                var last: PictureVerdicts? = null
                judgeCompatPictures(http.http, null, posts(list), listOf(rule), threshold = 0) { last = it }
                assertEquals(setOf("$at"), last?.hidden, "the match at $at")
                assertEquals(true, last?.ended == true && last?.undecided?.isEmpty() == true)
            } finally { http.close() }
        }
    }

    private fun pngOf(color: (Int, Int) -> Int): ByteArray {
        val image = java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_RGB)
        for (x in 0 until 64) for (y in 0 until 64) image.setRGB(x, y, color(x, y))
        return java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(image, "png", it) }.toByteArray()
    }

    @Test fun theFailedAreTriedLastTheOldestFirstAndTheirNumberIsBounded() {
        val failures = ImagePhashFailures(most = 3)
        for (url in listOf("a", "b", "a", "c")) failures.failed(url)
        assertEquals(listOf("x", "y", "b", "a", "c"), failures.lastTriedLast(listOf("a", "x", "b", "c", "y")))
        failures.failed("d") // the oldest is forgotten
        assertEquals(listOf("b", "a", "c", "d"), failures.lastTriedLast(listOf("a", "b", "c", "d")))
        failures.fetched("a")
        assertEquals(listOf("a", "b", "c", "d"), failures.lastTriedLast(listOf("a", "b", "c", "d")))
    }
}
