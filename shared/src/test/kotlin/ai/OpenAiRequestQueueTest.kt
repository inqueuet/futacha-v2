package com.valoser.futacha.shared.ai

import com.valoser.futacha.shared.network.http.retryAfterMillis
import kotlinx.coroutines.*
import kotlin.test.*

class OpenAiRequestQueueTest {
    private class FakeTime {
        var now = 0L
        var wait: suspend (Long) -> Unit = { now += it; yield() }
        fun queue() = OpenAiRequestQueue({ now }, { wait(it) }, { 100L })
    }

    @Test fun concurrentRequestsAreQueuedAtThreePerSecond() = runBlocking {
        val time = FakeTime()
        val queue = time.queue()
        val starts = mutableListOf<Long>()
        // The requests take their turns (on the analysis queue in the app); the pacing spaces them.
        val turns = com.valoser.futacha.shared.util.WorkQueue("turns", maxRequests = 16)
        (1..7).map { async { turns.run(com.valoser.futacha.shared.util.WorkQueue.CallerCancel.FreeAtOnce) { queue.execute { starts += time.now } }.getOrThrow() } }.awaitAll()
        assertEquals(List(7) { it * 334L }, starts)
    }

    @Test fun retryAfterIsMinimumAndBlocksOtherQueuedRequests() = runBlocking {
        val time = FakeTime()
        val queue = time.queue()
        val starts = mutableListOf<Long>()
        val turns = com.valoser.futacha.shared.util.WorkQueue("turns", maxRequests = 16)
        val inTurn = com.valoser.futacha.shared.util.WorkQueue.CallerCancel.FreeAtOnce
        val first = async {
            turns.run(inTurn) {
                queue.execute {
                    starts += time.now
                    if (starts.size == 1) throw OpenAiFailure("429", retryableRateLimit = true, retryAfterMillis = 5_000)
                }
            }.getOrThrow()
        }
        val second = async { turns.run(inTurn) { queue.execute { starts += time.now } }.getOrThrow() }
        awaitAll(first, second)
        assertEquals(listOf(0L, 5_100L, 5_434L), starts)
    }

    @Test fun cancellationRemovesStaleWorkButKeepsSharedCooldown() = runBlocking {
        val time = FakeTime()
        val queue = time.queue()
        val waitingForRetry = CompletableDeferred<Unit>()
        time.wait = { waitingForRetry.complete(Unit); awaitCancellation() }
        val job = launch {
            queue.execute<Unit> { throw OpenAiFailure("429", retryableRateLimit = true, retryAfterMillis = 10_000) }
        }
        waitingForRetry.await()
        job.cancelAndJoin()
        time.wait = { time.now += it }
        queue.execute { assertEquals(10_100L, time.now) }
        val waitingForSlot = CompletableDeferred<Unit>()
        time.wait = { waitingForSlot.complete(Unit); awaitCancellation() }
        val waiting = launch { queue.execute { fail("Cancelled queued work must not send") } }
        waitingForSlot.await()
        waiting.cancelAndJoin()
    }

    @Test fun missingRetryAfterUsesBoundedExponentialBackoff() = runBlocking {
        val time = FakeTime()
        val queue = time.queue()
        val starts = mutableListOf<Long>()
        assertFailsWith<OpenAiFailure> {
            queue.execute<Unit> {
                starts += time.now
                throw OpenAiFailure("429", retryableRateLimit = true)
            }
        }
        assertEquals(listOf(0L, 1_100L, 3_200L, 7_300L), starts)
        queue.execute { assertEquals(15_400L, time.now) }
    }

    @Test fun longServerWaitIsNeverShortenedAndPermanentErrorsNeverRetry() = runBlocking {
        val time = FakeTime()
        val queue = time.queue()
        var calls = 0
        assertFailsWith<OpenAiFailure> {
            queue.execute<Unit> {
                calls++
                throw OpenAiFailure("429", retryableRateLimit = true, retryAfterMillis = 600_000)
            }
        }
        assertFailsWith<OpenAiFailure> { queue.execute { calls++ } }
        assertEquals(1, calls)
        assertEquals(0L, time.now)
        val other = time.queue()
        assertFailsWith<OpenAiFailure> { other.execute<Unit> { calls++; throw OpenAiFailure("quota") } }
        assertEquals(2, calls)
    }

    @Test fun parsesSecondsAndHttpDateWithoutAcceptingInvalidDelays() {
        // The shared reader of the header (RetryAfterTest has the rest).
        fun openAi(value: String) = retryAfterMillis(value, 0, OPENAI_RETRY_AFTER_CAP_MILLIS)
        assertEquals(2_501L, openAi("2.5001"))
        assertEquals(0L, openAi("0"))
        assertEquals(5_000L, openAi("Thu, 01 Jan 1970 00:00:05 GMT"))
        assertNull(openAi("bad"))
        assertNull(openAi("-1"))
        assertNull(openAi("NaN"))
    }
}
