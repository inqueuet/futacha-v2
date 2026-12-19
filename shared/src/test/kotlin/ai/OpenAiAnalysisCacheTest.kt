package com.valoser.futacha.shared.ai

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Phase 14 stage 4 (11-S10): the analysis cache over its Room table. The old JSON file is taken in once and deleted;
 * a run cut off between the two takes it in again without changing anything; a result lives a day; the newest 4096
 * are kept.
 */
@RunWith(RobolectricTestRunner::class)
class OpenAiAnalysisCacheTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val database = Room.inMemoryDatabaseBuilder(context, AiAnalysisCacheDatabase::class.java)
        .allowMainThreadQueries().build()
    private val room = RoomAiAnalysisCacheBackend(database.results())
    private var now = 10_000_000_000L

    @AfterTest fun close() = database.close()

    private class Storage(var legacy: String?, val failDelete: Boolean = false, var failReads: Int = 0) : AiConnectionStorage {
        var deletes = 0
        override fun read(): String? = null
        override fun write(value: String) = Unit
        override fun readLegacyCache(): String? {
            if (failReads > 0) { failReads--; error("the old file could not be read") }
            return legacy
        }
        override fun deleteLegacyCache() {
            deletes++
            if (failDelete) error("killed before the delete") else legacy = null
        }
    }

    private fun legacyJson(vararg entries: Pair<String, AiCachedResult>) = Json.encodeToString(mapOf(*entries))

    private fun cache(storage: Storage, backend: AiAnalysisCacheBackend = room) =
        OpenAiAnalysisCache(storage, { backend }, { now })

    @Test fun theOldFileIsTakenInOnceThenDeleted() = runBlocking {
        val storage = Storage(legacyJson(
            "fresh" to AiCachedResult(now - 1_000, JsonPrimitive("kept")),
            "stale" to AiCachedResult(now - 90_000_000, JsonPrimitive("too old")),
        ))
        val cache = cache(storage)
        assertEquals(JsonPrimitive("kept"), cache.read("fresh") { it })
        assertNull(cache.read("stale") { it })
        assertNull(storage.legacy)
        assertNull(room.get("stale"), "a result over a day old is not taken in")
        // A new cache over the same table reads it without the file.
        assertEquals(JsonPrimitive("kept"), cache(Storage(null)).read("fresh") { it })
    }

    @Test fun anImportCutOffBeforeTheDeleteChangesNothingWhenRunAgain() = runBlocking {
        val legacy = legacyJson("a" to AiCachedResult(now - 1_000, JsonPrimitive("old value")))
        val cut = Storage(legacy, failDelete = true)
        val first = cache(cut)
        assertEquals(JsonPrimitive("old value"), first.read("a") { it })
        first.put("a", JsonPrimitive("new value"))       // a newer result after the import, before the crash
        // The next start finds the file still there and takes it in again: the newer value stays.
        val again = Storage(legacy)
        assertEquals(JsonPrimitive("new value"), cache(again).read("a") { it })
        assertNull(again.legacy)
    }

    /** A read of the old file that fails leaves it to the next use, not to the next start (2026-12-15). */
    @Test fun anOldFileThatCouldNotBeReadIsTakenInByTheNextUse() = runBlocking {
        val storage = Storage(legacyJson("a" to AiCachedResult(now - 1_000, JsonPrimitive("old value"))), failReads = 1)
        val cache = cache(storage)
        assertNull(cache.read("a") { it }, "the use whose read failed finds nothing")
        assertEquals(JsonPrimitive("old value"), cache.read("a") { it }, "the next use takes the old file in")
        assertNull(storage.legacy)
    }

    @Test fun aDamagedOldFileIsDroppedAndTheCacheWorks() = runBlocking {
        val storage = Storage("{not json")
        val cache = cache(storage)
        assertNull(cache.read("x") { it })
        assertNull(storage.legacy)
        cache.put("x", JsonPrimitive(1))
        assertEquals(JsonPrimitive(1), cache.read("x") { it })
    }

    @Test fun aResultLivesADay() = runBlocking {
        val cache = cache(Storage(null))
        cache.put("k", JsonPrimitive("v"))
        now += 86_400_000L
        assertEquals(JsonPrimitive("v"), cache.read("k") { it })
        now += 1
        assertNull(cache.read("k") { it })
        assertNull(room.get("k"), "an expired result is removed")
    }

    @Test fun theNewestResultsAreKeptOnBothBackends() = runBlocking {
        listOf(room, InMemoryAiAnalysisCacheBackend()).forEach { backend ->
            repeat(5) { i -> backend.put("k$i", AiCachedResult(now + i, JsonPrimitive(i)), maxEntries = 3) }
            assertNull(backend.get("k0")); assertNull(backend.get("k1"))
            assertTrue((2..4).all { backend.get("k$it") != null })
            backend.put("k2", AiCachedResult(now + 10, JsonPrimitive("again")), maxEntries = 3)
            backend.put("k5", AiCachedResult(now + 11, JsonPrimitive(5)), maxEntries = 3)
            assertNull(backend.get("k3"), "k3 is now the oldest")
            assertEquals(JsonPrimitive("again"), backend.get("k2")?.value)
        }
    }

    @Test fun withoutATableTheResultsLiveInMemory() = runBlocking {
        val storage = Storage(null)
        val cache = OpenAiAnalysisCache(storage, { null }, { now })
        cache.put("k", JsonPrimitive("v"))
        assertEquals(JsonPrimitive("v"), cache.read("k") { it })
        assertFalse(storage.deletes == 0, "the old file is still looked for")
    }
}
