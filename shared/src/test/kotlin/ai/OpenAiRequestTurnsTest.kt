package com.valoser.futacha.shared.ai

import com.valoser.futacha.shared.model.Post
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The OpenAI requests take their turns on the analysis queue, every wait of one request comes out of one limit on a clock
 * that only goes forward, and no lock is held over the disk or the network: a reader is never held by a slow write, and
 * a caller who gives up waits for the write it began, so memory and the file agree.
 */
class OpenAiRequestTurnsTest {
    private val hour = 3_600_000L

    /** A store over settings with one key "api-1" whose own wait ends in [keyWait], and a local daily limit [localWait] after it. */
    private suspend fun store(now: () -> Long, advance: (Long) -> Unit, start: Long, keyWait: Long, localWait: Long): Pair<AiConnectionStore, MemoryAiStorage> {
        val storage = MemoryAiStorage().apply {
            credentials = """{"moderationProvider":"OPENAI","apiKeys":[{"id":"api-1","name":"a","key":"test-turn-key","enabled":true}]}"""
            usage = Json.encodeToString(OpenAiUsageState(
                hours = listOf(AiUsageBucket(start + keyWait + localWait - 25 * hour, requests = OPENAI_LOCAL_REQUESTS_PER_DAY)),
                keys = mapOf("api-1" to OpenAiKeyUsage(waitUntil = start + keyWait)),
            ))
        }
        val store = AiConnectionStore(storage, OpenAiRequestQueue(now, { advance(it) }, { 0L }, now))
        store.load()
        return store to storage
    }

    private fun input() = PostModerationInput("thread", listOf(
        Post("1", author = null, subject = null, timestamp = "", messageHtml = "本文", imageUrl = null, thumbnailUrl = null)))

    private fun success() = buildJsonObject { putJsonArray("results") { add(buildJsonObject {
        putJsonObject("category_scores") { OPENAI_MODERATION_CATEGORIES.keys.forEach { put(it, 0.01) } }
    }) } }.toString()

    /** The key's wait (80 s) and the local limit's (60 s) are two stages of one request: 140 s is past its 120 s. */
    @Test fun theWaitsOfOneRequestShareOneLimit() = runBlocking {
        for ((localWait, sends) in listOf(60_000L to false, 30_000L to true)) {
            var now = 100 * hour
            val start = now
            val (store, _) = store({ now }, { now += it }, start, keyWait = 80_000, localWait = localWait)
            var calls = 0
            val service = OpenAiService(store, store.state.value, openAiFake { calls++; respond(success()) })
            val result = service.classifyPosts(input())
            assertEquals(sends, result.isSuccess, "local wait $localWait: $result")
            assertEquals(if (sends) 1 else 0, calls, "local wait $localWait")
            assertTrue(now - start <= 120_000L || !sends, "sent within the limit")
            service.close()
        }
    }

    @Test fun aRequestOutsideTheAnalysisQueueIsAMistake() = runBlocking {
        var now = 100 * hour
        val (store, _) = store({ now }, { now += it }, now, keyWait = 0, localWait = -25 * hour)
        assertFailsWith<IllegalStateException> { store.executeRequest(store.state.value.revision, 1, true) { _, _ -> Unit } }
        Unit
    }

    @Test fun twoRequestsAtOnceAreAMistake() = runBlocking {
        val queue = OpenAiRequestQueue({ 0L }, { }, { 0L }, { 0L })
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = launch(Dispatchers.Default) { queue.execute { inside.complete(Unit); release.await() } }
        inside.await()
        assertFailsWith<IllegalStateException> { queue.execute { } }
        release.complete(Unit); first.join()
        queue.execute { }
    }

    private class SlowStorage : AiConnectionStorage {
        @Volatile var credentials: String? = null
        @Volatile var hold: CompletableDeferred<Unit>? = null
        val writing = CompletableDeferred<Unit>()
        override fun read() = credentials
        override fun write(value: String) {
            hold?.let { writing.complete(Unit); runBlocking { it.await() } }
            credentials = value
        }
    }

    /** A slow write holds no reader; a saver cancelled during it waits for it, and memory and the file then agree. */
    @Test fun aSlowWriteHoldsNoReaderAndACancelledSaverWaitsForIt() = runBlocking {
        val storage = SlowStorage()
        val store = AiConnectionStore(storage).also { it.load() }
        store.saveApiKey(null, "one", "test-first-key")
        val revision = store.state.value.revision
        storage.hold = CompletableDeferred()
        val save = launch(Dispatchers.Default) { store.saveApiKey(null, "two", "test-second-key") }
        storage.writing.await()
        withTimeout(2_000) { assertEquals("test-first-key", store.apiKey(revision)) }
        save.cancel()
        delay(100)
        assertFalse(save.isCompleted, "the cancelled saver waits for the write it began")
        storage.hold!!.complete(Unit)
        save.join()
        assertEquals(listOf("one", "two"), store.state.value.apiKeys.map { it.name })
        assertTrue(storage.credentials!!.contains("test-second-key"))
    }
}
