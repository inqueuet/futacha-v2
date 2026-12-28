package com.valoser.futacha.shared.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ThumbnailSizeTest {
    private fun ThumbnailSize?.pair() = this?.let { it.width to it.height }

    /** Pairs read from the live servers of あいもげ and ふたボード: original → thumbnail (ふたボード may be one pixel off). */
    @Test fun theThumbnailOfAnOriginalFitsTheServersBox() {
        for ((original, thumbnail) in listOf(
            (480 to 480) to (250 to 250), (1206 to 2622) to (115 to 250), (1361 to 1234) to (250 to 227), (120 to 80) to (120 to 80),
            (720 to 527) to (250 to 183), (1400 to 784) to (250 to 140), (193 to 181) to (193 to 181), (344 to 135) to (250 to 98), (5000 to 2) to (250 to 1)
        )) assertEquals(thumbnail, ThumbnailSize.ofOriginal(original.first, original.second).pair(), "$original")
    }

    @Test fun aSizeMissingOnOneSideIsNoSize() {
        for ((width, height) in listOf(null to 10, 10 to null, 0 to 10, 10 to 0, -1 to 10, null to null)) {
            assertNull(ThumbnailSize.ofThumbnail(width, height))
            assertNull(ThumbnailSize.ofOriginal(width, height))
            assertNull(ThumbnailSize.ofKept(true, width, height))
        }
    }

    /** 15.5 kept the original's size of ふたボード's pictures: read back it is the thumbnail's, however often it is read. */
    @Test fun aSizeKeptByAnEarlierVersionIsPutRightOnce() {
        assertEquals(250 to 250, ThumbnailSize.ofKept(true, 1254, 1254).pair())
        for (size in listOf(249, 250, 251)) assertEquals(size to 100, ThumbnailSize.ofKept(true, size, 100).pair())
        assertEquals(250 to 100, ThumbnailSize.ofKept(true, 252, 101).pair())
        assertEquals(1254 to 1254, ThumbnailSize.ofKept(false, 1254, 1254).pair(), "another site's is left as it was")
        val once = ThumbnailSize.ofKept(true, 1920, 1080)
        assertEquals(once, ThumbnailSize.ofKept(true, once?.width, once?.height))
    }
}
