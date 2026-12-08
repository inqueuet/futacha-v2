package com.valoser.futacha.shared.ui.compat

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * audit2 S17C-01: としあき(仮)'s 「画像を共有」 always hands the picture itself to the share target. With a save
 * destination chosen, the file path was dropped and only the URL went, typed as a picture.
 */
class CompatShareImageAttachesFileSourceTest {
    @Test
    fun theSharedPictureIsSavedInTheAppsFolderAndItsFileIsPassed() {
        val app = File("src/main/kotlin/ui/compat/CompatibilityApp.kt").readText()
        val start = app.indexOf("onShareImage = {")
        assertTrue(start >= 0)
        val share = app.substring(start, app.indexOf("searchTargets = compatImageSearchActionTargets(", start))
        assertTrue("baseSaveLocation = null" in share, share)
        assertTrue("share(mediaUrl, mime, fs.resolveAbsolutePath(\"\$MANUAL_SAVE_DIRECTORY/\${saved.relativePath}\"))" in share, share)
        assertTrue("manualSaveLocation" !in share, share)
    }
}
