@file:MustUseReturnValues

package com.valoser.futacha.shared.util

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/**
 * [block]'s own answer, with an exception it throws given as a failure the same way as
 * [runSuspendCatchingPreservingCancellation] does (a cancellation goes on). For a function that answers with a [Result]:
 * `fun f(): Result<T> = resultCatching { ... }` keeps its `return Result.failure(...)` lines (a `return` inside returns
 * from the function), and nothing it does before its answer can throw past its callers (ResultContractArchitectureTest).
 */
suspend inline fun <T> resultCatching(block: () -> Result<T>): Result<T> = try {
    block()
} catch (timeout: TimeoutCancellationException) {
    if (!currentCoroutineContext().isActive) throw timeout
    Result.failure(timeout)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    Result.failure(error)
}

/** Result wrapper for suspend work which never converts structured cancellation into failure. */
suspend inline fun <T> runSuspendCatchingPreservingCancellation(
    crossinline block: suspend () -> T
): Result<T> = try {
    Result.success(block())
} catch (timeout: TimeoutCancellationException) {
    // A child withTimeout expiration is an operation failure while the
    // caller remains active. Parent cancellation must still propagate.
    if (!currentCoroutineContext().isActive) throw timeout
    Result.failure(timeout)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    Result.failure(error)
}

/**
 * [transform] of the success, as [Result.mapCatching] but a cancellation goes on: `mapCatching` catches every Throwable,
 * so a cancel during [transform] became a failure (a journal's set-aside took a cancel for an unreadable record).
 */
suspend inline fun <T, R> Result<T>.mapSuspendCatching(crossinline transform: suspend (T) -> R): Result<R> =
    fold(onSuccess = { value -> runSuspendCatchingPreservingCancellation { transform(value) } }, onFailure = { Result.failure(it) })

/**
 * [transform] of the failure, as [Result.recoverCatching] but a cancellation goes on, the one the failure carries too: a
 * rethrow inside `recoverCatching` is caught again, so `if (e is CancellationException) throw e` there rethrew nothing.
 */
suspend inline fun <T> Result<T>.recoverSuspendCatching(crossinline transform: suspend (Throwable) -> T): Result<T> =
    fold(onSuccess = { Result.success(it) }, onFailure = { failure ->
        if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
        runSuspendCatchingPreservingCancellation { transform(failure) }
    })

/**
 * This job's answer, or a failure when it failed or was cancelled. Only the caller's own cancellation goes on: the
 * cancel of the job awaited is not the caller's. Awaited inside [runSuspendCatchingPreservingCancellation], a cancelled
 * job's cancel ended the caller as if it had been cancelled itself (a failed ZIP save awaiting the downloads it had
 * cancelled, for their clean-up, ended as cancelled and lost its failure). Inside NonCancellable the caller is never
 * cancelled, so a cancel there is always the job's.
 */
suspend fun <T> Deferred<T>.awaitResult(): Result<T> = try {
    Result.success(await())
} catch (cancelled: CancellationException) {
    currentCoroutineContext().ensureActive()
    Result.failure(cancelled)
} catch (error: Exception) {
    Result.failure(error)
}
