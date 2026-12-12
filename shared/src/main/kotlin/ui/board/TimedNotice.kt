package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.delay

/**
 * Phase 14 7-5 (12-C3): the timer the modes' short notices had each written out: once [key] changes and the notice
 * [isShown], wait [millis] and [hide] it. A new [key] starts the time again; the same key does not. Each mode passes
 * its own key (the text, or ふたったー風's set count so that the same text starts the time again), its own time and its
 * own way to hide; how a notice looks stays with the mode.
 */
@Composable
internal fun HideNoticeAfter(key: Any?, millis: Long, isShown: () -> Boolean = { key != null }, hide: () -> Unit) {
    val latestIsShown by rememberUpdatedState(isShown)
    val latestHide by rememberUpdatedState(hide)
    LaunchedEffect(key) {
        if (latestIsShown()) {
            delay(millis)
            latestHide()
        }
    }
}
