package com.valoser.futacha.shared.ui.board

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.board.thread.isThreadMediaPreviewCloseRelease

/** ふたちゃ's viewer, swipe down to close (owner 2026-12-09: standard components). */
class ThreadMediaPreviewCloseTest {
    @Test fun swipeDownClosesPastTheThresholdOrOnADownwardFlick() {
        assertTrue(isThreadMediaPreviewCloseRelease(offsetPx = 160f, velocityY = 0f, thresholdPx = 150f, flingPx = 2000f))
        assertTrue(isThreadMediaPreviewCloseRelease(offsetPx = 40f, velocityY = 2500f, thresholdPx = 150f, flingPx = 2000f))
        assertFalse(isThreadMediaPreviewCloseRelease(offsetPx = 40f, velocityY = 100f, thresholdPx = 150f, flingPx = 2000f))
        assertFalse(isThreadMediaPreviewCloseRelease(offsetPx = 0f, velocityY = 2500f, thresholdPx = 150f, flingPx = 2000f))
    }
}
