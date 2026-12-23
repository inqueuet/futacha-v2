package com.valoser.futacha.shared.util

import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.Closeable
import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resumeWithException

// Some Binder providers ignore thread interruption. Keep their work outside
// the waiting caller. Each call gets its own (cached) thread, so a provider
// that never answers holds only the threads of the calls made to it and
// cannot use up a shared pool that every other SAF operation waits on.
// Threads still held by unanswered calls are capped: past the cap a new call
// fails at once instead of adding threads without bound (G-2).
internal const val MAX_SAF_PROVIDER_CALLS_IN_FLIGHT = 64
private val safProviderPlaces = CountedPlaces(MAX_SAF_PROVIDER_CALLS_IN_FLIGHT)
private val safProviderTimers = CoroutineScope(SupervisorJob() + Dispatchers.Default)
// The threads' own limit apart from the count: a worker and a late close per call held.
private val safProviderCalls = CoroutineScope(
    SupervisorJob() + limitedOwnThreads(2 * MAX_SAF_PROVIDER_CALLS_IN_FLIGHT, "futacha-saf").asCoroutineDispatcher()
)

/**
 * Runs [block] on a dedicated SAF worker and waits for it without being held
 * by it: cancelling the caller interrupts the worker and returns at once, and
 * a [Closeable] the abandoned worker still returns is closed. The caller's
 * save batch listing ([SafTreeIndex]) is carried over, so lookups inside the
 * block reuse and update the batch's folder listings.
 */
internal suspend fun <T> awaitSafProviderCall(block: suspend () -> T): T = awaitSafProviderCall(null, { error("no limit") }, block)

/**
 * [awaitSafProviderCall] that gives up after [timeoutMillis] with [timedOut]. The wait itself ends with it (its
 * continuation is cancelled with that failure), not a `withTimeout` around it: such a scope drops the value of its
 * block when it times out just as the block returns, and a stream the provider opened was then never closed. Here a
 * value the worker returns after the limit goes to the same close as one returned after the caller was cancelled.
 */
internal suspend fun <T> awaitSafProviderCallWithin(timeoutMillis: Long, timedOut: () -> Throwable, block: suspend () -> T): T =
    awaitSafProviderCall(timeoutMillis, timedOut, block)

private suspend fun <T> awaitSafProviderCall(timeoutMillis: Long?, timedOut: () -> Throwable, block: suspend () -> T): T =
    suspendCancellableCoroutine { continuation ->
        val place = safProviderPlaces.tryTake() ?: throw SaveProviderTimeoutException(TOO_MANY_SAF_CALLS)
        val callerIndex = continuation.context[SafTreeIndex]
        val task = safProviderCalls.launch((callerIndex ?: EmptyCoroutineContext) + InsideSafProviderCall) {
            try {
                val result = block()
                continuation.resume(result, onCancellation = { _, value, _ ->
                    if (value is Closeable) safProviderCalls.launch { val _ = runCatching { value.close() } }
                })
            } catch (failure: Throwable) {
                if (continuation.isActive) continuation.resumeWithException(failure)
            }
        }
        // Given back once, when the worker really returns (not when the caller gives up), and also when it never ran
        // (cancelled before its thread took it, or refused by the pool), where the caller is told too.
        // On the default threads: a pool held by hung providers could not run it.
        val timer = timeoutMillis?.let { limit -> safProviderTimers.launch { delay(limit); val _ = continuation.cancel(timedOut()) } }
        val _ = task.invokeOnCompletion {
            timer?.cancel()
            val _ = place.giveBack()
            if (continuation.isActive) continuation.resumeWithException(SaveProviderTimeoutException(TOO_MANY_SAF_CALLS))
        }
        continuation.invokeOnCancellation { timer?.cancel(); task.cancel() }
    }

/** Marks the worker of a call, so that a call made inside it (with its limit running) takes no second place. */
private object InsideSafProviderCall : AbstractCoroutineContextElement(InsideSafProviderCallKey)
private object InsideSafProviderCallKey : CoroutineContext.Key<InsideSafProviderCall>

/** Whether this runs on the worker of a SAF call, whose own limit covers it. */
internal suspend fun insideSafProviderCall(): Boolean = currentCoroutineContext()[InsideSafProviderCallKey] != null

/** SAF calls whose worker has not returned yet (including abandoned, hung ones). */
internal fun safProviderCallsInFlight(): Int = safProviderPlaces.inUse()

private const val TOO_MANY_SAF_CALLS = "保存先プロバイダが応答しない処理が多すぎます。しばらく待つか、別の保存先を試してください。"
