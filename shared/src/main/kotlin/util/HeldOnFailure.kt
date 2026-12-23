package com.valoser.futacha.shared.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.retryWhen

/** How long a list that could not be read waits before it is read again. */
internal const val HELD_READ_RETRY_MILLIS = 5_000L

/**
 * For a list a screen shows: a read that fails gives nothing (what is shown stays, and is never taken for "empty"), is
 * [told] once, and is tried again after [HELD_READ_RETRY_MILLIS] until it works. Cancellation goes on as it is.
 */
internal fun <T> Flow<T>.heldOnFailure(told: suspend (Throwable) -> Unit): Flow<T> = retryWhen { failure, attempt ->
    if (failure is CancellationException) return@retryWhen false
    if (attempt == 0L) told(failure)
    delay(HELD_READ_RETRY_MILLIS)
    true
}
