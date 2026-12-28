package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.model.CatalogItem
import kotlin.test.Test
import kotlin.test.assertEquals

class FtutterCatalogZoomUrlTest {
    private fun shown(full: String?, isVideo: Boolean = false): String? {
        val item = CatalogItem("1", "https://board.futakuro.com/may/res/1.htm", "t", "https://board.futakuro.com/may/thumb/1s.jpg", full, replyCount = 1)
        return ftutterThumbnailSources(ftutterCatalogZoomUrl(item, isVideo), item.thumbnailUrl, quality = 0, wifi = false).primary
    }

    /** ふたボード's catalog names no original: the zoom opened on an empty screen. */
    @Test fun theZoomShowsTheThumbnailWhereTheCatalogNamesNoOriginal() {
        assertEquals("https://board.futakuro.com/may/thumb/1s.jpg", shown(full = null))
        assertEquals("https://board.futakuro.com/may/src/1.png", shown(full = "https://board.futakuro.com/may/src/1.png"))
        assertEquals("https://board.futakuro.com/may/thumb/1s.jpg", shown(full = "https://board.futakuro.com/may/src/1.mp4", isVideo = true))
    }
}
