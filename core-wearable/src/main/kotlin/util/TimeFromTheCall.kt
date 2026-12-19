package com.valoser.futacha.shared.util

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

/**
 * [block] on [dispatcher], within [timeoutMillis]: its answer, or null when the time ran out. The one way to put a time
 * limit on work moved to another thread (`WholeTimeLimitArchitectureTest`). It keeps:
 *
 * - **The time counts from the call.** The wait for a thread of [dispatcher] is taken from the limit, and a block whose
 *   thread came after the deadline never begins: a limit opened inside the switch let a 100 ms call behind 500 ms of
 *   other work end after 516 ms and still do its work.
 * - **The limit runs on the clock of [dispatcher], never the caller's.** A limit opened around the switch ran on the
 *   caller's clock; under a test's virtual clock (`runTest`) that clock jumped to the deadline while the real work ran,
 *   and every response read of the tests that call through it ended at once as timed out.
 * - **An answer after the limit is not taken.** A cancel cannot stop blocking work (a file read, a sleep), which then
 *   returns its answer late; the answer is dropped as timed out, as the work around the switch did by itself.
 * - **A time-out is null, never a cancellation.** `withTimeout`'s `TimeoutCancellationException` is a
 *   `CancellationException`, which callers pass on as a cancel of their own work (a read that timed out ended its whole
 *   operation silently).
 * - **Structured, as before.** The caller waits, suspended, for the block to end, its clean-up included; a block over the
 *   limit is cancelled. Nothing is kept apart from the block; no thread of the caller's is held.
 *
 * Not for a switch to the caller's own clock (`Dispatchers.Main`), where a limit around the switch is right as it is.
 */
suspend fun <T : Any> withinTimeFromTheCall(
    dispatcher: CoroutineDispatcher,
    timeoutMillis: Long,
    block: suspend CoroutineScope.() -> T,
): T? {
    require(timeoutMillis > 0L) { "timeoutMillis must be positive" }
    val startedAt = TimeSource.Monotonic.markNow()
    return withContext(dispatcher) {
        val left = timeoutMillis - startedAt.elapsedNow().inWholeMilliseconds
        if (left <= 0L) null else withTimeoutOrNull(left, block)?.takeIf { startedAt.elapsedNow().inWholeMilliseconds <= timeoutMillis }
    }
}
