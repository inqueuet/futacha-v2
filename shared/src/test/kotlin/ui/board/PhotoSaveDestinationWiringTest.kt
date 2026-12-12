package com.valoser.futacha.shared.ui.board

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.board.thread.ThreadScreen
import com.valoser.futacha.shared.ui.board.thread.ThreadScreenOverlayHost

/** Every mode's single-media save goes through the "ファイルに保存／写真に保存" choice. */
class PhotoSaveDestinationWiringTest {
    private fun source(path: String) = File("src/main/kotlin/$path").readText()

    @Test fun everyModeOffersTheGallerySave() {
        listOf(
            "ui/board/thread/ThreadScreen.kt", "ui/toshiaki/ToshiakiViewerScreen.kt",
            "ui/futaber/FutaberVolumeKeysAndSorts.kt", "ui/ftutter/FtutterThreadHost.kt"
        ).forEach { assertTrue("rememberPhotoSaveDestination(" in source(it), it) }
        val ftutter = source("ui/ftutter/FtutterThreadHost.kt")
        assertTrue(Regex("""saveOne = \{ url ->\s+choosePhotoSaveDestination\(url\)""").containsMatchIn(ftutter))
    }

    @Test fun futachaPreviewOffersImageCopy() {
        assertTrue("rememberImageCopyAction(httpClient, onMessage)" in source("ui/board/thread/ThreadScreenOverlayHost.kt"))
        assertTrue("onMessage = { saveResultMessage = it }" in source("ui/board/thread/ThreadScreen.kt"))
    }

    @Test fun compatViewerOffersImageCopy() {
        assertTrue("rememberImageCopyAction(httpClient) { message = it }" in source("ui/toshiaki/ToshiakiViewerScreen.kt"))
    }

    @Test fun ftutterViewerOffersImageCopy() {
        assertTrue("copyImage = copyImage" in source("ui/ftutter/FtutterThreadHost.kt"))
        assertTrue("ftutter-viewer-copy-image" in source("ui/ftutter/FtutterMedia.kt"))
    }
}
