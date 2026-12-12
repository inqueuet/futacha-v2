package com.valoser.futacha.shared.ui.board

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.board.thread.threadMediaPreviewIndexOfPage
import com.valoser.futacha.shared.ui.board.thread.threadMediaPreviewInitialPage
import com.valoser.futacha.shared.ui.board.thread.threadMediaPreviewPageNearest
import com.valoser.futacha.shared.ui.board.thread.threadMediaPreviewVirtualPageCount

/** ふたちゃ's viewer pager: its pages wrap round like the index (the first page's left neighbour is the last one). */
class ThreadMediaPreviewNeighborTest {
    @Test fun neighboursWrapAroundLikeThePageTurns() {
        val start = threadMediaPreviewInitialPage(currentIndex = 0, pageCount = 3)
        assertEquals(0, threadMediaPreviewIndexOfPage(start, 3))
        assertEquals(2, threadMediaPreviewIndexOfPage(start - 1, 3), "the previous page is the last attachment")
        assertEquals(1, threadMediaPreviewIndexOfPage(start + 1, 3))
        val last = threadMediaPreviewInitialPage(currentIndex = 2, pageCount = 3)
        assertEquals(0, threadMediaPreviewIndexOfPage(last + 1, 3), "the next page after the last is the first")
        assertTrue(start > 0 && start < threadMediaPreviewVirtualPageCount(3) - 1, "pages before and after the start exist")
    }

    @Test fun aSingleAttachmentHasOnePageAndNoNeighbours() {
        assertEquals(1, threadMediaPreviewVirtualPageCount(1))
        assertEquals(0, threadMediaPreviewInitialPage(currentIndex = 0, pageCount = 1))
        assertEquals(0, threadMediaPreviewVirtualPageCount(0))
    }

    @Test fun anIndexChangedFromOutsideMovesToTheNearestPageShowingIt() {
        val start = threadMediaPreviewInitialPage(currentIndex = 0, pageCount = 4)
        assertEquals(start + 1, threadMediaPreviewPageNearest(start, 1, 4))
        assertEquals(start - 1, threadMediaPreviewPageNearest(start, 3, 4), "index 3 from index 0 is one page back, not three ahead")
        assertEquals(start, threadMediaPreviewPageNearest(start, 0, 4))
        assertEquals(3, threadMediaPreviewPageNearest(0, 3, 4), "stays inside the pager at its first page")
    }
}
