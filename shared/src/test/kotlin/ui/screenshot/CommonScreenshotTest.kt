package com.valoser.futacha.shared.ui.screenshot

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.ui.board.BugReportDialog
import com.valoser.futacha.shared.ui.board.ModeOperationGuideDialog
import com.valoser.futacha.shared.ui.board.SaveResultDialog
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test

/**
 * Phase 14 stage 1 (design 3-1): the windows every mode shares - the bug report, the save result and the operation
 * guide of each mode. They are AlertDialogs, so they are pictured with the clock stepped by hand ([shootWindow]).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-420dpi", sdk = [35])
class CommonScreenshotTest {
    @get:Rule val compose = createComposeRule()

    /**
     * Opened only after setContent returns: setContent waits for idle, and a window holding a text field (the bug report,
     * like としあき(仮)'s 巡回管理) never lets Compose go idle under Robolectric. Whether it keeps redrawing on a device
     * is checked in the 3-2 records.
     */
    private fun window(name: String, content: @Composable () -> Unit) {
        val open = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { MaterialTheme { if (open.value) content() } }}
        compose.mainClock.autoAdvance = false
        // On the UI thread with the apply notice sent, as a press would: under the queued test dispatcher a write from
        // the test thread waits for a frame nobody asks for.
        compose.runOnUiThread {
            open.value = true
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        }
        compose.shootWindow(MODE, name)
    }

    @Test fun bugReport() = window("bug-report") { BugReportDialog("15.0", "標準", onDismiss = {}) }

    @Test fun saveResult() = window("save-result") { SaveResultDialog("画像を保存しました\nPictures/futacha/410000.jpg", show = 1, onDismiss = {}) }

    @Test fun saveResultWithShare() =
        window("save-result-share") { SaveResultDialog("画像を保存しました", show = 1, onDismiss = {}, onShare = {}) }

    @Test fun savePlace() = window("save-place") {
        com.valoser.futacha.shared.ui.board.PhotoSavePlaceDialog(
            fileOn = true, photosOn = true, saving = false, keeps = true, onKeeps = {}, onFile = {}, onPhotos = {}, onClose = {})
    }

    @Test fun saveNotice() =
        window("save-notice") { SaveResultDialog("保存しました", show = 1, onDismiss = {}, onShare = {}, transientSuccess = true) }

    @Test fun guideToshiaki() = window("guide-toshiaki") { ModeOperationGuideDialog(ExperienceProfile.TOSHIAKI_COMPAT, onDismiss = {}) }
    @Test fun guideFutaber() = window("guide-futaber") { ModeOperationGuideDialog(ExperienceProfile.FUTABER, onDismiss = {}) }
    @Test fun guideFtutter() = window("guide-ftutter") { ModeOperationGuideDialog(ExperienceProfile.FTUTTER, onDismiss = {}) }
    @Test fun guideFutacha() = window("guide-futacha") { ModeOperationGuideDialog(ExperienceProfile.FUTACHA, onDismiss = {}) }

    private companion object {
        const val MODE = "common"
    }
}
