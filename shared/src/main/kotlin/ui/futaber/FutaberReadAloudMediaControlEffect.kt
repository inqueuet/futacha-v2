package com.valoser.futacha.shared.ui.futaber

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.valoser.futacha.shared.ui.LocalFutachaAppUnlocked
import com.valoser.futacha.shared.audio.ReadAloudMediaControl
import com.valoser.futacha.shared.ui.ReadAloudMediaControlEffect

/**
 * 9-4: the media session's buttons reach ふたばー風 / ふたったー風's reader while a thread is open. Play resumes a
 * paused run; with nothing paused it starts reading the open thread as the screen's own 読み上げを開始 does
 * ([onStart]: from the first visible post). Audit 4: while not reading the screen registers as idle, which shows no
 * notification of its own (that exists only while reading or paused), and not at all while the app is locked; a
 * start that cannot run from the background fails as the reader's own start does.
 */
@Composable
internal fun FutaberReadAloudMediaControlEffect(
    reader: FutaberReadAloud,
    title: String,
    boardName: String?,
    /** The thread being read, for the launcher's "continue reading" shortcut (11-6). */
    threadUrl: String? = null,
    onStart: () -> Unit
) {
    val appUnlocked by rememberUpdatedState(LocalFutachaAppUnlocked.current)
    ReadAloudMediaControlEffect(
        key = reader,
        state = { futaberMediaControlState(reader.isReading, reader.isPaused, appUnlocked, title, boardName, reader.currentIndex, reader.segmentCount)
            ?.let { state -> if (state.idle) state else state.copy(threadUrl = threadUrl) } },
        onPlay = {
            when (futaberMediaPlayAction(reader.isReading, reader.isPaused)) {
                FutaberMediaPlayAction.Resume -> reader.resume()
                FutaberMediaPlayAction.Start -> if (appUnlocked) onStart()
                FutaberMediaPlayAction.None -> Unit
            }
        },
        onPause = { reader.pause() },
        onStop = { reader.stop() },
        onNext = { reader.skip(1) },
        onPrevious = { reader.skip(-1) }
    )
}

internal enum class FutaberMediaPlayAction { Resume, Start, None }

/** What the media session's play does: resume a paused run, start one when none runs, nothing while reading. */
internal fun futaberMediaPlayAction(isReading: Boolean, isPaused: Boolean): FutaberMediaPlayAction = when {
    !isReading -> FutaberMediaPlayAction.Start
    isPaused -> FutaberMediaPlayAction.Resume
    else -> FutaberMediaPlayAction.None
}

/** What the screen registers: its reading or pause, else (unlocked) an idle entry play can start, else nothing. */
internal fun futaberMediaControlState(
    isReading: Boolean,
    isPaused: Boolean,
    appUnlocked: Boolean,
    title: String,
    boardName: String?,
    index: Int,
    total: Int
): ReadAloudMediaControl.State? = when {
    isReading -> ReadAloudMediaControl.State(title.ifBlank { "読み上げ" }, boardName, isPlaying = !isPaused, index = index, total = total)
    appUnlocked -> ReadAloudMediaControl.State(title.ifBlank { "読み上げ" }, boardName, isPlaying = false, idle = true)
    else -> null
}
