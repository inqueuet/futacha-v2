@file:MustUseReturnValues

package com.valoser.futacha.shared.util

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Calls to a service that may answer late or never (AICore and ML Kit, the WebView's User-Agent on the main thread).
 * The caller waits at most a deadline; the work lives apart from the waiter and is only asked to stop, so work that does
 * not stop keeps its place until it ends, and past [maxUnanswered] such works a call is refused at once.
 *
 * What it promises (ServiceCallsTest checks each):
 * - **Deadline**: the deadline counts from the call over all of it (taking a place, the switch to the work's thread, the
 *   answer); by then the caller has the answer or [ServiceNotAnsweredInTimeException], whatever the work does.
 * - **Thread**: the work, and its own clean-up (a `finally` in it, such as closing a client), run on the work's threads,
 *   never on the caller's; the caller is free at once at the deadline and at a cancel, also when the clean-up is slow.
 * - **Count**: a place is taken before the work is started and given back once when the work has ended, also when it
 *   never started; the waiter's deadline or cancel never gives it back. The count stays between 0 and the cap
 *   ([CountedPlaces]); the threads have a limit of their own, the cap, apart from the count.
 * - **Result**: every failure comes back as a failed Result (the work's own, the deadline, the refusal); only the
 *   caller's own cancellation is thrown.
 */
class ServiceCalls(
    private val name: String,
    val maxUnanswered: Int,
    dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(maxUnanswered, name),
) {
    private val places = CountedPlaces(maxUnanswered)
    private val works = CoroutineScope(SupervisorJob() + CoroutineName(name) + dispatcher)

    /** Works started and not ended (the ones a stuck service holds included). */
    fun unanswered(): Int = places.inUse()

    suspend fun <T> call(timeoutMillis: Long, work: suspend () -> T): Result<T> {
        val settled = withTimeoutOrNull(timeoutMillis) { Settled(callOrFail(work)) }
        return settled?.result ?: Result.failure(ServiceNotAnsweredInTimeException(name, timeoutMillis))
    }

    private class Settled<T>(val result: Result<T>)

    private suspend fun <T> callOrFail(work: suspend () -> T): Result<T> {
        var body: Deferred<T>? = null
        try {
            val place = places.tryTake() ?: return Result.failure(ServiceNotAnsweringException(name, maxUnanswered))
            val started = works.async { work() }
            body = started
            // Once, however the work ends: also when it was cancelled before its thread took it (its finally never runs).
            val _ = started.invokeOnCompletion { val _ = place.giveBack() }
            return Result.success(started.await())
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
            // The caller's cancel, or the deadline, goes on; the work's own failure (its own cancel too) is the answer.
            currentCoroutineContext().ensureActive()
            return Result.failure(failure)
        } finally {
            // Only asked to stop: the place comes back when the work has ended. Nothing waits here.
            body?.cancel()
        }
    }
}

/** The service did not answer by the deadline; its work, if still going, was asked to stop. */
class ServiceNotAnsweredInTimeException(service: String, timeoutMillis: Long) :
    java.io.IOException("$service did not answer within $timeoutMillis ms")

/** Too many calls to the service have not ended; refused at once rather than adding more. */
class ServiceNotAnsweringException(service: String, max: Int) :
    java.io.IOException("$service has $max calls not answered")
