package com.valoser.futacha.shared.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch

/**
 * [this] with a failure ended quietly: logged under [tag], told to [onFailure], and the flow stops there. For a flow
 * shared into a long-lived scope (`shareIn`, `stateIn`): a failure of the source otherwise ended the sharing coroutine
 * with an exception nothing caught, which on Android ends the process (a read of the stored settings that failed five
 * times did). The shared value stays the last one; a sharing that starts again (`WhileSubscribed`) reads again.
 * A cancellation goes on.
 */
fun <T> Flow<T>.endingQuietlyOnFailure(tag: String, what: String, onFailure: (Throwable) -> Unit = {}): Flow<T> =
    catch { failure ->
        if (failure is CancellationException) throw failure
        Logger.e(tag, "$what could not be read", failure)
        onFailure(failure)
    }
