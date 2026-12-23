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
            "ui/futaber/FutaberVolumeKeysAndSorts.kt"
        ).forEach { assertTrue("rememberPhotoSaveDestination(" in source(it), it) }
        val ftutter = source("ui/ftutter/FtutterThreadHost.kt")
        assertTrue("saveOne = { url -> saver?.saveOrShare(url, shareAfterSave = false)" in ftutter)
        assertTrue("withDestination = { start -> if (saver != null) saver.withSaveDestination(start)" in ftutter)
    }

    /** The shared media saver asks before each save; a screen that asked too made the person choose twice for one save. */
    @Test fun aScreenThatSavesThroughTheSharedSaverNeverAsksItself() {
        val asking = Regex("""\brememberPhotoSaveDestination\(""")
        val withSaver = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }
            .map { it to it.readText().replace("internal fun rememberFutaberMediaSaver(", "") }
            .filter { (_, text) -> "rememberFutaberMediaSaver(" in text }.toList()
        assertTrue(withSaver.size >= 2, "the screens that use it are found: ${withSaver.map { it.first.name }}")
        val twice = withSaver.filter { (file, text) -> file.name != "FutaberVolumeKeysAndSorts.kt" && asking.containsMatchIn(text) }
        assertTrue(twice.isEmpty(), "asks a second time: ${twice.map { it.first.name }}")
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
