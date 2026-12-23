package com.valoser.futacha.shared.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/*
 * A function a `remember…` composable gives back, the same object in every composition, that runs the newest
 * composition's [newest] when it is called.
 *
 * What it keeps: the function given back stays the same until the composable leaves, so a `remember` or an effect keyed
 * on it does not restart at each composition; a call always runs what the newest composition gave (never an older one,
 * whatever it captured); a call costs one state read on the caller's thread and nothing else; nothing runs while the
 * composition only gives a new [newest].
 *
 * A lambda with no parameters is written `{ -> … }` here, so it is told from one that takes `it`.
 */

@Composable
internal fun <R> rememberNewestCall(newest: () -> R): () -> R {
    val latest = rememberUpdatedState(newest)
    return remember { { latest.value() } }
}

@Composable
internal fun <A, R> rememberNewestCall(newest: (A) -> R): (A) -> R {
    val latest = rememberUpdatedState(newest)
    return remember { { a -> latest.value(a) } }
}

@Composable
internal fun <A, B, R> rememberNewestCall(newest: (A, B) -> R): (A, B) -> R {
    val latest = rememberUpdatedState(newest)
    return remember { { a, b -> latest.value(a, b) } }
}

@Composable
internal fun <A, B, C, R> rememberNewestCall(newest: (A, B, C) -> R): (A, B, C) -> R {
    val latest = rememberUpdatedState(newest)
    return remember { { a, b, c -> latest.value(a, b, c) } }
}
