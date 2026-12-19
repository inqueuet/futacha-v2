package com.valoser.futacha.shared.ai

import com.valoser.futacha.shared.util.characterEnd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The OpenAI path's own reading: a long text split without a list of every edge, a summary whose parts must be JSON
 * strings, cached rows read only when they have the shape an answer has, and the cache handing every cancel on.
 */
class OpenAiTextAndCacheTest {
    /** The split as it was before (a list of every edge), to compare with. */
    private fun earlierSplit(text: String): Pair<String, String>? {
        val edges = buildList { var at = 0; while (at < text.length) { at = characterEnd(text, at); if (at < text.length) add(at) } }
        if (edges.isEmpty()) return null
        var preferred = text.length / 2
        val newline = text.lastIndexOf('\n', preferred)
        if (newline > preferred / 2 && newline + 1 < text.length) preferred = newline + 1
        val split = edges.minBy { kotlin.math.abs(it - preferred) }
        return text.substring(0, split) to text.substring(split)
    }

    @Test fun theSplitIsTheSameAsBefore() {
        val random = Random(20261218)
        val pieces = listOf("a", "あ", "\n", "👍", "é", "🇯🇵", "👨‍👩‍👧", " ", "\r\n")
        repeat(2_000) { round ->
            val text = buildString { repeat(random.nextInt(1, 40)) { append(pieces.random(random)) } }
            val before = earlierSplit(text)
            if (before == null) assertFailsWith<OpenAiFailure>("round $round") { splitAiText(text) }
            else assertEquals(before, splitAiText(text), "round $round: ${text.map { it.code }}")
        }
    }

    /** 8 million characters in a 64 MiB heap: the text, its two parts and nothing per character. */
    @Test fun aLongTextIsSplitInASmallHeap() {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val process = ProcessBuilder(java, "-Xmx64m", "-cp", System.getProperty("java.class.path"), SplitMemoryProbe::class.java.name)
            .redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(5, TimeUnit.MINUTES), "the probe finished")
        assertTrue("probe split" in output, "probe output:\n$output")
    }

    @Test fun aSummaryOfAnotherTypeIsRefused() {
        fun summary(headline: kotlinx.serialization.json.JsonElement, vararg bullets: kotlinx.serialization.json.JsonElement) =
            JsonObject(mapOf("headline" to headline, "bullets" to JsonArray(bullets.toList())))
        assertEquals(ThreadSummary("見出し", listOf("要点"), "L"), summaryOf(summary(JsonPrimitive("見出し"), JsonPrimitive("要点")), "L"))
        for (bad in listOf(JsonNull, JsonPrimitive(1), JsonPrimitive(true))) {
            assertNull(summaryOf(summary(bad, JsonPrimitive("要点")), "L"), "headline $bad")
            assertNull(summaryOf(summary(JsonPrimitive("見出し"), bad), "L"), "bullet $bad")
            assertNull(summaryOf(summary(JsonPrimitive("見出し"), JsonPrimitive("要点"), bad), "L"), "second bullet $bad")
        }
        assertNull(summaryOf(JsonObject(mapOf("headline" to JsonPrimitive("見出し"), "bullets" to JsonPrimitive("要点"))), "L"))
        val response = buildJsonObject {
            put("status", "completed")
            put("output", JsonArray(listOf(JsonObject(mapOf("content" to JsonArray(listOf(buildJsonObject {
                put("type", "output_text"); put("text", """{"headline":null,"bullets":[false]}""")
            })))))))
        }
        assertFailsWith<IllegalArgumentException> { parseOpenAiSummary(response, "L") }
    }

    private val allScores = OPENAI_MODERATION_CATEGORIES.keys.associateWith { JsonPrimitive(0.1f) }

    private class Storage : AiConnectionStorage {
        override fun read(): String? = null
        override fun write(value: String) = Unit
    }

    @Test fun aStoredRowOfAnotherShapeIsAMissKeptUntilANewResultReplacesIt() = runBlocking {
        val backend = InMemoryAiAnalysisCacheBackend()
        val cache = OpenAiAnalysisCache(Storage(), { backend }, { 1_000L })
        val missing = JsonObject(mapOf("scores" to JsonObject(allScores - allScores.keys.first())))
        val outOfRange = JsonObject(mapOf("scores" to JsonObject(allScores + (allScores.keys.first() to JsonPrimitive(2)))))
        val text = JsonObject(mapOf("scores" to JsonObject(allScores + (allScores.keys.first() to JsonPrimitive("0.1")))))
        for (bad in listOf(missing, outOfRange, text, JsonPrimitive("x"), JsonObject(emptyMap()))) {
            cache.put("k", bad)
            assertNull(cache.read("k", ::moderationScoresOf), "$bad")
            assertNotNull(backend.get("k"), "the row is kept, not removed, until a new result is put over it")
        }
        cache.put("k", JsonObject(mapOf("scores" to JsonObject(allScores))))
        assertEquals(OPENAI_MODERATION_CATEGORIES.keys, cache.read("k", ::moderationScoresOf)?.scores?.keys)
        cache.put("s", JsonObject(mapOf("headline" to JsonNull, "bullets" to JsonArray(listOf(JsonPrimitive("x"))))))
        assertNull(cache.read("s") { summaryOf(it, "L") })
    }

    /** The backend's own cancel and the caller's cancel both go on: neither is read as a miss nor a failed put. */
    @Test fun everyCancelGoesOn() = runBlocking {
        val ownCancel = object : AiAnalysisCacheBackend {
            override suspend fun get(key: String): AiCachedResult? = throw CancellationException("the backend's own")
            override suspend fun put(key: String, entry: AiCachedResult, maxEntries: Int) = throw CancellationException("the backend's own")
            override suspend fun remove(key: String) = Unit
            override suspend fun importIfAbsent(entries: Map<String, AiCachedResult>) = Unit
        }
        val cache = OpenAiAnalysisCache(Storage(), { ownCancel }, { 1_000L })
        assertFailsWith<CancellationException> { cache.read("k") { it } }
        assertFailsWith<CancellationException> { cache.put("k", JsonPrimitive(1)) }

        var entered = CompletableDeferred<Unit>()
        var after = 0
        val waits = object : AiAnalysisCacheBackend {
            override suspend fun get(key: String): AiCachedResult? { entered.complete(Unit); awaitCancellation() }
            override suspend fun put(key: String, entry: AiCachedResult, maxEntries: Int) { entered.complete(Unit); awaitCancellation() }
            override suspend fun remove(key: String) = Unit
            override suspend fun importIfAbsent(entries: Map<String, AiCachedResult>) = Unit
        }
        val waiting = OpenAiAnalysisCache(Storage(), { waits }, { 1_000L })
        for (step in listOf<suspend () -> Unit>({ waiting.read("k") { it } }, { waiting.put("k", JsonPrimitive(1)) })) {
            entered = CompletableDeferred()
            val job = async { step(); after++ }
            entered.await(); yield()
            job.cancel()
            assertFailsWith<CancellationException> { job.await() }
        }
        assertEquals(0, after, "nothing after a cancelled cache call ran")
    }
}

/** Runs in the child JVM: splits a long text once and prints "probe split" or "probe OOM". */
object SplitMemoryProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val text = buildString(8_000_000) { repeat(80_000) { append("a".repeat(99)).append('\n') } }
        val outcome = try { val (a, b) = splitAiText(text); if (a.length + b.length == text.length) "split" else "wrong" }
        catch (_: OutOfMemoryError) { "OOM" }
        println("probe $outcome")
    }
}
