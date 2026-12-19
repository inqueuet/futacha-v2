package com.valoser.futacha.shared.ai

import com.valoser.futacha.shared.network.http.ResponseHeaders
import com.valoser.futacha.shared.network.http.headersOf
import com.valoser.futacha.shared.ui.board.openAiUsageLines
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The usage record across failed reads and writes: counts made while it could not be read are added to it, the error
 * shown is the last read's or write's, a lost record says from when its counts are, and a record cut to fit keeps every
 * hold still ahead.
 */
class OpenAiUsageRecoveryTest {
    private val time = 36_000_000L
    private val hour = time / 3_600_000L * 3_600_000L

    private class FlakyStorage(var usage: String?) : AiConnectionStorage {
        var readFails = false
        var writeFails = false
        var writes = 0
        override fun read(): String? = null
        override fun write(value: String) = Unit
        override fun readUsage(): String? { check(!readFails) { "locked" }; return usage }
        override fun writeUsage(value: String) { check(!writeFails) { "disk full" }; writes++; usage = value }
    }

    private fun saved(state: OpenAiUsageState) = Json.encodeToString(OpenAiUsageState.serializer(), state)
    private fun read(text: String?) = Json.decodeFromString(OpenAiUsageState.serializer(), text!!)
    private fun headers(vararg pairs: Pair<String, String>) = ResponseHeaders.build { pairs.forEach { (k, v) -> put(k, listOf(v)) } }

    private val before = OpenAiUsageState(
        hours = listOf(AiUsageBucket(hour, requests = 5, tokens = 50)),
        activeKeyId = "k",
        keys = mapOf("k" to OpenAiKeyUsage(attempts = 5, estimatedTokens = 50, successes = 4)),
    )

    @Test fun countsMadeWhileTheRecordCouldNotBeReadAreAddedToItAndSurviveARestart() = runBlocking {
        val storage = FlakyStorage(saved(before)).apply { readFails = true }
        val tracker = OpenAiUsageTracker(storage) { time }
        tracker.attempts(10, "k")
        tracker.keyResponse("k", 429, headersOf("Retry-After", "60"), permanentQuota = false)
        assertTrue(tracker.state.value.storageError)
        assertEquals(0, storage.writes, "nothing is written while the record is unread")
        storage.readFails = false
        tracker.attempts(10, "k")
        for (state in listOf(tracker.state.value, read(storage.usage), OpenAiUsageTracker(storage) { time }.also { it.load() }.state.value)) {
            val key = state.keys.getValue("k")
            assertEquals(7L, key.attempts, "attempts before, during and after the failure")
            assertEquals(70L, key.estimatedTokens)
            assertEquals(4L, key.successes)
            assertEquals(1L, key.rateLimits)
            assertTrue(key.waitUntil >= time + 60_000, "the wait set while unread is kept")
            assertEquals(7, state.hours.single().requests)
            assertEquals(70L, state.hours.single().tokens)
            assertFalse(state.storageError)
        }
    }

    @Test fun aReadThatRecoversWritesTheCountsMadeMeanwhileByItself() = runBlocking {
        val storage = FlakyStorage(saved(before)).apply { readFails = true }
        val tracker = OpenAiUsageTracker(storage) { time }
        tracker.attempts(10, "k")
        storage.readFails = false
        tracker.load()
        assertEquals(6L, read(storage.usage).keys.getValue("k").attempts)
        assertFalse(tracker.state.value.storageError)
    }

    @Test fun theSaveErrorIsTheLastWritesAndNeverPartOfTheRecord() = runBlocking {
        val storage = FlakyStorage(saved(before)).apply { writeFails = true }
        val tracker = OpenAiUsageTracker(storage) { time }
        tracker.attempt(10)
        assertTrue(tracker.state.value.storageError)
        assertTrue(openAiUsageLines(tracker.state.value, time).any { "保存・復元できませんでした" in it })
        storage.writeFails = false
        tracker.attempt(10)
        assertFalse(tracker.state.value.storageError, "a write that went through clears it")
        assertFalse(openAiUsageLines(tracker.state.value, time).any { "保存・復元できませんでした" in it })
        assertFalse("storageError" in storage.usage!!)
        assertEquals(7, read(storage.usage).hours.single().requests)

        // A record written by the build that kept it is read without it.
        val older = FlakyStorage("""{"storageError":true,"successfulRequests":3}""")
        val restarted = OpenAiUsageTracker(older) { time }.also { it.load() }.state.value
        assertFalse(restarted.storageError)
        assertEquals(3L, restarted.successfulRequests)
    }

    @Test fun aRecordThatCannotBeUsedStartsAfreshAndSaysFromWhen() = runBlocking {
        for (text in listOf("{not json", "x".repeat(OPENAI_USAGE_MAX_BYTES + 1))) {
            val storage = FlakyStorage(text)
            val tracker = OpenAiUsageTracker(storage) { time }
            tracker.load()
            assertEquals(time, tracker.state.value.countsLostAt)
            assertEquals(time, read(storage.usage).countsLostAt, "the start is written with when")
            assertTrue(openAiUsageLines(tracker.state.value, time).any { "からの分です" in it })
        }
        val clean = OpenAiUsageTracker(FlakyStorage(saved(before))) { time }.also { it.load() }.state.value
        assertEquals(0L, clean.countsLostAt)
        assertFalse(openAiUsageLines(clean, time).any { "からの分です" in it })
    }

    @Test fun changesPastTheCapAreSaidPlainlyAndTheKeptOnesAreAdded() = runBlocking {
        val storage = FlakyStorage(saved(before)).apply { readFails = true }
        val tracker = OpenAiUsageTracker(storage) { time }
        repeat(MAX_UNSAVED_USAGE_CHANGES + 5) { tracker.attempt(1) }
        storage.readFails = false
        tracker.load()
        val state = read(storage.usage)
        assertEquals(time, state.countsLostAt)
        assertEquals(5 + MAX_UNSAVED_USAGE_CHANGES, state.hours.single().requests)
    }

    /** A cut to fit keeps a key whose requests, tokens or project tokens reset ahead, each on its own. */
    @Test fun aRecordCutToFitKeepsEveryHoldStillAhead() = runBlocking {
        for ((remaining, reset) in listOf(
            "x-ratelimit-remaining-requests" to "x-ratelimit-reset-requests",
            "x-ratelimit-remaining-tokens" to "x-ratelimit-reset-tokens",
            "x-ratelimit-remaining-project-tokens" to "x-ratelimit-reset-project-tokens",
        )) {
            val storage = MemoryAiStorage()
            val tracker = OpenAiUsageTracker(storage) { time }.apply { maxBytes = 2_000 }
            tracker.load()
            tracker.keyResponse("held", 200, headers(remaining to "0", reset to "60s"), permanentQuota = false)
            repeat(80) { tracker.keyAttempt("idle-$it", 1) }
            tracker.keyAttempt("active", 1)
            val written = read(storage.usage)
            assertTrue(storage.usage!!.encodeToByteArray().size <= 2_000)
            val held = written.keys["held"]
            assertTrue(held != null, "$remaining: the key waiting for its reset was dropped")
            assertTrue(listOfNotNull(held.requestsResetAt, held.tokensResetAt, held.projectTokensResetAt).single() == time + 60_000)
            assertTrue(written.keys.size < 82, "the record was cut (idle keys dropped)")
        }
    }
}
