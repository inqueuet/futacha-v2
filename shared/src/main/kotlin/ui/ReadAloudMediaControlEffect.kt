package com.valoser.futacha.shared.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import com.valoser.futacha.shared.audio.ReadAloudMediaControl

/**
 * 9-4: puts a reading screen's read-aloud behind the media session's buttons while it reads or is paused
 * ([state] non-null), and keeps the session's title and position up to date. Observed without waiting for a UI
 * frame, as the watch status is: recomposition is paused with the screen off.
 */
@Composable
internal fun ReadAloudMediaControlEffect(
    key: Any,
    state: () -> ReadAloudMediaControl.State?,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit
) {
    val latestState by rememberUpdatedState(state)
    val play by rememberUpdatedState(onPlay)
    val pause by rememberUpdatedState(onPause)
    val stop by rememberUpdatedState(onStop)
    val next by rememberUpdatedState(onNext)
    val previous by rememberUpdatedState(onPrevious)
    val holder = remember(key) { RegistrationHolder() }
    LaunchedEffect(key) {
        val handlers = ReadAloudMediaControl.Handlers({ play() }, { pause() }, { stop() }, { next() }, { previous() })
        snapshotFlow { latestState() }.collect { current ->
            val registration = holder.registration
            when {
                current == null -> { registration?.unregister(); holder.registration = null }
                registration == null -> holder.registration = ReadAloudMediaControl.register(current, handlers)
                else -> registration.publish(current)
            }
        }
    }
    DisposableEffect(key) {
        onDispose { holder.registration?.unregister(); holder.registration = null }
    }
}

private class RegistrationHolder { var registration: ReadAloudMediaControl.Registration? = null }
