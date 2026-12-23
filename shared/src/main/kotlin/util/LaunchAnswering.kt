package com.valoser.futacha.shared.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * The launched work's answer was not given: it was cancelled (before it began too) or its scope ended. Not a
 * cancellation itself, so a waiter that was not cancelled is told a failure instead of stopping as if it were.
 */
class AnswerNotGivenException(cause: Throwable?) : IllegalStateException("the work that gives this answer ended without one", cause)

/**
 * Launches [block] in this scope and gives its value to [answer], however the work ends: its value; its failure (also
 * caught, so it never reaches the scope); or [AnswerNotGivenException] when it is cancelled, also before it began, where
 * a `finally` inside the block never runs. Before, a deferred completed at the end of a launched block was left open by
 * a failure before that line or a cancel of the scope, and every `await()` of it waited for ever.
 *
 * An answer given otherwise first (another completer) is kept; [block]'s value is then dropped.
 */
fun <T> CoroutineScope.launchAnswering(
    answer: CompletableDeferred<T>,
    context: CoroutineContext = EmptyCoroutineContext,
    start: CoroutineStart = CoroutineStart.DEFAULT,
    block: suspend CoroutineScope.() -> T,
): Job {
    val work = launch(context, start) {
        try {
            val _ = answer.complete(block())
        } catch (cancelled: CancellationException) {
            val _ = answer.completeExceptionally(AnswerNotGivenException(cancelled))
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // every failure is the answer
            val _ = answer.completeExceptionally(failure)
        }
    }
    // Also when it never began: a cancel before its start runs nothing of the block.
    val _ = work.invokeOnCompletion { cause -> val _ = answer.completeExceptionally(AnswerNotGivenException(cause)) }
    return work
}

/**
 * A job that ends when every one of [jobs] has ended (however each ends), made without a scope of its own: before, a
 * close made a new scope at each call only to join them, and no one ended that scope.
 */
fun allEnded(jobs: List<Job>): Job {
    val ended = Job()
    if (jobs.isEmpty()) {
        val _ = ended.complete()
        return ended
    }
    val left = java.util.concurrent.atomic.AtomicInteger(jobs.size)
    jobs.forEach { job -> val _ = job.invokeOnCompletion { if (left.decrementAndGet() == 0) { val _ = ended.complete() } } }
    return ended
}
