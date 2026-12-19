package com.valoser.futacha.shared.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/*
 * One lambda for the whole life of the composable, that always calls the newest [block].
 *
 * A lambda that calls a composable's own function is new each time what it captured changes, and every child that takes
 * it composes again (a reference to the function would stay the same, but it keeps the first composition's values:
 * LocalFunctionReferenceArchitectureTest). Pass a callback through this where a child should not compose again because a
 * callback's captures changed; the call still reaches the current function.
 */

@Composable
inline fun <R> rememberCallback(noinline block: () -> R): () -> R {
    val latest by rememberUpdatedState(block)
    return remember { { latest() } }
}

@Composable
inline fun <A, R> rememberCallback(noinline block: (A) -> R): (A) -> R {
    val latest by rememberUpdatedState(block)
    return remember { { a -> latest(a) } }
}

@Composable
inline fun <A, B, R> rememberCallback(noinline block: (A, B) -> R): (A, B) -> R {
    val latest by rememberUpdatedState(block)
    return remember { { a, b -> latest(a, b) } }
}

@Composable
inline fun <A, B, C, D, R> rememberCallback(noinline block: (A, B, C, D) -> R): (A, B, C, D) -> R {
    val latest by rememberUpdatedState(block)
    return remember { { a, b, c, d -> latest(a, b, c, d) } }
}

@Composable
inline fun <A, B, C, D, E, R> rememberCallback(noinline block: (A, B, C, D, E) -> R): (A, B, C, D, E) -> R {
    val latest by rememberUpdatedState(block)
    return remember { { a, b, c, d, e -> latest(a, b, c, d, e) } }
}

/** The suspend form. A class, because a suspend lambda made inside an inline composable does not compile. */
class CurrentSuspendCallback<R>(private val latest: State<suspend () -> R>) {
    suspend fun call(): R = latest.value()
}

@Composable
inline fun <R> rememberSuspendCallback(noinline block: suspend () -> R): suspend () -> R {
    val latest = rememberUpdatedState(block)
    return remember { CurrentSuspendCallback(latest)::call }
}
