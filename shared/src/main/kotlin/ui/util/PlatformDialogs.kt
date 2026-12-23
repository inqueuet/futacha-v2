package com.valoser.futacha.shared.ui.util

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember

/**
 * The one place a platform dialog (`android.app.AlertDialog`) is shown (PlatformDialogArchitectureTest). The app's own
 * windows are Compose dialogs and sheets, which take the screen's FLAG_SECURE (their default policy is to inherit it);
 * a platform dialog is a window of its own and does not, so below API 33 the app lock's protection left it out of the
 * cover. Shown here, a dialog:
 *
 * - is shown only on an activity that is neither finishing nor destroyed (a dialog on an ending activity failed with
 *   BadTokenException);
 * - takes the activity window's FLAG_SECURE;
 * - is dismissed when the composable that holds it leaves ([rememberPlatformDialog]), so its window never outlives the
 *   screen (WindowLeaked).
 *
 * Kept for a frozen mode's look (the reference app's menus are platform dialogs); a new dialog is a Compose one.
 */
class PlatformDialog internal constructor() {
    private var shown: Dialog? = null

    /** Shows the dialog [build] describes on [activity], in place of the one shown before; on the main thread. */
    fun show(activity: Activity, build: (AlertDialog.Builder) -> AlertDialog.Builder) {
        dismiss()
        if (activity.isFinishing || activity.isDestroyed) return
        val dialog = build(AlertDialog.Builder(activity)).create()
        if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        dialog.show()
        shown = dialog
    }

    fun dismiss() {
        shown?.takeIf { it.isShowing }?.dismiss()
        shown = null
    }
}

/** A [PlatformDialog] dismissed when this composable leaves the composition. */
@Composable
fun rememberPlatformDialog(): PlatformDialog {
    val dialog = remember { PlatformDialog() }
    DisposableEffect(dialog) { onDispose { dialog.dismiss() } }
    return dialog
}
