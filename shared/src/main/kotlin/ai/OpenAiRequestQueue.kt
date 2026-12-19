package com.valoser.futacha.shared.ai

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random
import kotlin.time.Clock

/** The longest a request waits before it is sent, every wait of it together (pacing, local limits, keys, retries). */
internal const val OPENAI_REQUEST_WAIT_LIMIT_MILLIS = 120_000L

/**
 * Paces the OpenAI requests (three a second, the server's Retry-After, the local limits). Shared by all screens and
 * services using the connection store, including after cancellation.
 *
 * The requests take their turns on the analysis queue (a WorkQueue), which keeps their order: this part holds a lock
 * only over its own numbers, never over a wait, the disk or the network (before, its Mutex was held while the request
 * went out). Two callers at once is a mistake in the code and fails at once.
 *
 * A request's waits share one limit, from [deadlineMillis] on [elapsedMillis], a clock that only goes forward: the
 * caller decides it once (before, the key's wait and this part's waits each started 120 seconds of their own).
 */
internal class OpenAiRequestQueue(
    internal val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val waitMillis: suspend (Long) -> Unit = { delay(it) },
    private val jitterMillis: () -> Long = { Random.nextLong(100, 351) },
    internal val elapsedMillis: () -> Long = monotonicMillis(),
) {
    private val mutex = Mutex()
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    /** The time by which a request asked now must have gone out. */
    fun deadlineMillis(): Long = elapsedMillis() + OPENAI_REQUEST_WAIT_LIMIT_MILLIS
    private var nextRequestAt = 0L
    private var lastObservedAt = Long.MIN_VALUE

    /** Wall clock; a backwards jump shifts the pacing deadline instead of extending it. */
    private fun clock(): Long {
        val time = nowMillis()
        if (lastObservedAt != Long.MIN_VALUE && time < lastObservedAt && nextRequestAt > 0L) {
            nextRequestAt = (nextRequestAt + (time - lastObservedAt)).coerceAtLeast(0L)
        }
        lastObservedAt = time
        return time
    }

    internal suspend fun waitFor(millis: Long) = waitMillis(millis)

    suspend fun <T> execute(estimatedTokens: Int = 0, usage: OpenAiUsageTracker? = null,
        localLimitsOnly: Boolean = false, retryRateLimits: Boolean = true, attemptKeyId: String? = null,
        deadline: Long = deadlineMillis(), block: suspend () -> T): T {
        check(running.compareAndSet(false, true)) { "OpenAI requests take their turns: two ran at once" }
        try {
            var retries = 0
            while (true) {
                val pacing = mutex.withLock { (nextRequestAt - clock()).coerceAtLeast(0) }
                val wait = maxOf(pacing, usage?.requiredWait(estimatedTokens, localLimitsOnly) ?: 0)
                if (wait > OPENAI_REQUEST_WAIT_LIMIT_MILLIS || elapsedMillis() + wait > deadline) {
                    throw OpenAiFailure("OpenAIの待機時間中です。時間をおいて再試行してください。")
                }
                if (wait > 0) waitMillis(wait)
                mutex.withLock { nextRequestAt = clock() + 334L }
                try {
                    // With a key, its attempt is recorded together with the overall one (one update, so neither is lost).
                    if (attemptKeyId != null) usage?.attempts(estimatedTokens, attemptKeyId) else usage?.attempt(estimatedTokens)
                    return block()
                } catch (failure: OpenAiFailure) {
                    if (!retryRateLimits || !failure.retryableRateLimit) throw failure
                    val backoff = 1_000L shl retries.coerceAtMost(6)
                    val pause = maxOf(failure.retryAfterMillis ?: 0L, backoff) + jitterMillis()
                    val untilNext = mutex.withLock {
                        nextRequestAt = maxOf(nextRequestAt, clock() + pause)
                        nextRequestAt - clock()
                    }
                    usage?.cooldown(pause, if (failure.retryAfterMillis != null) "server_retry" else "backoff")
                    // Keep the shared cooldown even when retries are exhausted or the caller leaves; the server's wait
                    // is never shortened: past the deadline the request fails instead.
                    if (retries++ >= 3 || elapsedMillis() + untilNext > deadline) throw failure
                }
            }
        } finally {
            running.set(false)
        }
    }
}

/** Milliseconds from this call on, on a clock that only goes forward (a change of the device's time does not move it). */
private fun monotonicMillis(): () -> Long {
    val start = kotlin.time.TimeSource.Monotonic.markNow()
    return { start.elapsedNow().inWholeMilliseconds }
}

/** The longest wait an OpenAI Retry-After is taken for. */
internal const val OPENAI_RETRY_AFTER_CAP_MILLIS = Long.MAX_VALUE / 4
