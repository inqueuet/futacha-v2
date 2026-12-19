package com.valoser.futacha.shared.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.time.Clock

/**
 * Repeating work of a screen (a clock on screen, a rotating status, following a playing video) runs only while the
 * screen is shown (started): its composition stays while the app is in the background, and a loop in an effect woke the
 * app every second there. `WhileShownArchitectureTest` fails an effect that loops on a delay without it.
 */
@Composable
internal fun rememberScreenShown(): State<Boolean> {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    return rememberUpdatedState(lifecycle.isAtLeast(Lifecycle.State.STARTED))
}

/** The time now, read at each start of the screen and every [periodMillis] while it is shown; not read while not. */
@Composable
internal fun rememberNowWhileShown(periodMillis: Long, now: () -> Long = { Clock.System.now().toEpochMilliseconds() }): Long {
    val shown by rememberScreenShown()
    val first = remember { now() }
    val value by produceState(first, shown, periodMillis) {
        if (!shown) return@produceState
        while (true) {
            value = now()
            delay(periodMillis)
        }
    }
    return value
}

/** The periods of [periodMillis] passed while the screen was shown (from 0); the count stands still while it is not. */
@Composable
internal fun rememberTicksWhileShown(periodMillis: Long): Int {
    val shown by rememberScreenShown()
    val value by produceState(0, shown, periodMillis) {
        if (!shown) return@produceState
        while (true) {
            delay(periodMillis)
            value += 1
        }
    }
    return value
}

/** Waits, inside a loop of an effect, until the screen is shown (at once when it is). */
internal suspend fun State<Boolean>.awaitShown() {
    if (!value) snapshotFlow { value }.first { it }
}
