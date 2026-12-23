package com.valoser.futacha

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Launches one request's [work] on [scope] so that however it ends, the request is answered. A failure is answered
 * through [answerFailure]; then, on every ending, [answerEnd] runs once: the caller's answer is once only, so it does
 * nothing after an answer [work] or [answerFailure] gave, and answers a cancel, also one before the job started (its
 * body, and any `finally` in it, never ran; a request was left unanswered that way, and its caller waited for its own
 * time to run out). A failure was not answered at all before.
 */
internal fun launchAnsweredOnce(
    scope: CoroutineScope,
    answerFailure: (Throwable) -> Unit,
    answerEnd: () -> Unit,
    work: suspend CoroutineScope.() -> Unit,
): Job {
    val job = scope.launch {
        try {
            work()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // every failure is answered; a cancel goes on
            answerFailure(failure)
        }
    }
    job.invokeOnCompletion { answerEnd() }
    return job
}
