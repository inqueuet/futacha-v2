package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicStore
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
 * Image NG limits what it fetches, not what it knows: a hash already known (in memory or stored) applies to every
 * picture of the list, wherever it stands, and only the unknown ones are cut to the fetch limit. Before, every mode cut
 * the list to 256 first, so a stored NG match at the 257th picture was never hidden.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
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

    @Test fun aKnownHashAtThe256thAnd257thAppliesAndOnly256UnknownAreFetched() = runBlocking {
        val list = addresses(300)
        val reader = CountedReader(storedFor(list, mapOf("256" to ng, "257" to ng, "300" to ng)))
        val lookups = lookUpImagePhashes(list, reader.read)

        assertEquals(mapOf("256" to ng, "257" to ng, "300" to ng), lookups.known)
        assertEquals(IMAGE_PHASH_FETCH_LIMIT, lookups.toFetch.size)
        assertEquals(list.filterNot { it.first in lookups.known }.take(IMAGE_PHASH_FETCH_LIMIT), lookups.toFetch)
        assertEquals("258", lookups.toFetch.last().first)
        // Every picture's stored hash is read, a chunk at a time.
        assertEquals(300, reader.calls.sum())
        assertTrue(reader.calls.all { it <= IMAGE_PHASH_READ_CHUNK }, "${reader.calls}")
    }

    @Test fun atTheLimitsTheFetchesAndTheReadsStopWhereTheyShould() = runBlocking {
        for (size in listOf(0, 1, 255, 256, 257, 512, 513)) {
            val reader = CountedReader(emptyMap())
            val lookups = lookUpImagePhashes(addresses(size), reader.read)
            assertEquals(minOf(size, IMAGE_PHASH_FETCH_LIMIT), lookups.toFetch.size, "size $size")
            assertEquals((size + IMAGE_PHASH_READ_CHUNK - 1) / IMAGE_PHASH_READ_CHUNK, reader.calls.size, "size $size")
        }
        val none = lookUpImagePhashes(addresses(300), CountedReader(emptyMap()).read, fetchLimit = 0)
        assertEquals(emptyList(), none.toFetch)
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
            // What is shown: the first answer already has the stored matches.
            val updates = mutableListOf<Map<String, String>>()
            collectCompatThreadImagePhashes(http.http, store(stored), posts(list)) { updates += it }
            assertEquals(mapOf("256" to ng, "257" to ng, "300" to ng), updates.first())
            // What is asked: 256 new requests, none for a picture already known.
            assertEquals(IMAGE_PHASH_FETCH_LIMIT, requested.toSet().size)
            assertTrue(requested.none { it in knownUrls })

            requested.clear()
            val rule = ClassicNgRule("ng", ClassicNgKind.THREAD_IMAGE_PHASH, "*", ng, 0L)
            val hidden = toshiakiImagePhashHiddenPostNos(http.http, posts(list), listOf(rule), threshold = 0, store = store(stored))
            assertEquals(setOf("256", "257", "300"), hidden)
            assertTrue(requested.toSet().size <= IMAGE_PHASH_FETCH_LIMIT, "${requested.toSet().size}")
            assertTrue(requested.none { it in knownUrls })
        } finally { http.close() }
    }
}
