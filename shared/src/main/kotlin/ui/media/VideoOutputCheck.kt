package com.valoser.futacha.shared.ui.media

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * What the check player of an exported video found. A video this device cannot play is told apart from a failed save
 * (the player's failure reached no one, and the screen said nothing), and it can still be saved: the file may play on
 * another device or in another app. A new export, or going back to editing, is checked again.
 */
@Stable
internal class VideoOutputCheck {
    var unplayable: String? by mutableStateOf(null)
        private set

    fun failedToPlay() { unplayable = VIDEO_OUTPUT_UNPLAYABLE }
    fun newOutput() { unplayable = null }
}

internal const val VIDEO_OUTPUT_UNPLAYABLE = "この端末では書き出した動画を再生できません。保存はできます（他のアプリや端末で再生できる事があります）。"
