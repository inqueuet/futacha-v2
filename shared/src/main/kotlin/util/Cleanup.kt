package com.valoser.futacha.shared.util

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Runs [block], then [cleanUp] to its end however [block] ended: a cancel does not stop the clean-up. A failure of the
 * clean-up never replaces the block's own: after a failure or a cancel of the block it is added to that one as
 * suppressed (the cancel still reaches its parent); after the block's value, or a return out of it, it is the answer,
 * as a `finally`'s failure would be. The form of `try { block } finally { cleanUp }` for a clean-up that can suspend
 * (Lint `UnguardedCleanup`): before, such clean-ups were stopped by the cancel that brought the code there, and their
 * failures took the place of the first one.
 */
@Suppress("UnguardedCleanup") // after the block's value the clean-up's failure is the answer, on purpose
suspend inline fun <T> finallyCleaning(noinline cleanUp: suspend () -> Unit, block: () -> T): T {
    var failure: Throwable? = null
    try {
        return block()
    } catch (@Suppress("TooGenericExceptionCaught") caught: Throwable) { // kept to be thrown on, the clean-up's added to it
        failure = caught
        throw caught
    } finally {
        val first = failure
        if (first == null) withContext(NonCancellable) { cleanUp() } else cleanUpAfter(first, cleanUp)
    }
}

/**
 * [cleanUp] after [failure] (in a catch that throws it on): run to its end whatever cancels the caller, and a failure of
 * its own is added to [failure] as suppressed instead of taking its place.
 */
suspend fun cleanUpAfter(failure: Throwable, cleanUp: suspend () -> Unit) {
    withContext(NonCancellable) {
        try {
            cleanUp()
        } catch (@Suppress("TooGenericExceptionCaught") cleanupFailure: Throwable) { // any: kept with the first failure
            if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
        }
    }
}

/**
 * A clean-up whose failure is no one's answer (a staging file, a temp copy, a slot given back): run to its end whatever
 * cancels the caller, and a failure of it is logged by its kind with [what] and dropped, so it never takes the place of
 * the failure, the cancel or the value that brought the code here.
 */
suspend fun cleanUpBestEffort(what: String, cleanUp: suspend () -> Unit) {
    withContext(NonCancellable) {
        try {
            cleanUp()
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // any: a best-effort clean-up is no answer
            Logger.w("Cleanup", "Could not clean up $what: ${failure::class.simpleName}")
        }
    }
}
