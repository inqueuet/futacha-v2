package com.valoser.futacha.shared.state

import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen

/**
 * How one collection of the stored settings meets read failures ([IOException]; anything else ends it at once).
 *
 * - A collection that has shown a value keeps it and tries again for as long as it is collected (the wait grows to
 *   4 s): a screen that stays open gets the value saved after the failure ends. It used to give up after
 *   [attemptsBeforeAnyValue] tries and end, and kept the old value for good.
 * - A collection that has shown nothing yet (every one-shot read: `first()`) gets only a value read now. It tries
 *   [attemptsBeforeAnyValue] more times and then fails with the read's error, as before. It used to be handed the
 *   last value any collection had read, and a write computed from it could put back what was saved since.
 *
 * So a write never starts from a value kept in memory, and the display needs no copy of its own: each collection's
 * last value is what it already shows. [onLongFailure] is told once per run of failures, when it reaches
 * [attemptsBeforeAnyValue] tries.
 */
internal fun <T> Flow<T>.retryingStoredReads(
    attemptsBeforeAnyValue: Long,
    onLongFailure: (IOException) -> Unit,
): Flow<T> {
    val upstream = this
    return flow {
        var shown = false
        var failing = 0L
        upstream
            .onEach { shown = true; failing = 0 }
            .retryWhen { cause, _ ->
                if (cause !is IOException || (!shown && failing >= attemptsBeforeAnyValue)) return@retryWhen false
                failing++
                if (failing == attemptsBeforeAnyValue) onLongFailure(cause)
                delay(storedReadBackoffMillis(failing))
                true
            }
            .collect { emit(it) }
    }
}

/** 250 ms after the first failure, doubling to at most 4 s. */
internal fun storedReadBackoffMillis(failing: Long): Long = (250L shl (failing - 1).coerceIn(0, 4).toInt()).coerceAtMost(4_000L)

/** The wait before the history is read again: as the settings' at first, then 30 s (a store closed for this start stays so). */
internal fun historyReadBackoffMillis(failing: Long): Long =
    if (failing <= 10) storedReadBackoffMillis(failing) else 30_000L
