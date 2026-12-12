package com.valoser.futacha.shared.ui.board.thread

import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

/**
 * The reply form's window. On Android it draws under the system bars and is not panned by the keyboard: a panned
 * window plus the form's own keyboard padding moved the form twice, and the comment's first lines went off the top
 * of the screen (may 1449257110). The top bar then reaches under the status bar and the form pads the navigation bar ([threadFormPadsSystemBars]).
 */
internal fun threadFormDialogProperties() = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)

internal val threadFormPadsSystemBars: Boolean = true

/**
 * Pins the reply form window's soft input mode to ADJUST_RESIZE (v1 review R-3: on an Xperia 5 / Android 11 the
 * comment went off the top when the keyboard opened, because the window was left with the theme's or the device's
 * mode and was panned). ADJUST_RESIZE, not ADJUST_NOTHING: with `decorFitsSystemWindows = false` the window is not
 * actually shrunk on API 30+, and below API 30 only a resize-mode window gets the keyboard's insets, which the
 * form's `imePadding()` needs. Either way the window is never panned, so the form moves once, by `imePadding()`.
 */
@Composable
internal fun ThreadFormDialogSoftInputMode() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    SideEffect {
        @Suppress("DEPRECATION")
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                (window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE)
        )
    }
}
