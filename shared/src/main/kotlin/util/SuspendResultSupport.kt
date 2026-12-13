@file:MustUseReturnValues

package com.valoser.futacha.shared.util

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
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
