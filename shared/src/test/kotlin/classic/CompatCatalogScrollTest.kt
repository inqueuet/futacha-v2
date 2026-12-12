package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPullLabel
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPullLabel
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPullContentOffsetPx
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPullVisualProgress
import com.valoser.futacha.shared.ui.toshiaki.updateCompatPullDrag
import com.valoser.futacha.shared.ui.toshiaki.shouldScrollCompatCatalogToTopAfterRefresh
import com.valoser.futacha.shared.ui.toshiaki.shouldTriggerCompatPullRefresh
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompatCatalogScrollTest {
    @Test
    fun pullLabelChangesAtMeasuredHeaderThresholdInBothDirections() {
        assertEquals(ToshiakiPullLabel.PULL, toshiakiPullLabel(47.9f, 48f, refreshing = false))
        assertEquals(ToshiakiPullLabel.RELEASE, toshiakiPullLabel(48f, 48f, refreshing = false))
        assertEquals(ToshiakiPullLabel.RELEASE, toshiakiPullLabel(-48f, 48f, refreshing = false))
        assertEquals(ToshiakiPullLabel.LOADING, toshiakiPullLabel(1f, 48f, refreshing = true))
        assertFalse(shouldTriggerCompatPullRefresh(47.9f, 48f))
        assertTrue(shouldTriggerCompatPullRefresh(-48f, 48f))
    }

    @Test
    fun pullHintAndContentMoveGraduallyInsteadOfJumpingOnFirstPixel() {
        assertEquals(0.01f, toshiakiPullVisualProgress(1f, 100f), absoluteTolerance = 0.0001f)
        assertEquals(0.5f, toshiakiPullVisualProgress(50f, 100f), absoluteTolerance = 0.0001f)
        assertEquals(1f, toshiakiPullVisualProgress(200f, 100f))
        assertEquals(1f, toshiakiPullContentOffsetPx(1f))
        assertEquals(-12f, toshiakiPullContentOffsetPx(-12f))
    }

    @Test
    fun completedCatalogRefreshResetsTheScrollPosition() {
        assertTrue(shouldScrollCompatCatalogToTopAfterRefresh(refreshSucceeded = true))
        assertFalse(shouldScrollCompatCatalogToTopAfterRefresh(refreshSucceeded = false))
    }

    @Test
    fun pullDragReversalCancelsBeforeRelease() {
        val pulled = updateCompatPullDrag(
            totalDrag = 220f,
            dragAmount = 0f,
            maxAbsDrag = 300f
        )
        assertEquals(220f, pulled.totalDrag)

        val partiallyCancelled = updateCompatPullDrag(
            totalDrag = pulled.totalDrag,
            dragAmount = -100f,
            maxAbsDrag = 300f
        )
        assertEquals(120f, partiallyCancelled.totalDrag)
        assertEquals(-100f, partiallyCancelled.consumedDrag)

        val fullyCancelled = updateCompatPullDrag(
            totalDrag = partiallyCancelled.totalDrag,
            dragAmount = -200f,
            maxAbsDrag = 300f
        )
        assertEquals(0f, fullyCancelled.totalDrag)
        assertEquals(-120f, fullyCancelled.consumedDrag)
    }
}
