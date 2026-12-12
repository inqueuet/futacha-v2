package com.valoser.futacha.shared.ui.board

import kotlin.test.Test

class AimogeMultiAttachmentRowsSourceTest {
    @Test
    fun everyModesPostRowDrawsTheExtraFiles() {
        // Before: all four rows drew only Post.imageUrl.
        val root = java.io.File("src/main/kotlin/ui")
        listOf(
            "board/thread/ThreadPostComponents.kt",
            "toshiaki/ToshiakiPostRow.kt",
            "futaber/FutaberThread.kt",
            "ftutter/FtutterPostViews.kt"
        ).forEach { path ->
            val source = java.io.File(root, path).readText()
            kotlin.test.assertTrue(source.contains("PostExtraAttachments("), "$path does not draw the extra files")
        }
    }

}
