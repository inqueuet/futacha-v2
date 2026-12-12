package com.valoser.futacha.shared.ui.board

import androidx.compose.ui.geometry.Size
import kotlin.test.Test
import kotlin.test.assertEquals
import com.valoser.futacha.shared.ui.board.thread.futachaViewerMaxZoomFactor

/** ふたちゃ's viewer zoom limit on Telephoto (owner 2026-12-09): 6 times the fitted image, whatever its pixel size. */
class ThreadImagePreviewZoomTest {
    @Test fun aLargeImageZoomsToSixTimesItsFittedSize() {
        // 4000 px wide shown 1000 px wide: fitted at 0.25 of its pixels, so the limit is 1.5 of its pixels.
        assertEquals(1.5f, futachaViewerMaxZoomFactor(Size(4000f, 6000f), Size(1000f, 1500f)), 0.0001f)
    }

    @Test fun aSmallImageShownLargerStillZoomsSixTimesFurther() {
        assertEquals(24f, futachaViewerMaxZoomFactor(Size(250f, 250f), Size(1000f, 1000f)), 0.0001f)
    }

    @Test fun anUnknownSizeFallsBackToSix() {
        assertEquals(6f, futachaViewerMaxZoomFactor(Size.Unspecified, Size(1000f, 1000f)))
        assertEquals(6f, futachaViewerMaxZoomFactor(Size(0f, 0f), Size(1000f, 1000f)))
        assertEquals(6f, futachaViewerMaxZoomFactor(Size(100f, 100f), Size.Zero))
    }
}
