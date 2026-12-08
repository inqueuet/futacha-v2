package com.valoser.futacha.shared.ui.board

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** Every mode's single-media save goes through the "ファイルに保存／写真に保存" choice. */
class PhotoSaveDestinationWiringTest {
    private fun source(path: String) = File("src/main/kotlin/$path").readText()

    @Test fun everyModeOffersTheGallerySave() {
        listOf(
            "ui/board/ThreadScreen.kt", "ui/compat/CompatViewerScreen.kt",
            "ui/futaber/FutaberParityB1b.kt", "ui/ftutter/FtutterApp.kt"
        ).forEach { assertTrue("rememberPhotoSaveDestination(" in source(it), it) }
        val ftutter = source("ui/ftutter/FtutterApp.kt")
        assertTrue(Regex("""saveOne = \{ url ->\s+choosePhotoSaveDestination\(url\)""").containsMatchIn(ftutter))
    }

    @Test fun futachaPreviewOffersImageCopy() {
        assertTrue("rememberImageCopyAction(httpClient, onMessage)" in source("ui/board/ThreadScreenOverlayHost.kt"))
        assertTrue("onMessage = { saveResultMessage = it }" in source("ui/board/ThreadScreen.kt"))
    }

    @Test fun compatViewerOffersImageCopy() {
        assertTrue("rememberImageCopyAction(httpClient) { message = it }" in source("ui/compat/CompatViewerScreen.kt"))
    }

    @Test fun ftutterViewerOffersImageCopy() {
        assertTrue("copyImage = copyImage" in source("ui/ftutter/FtutterApp.kt"))
        assertTrue("ftutter-viewer-copy-image" in source("ui/ftutter/FtutterMedia.kt"))
    }
}
