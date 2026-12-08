package com.valoser.futacha.shared.ui.board

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals

/** ふたちゃ's image page (owner 2026-12-09: standard components): the pan stops at the image as shown, not the screen. */
class ThreadImagePreviewPanTest {
    private val portrait = IntSize(1000, 2000)

    @Test fun aSquareImageIsShownAtTheScreensWidth() {
        assertEquals(Size(1000f, 1000f), imagePreviewShownSize(Size(256f, 256f), portrait))
        assertEquals(Size(1000f, 2000f), imagePreviewShownSize(Size.Unspecified, portrait), "unknown size: the screen")
    }

    @Test fun thePanStopsAtTheShownImagesEdgesAndAShortSideStaysCentred() {
        val shown = Size(1000f, 1000f)
        // At 1.5x the square is 1500 x 1500: 250px of slack sideways; still shorter than the screen's 2000 upright.
        assertEquals(Offset(250f, 0f), clampImagePreviewPan(Offset(900f, 900f), shown, portrait, 1.5f))
        // At 3x it is 3000 x 3000: 1000px sideways, 500px upright.
        assertEquals(Offset(-1000f, 500f), clampImagePreviewPan(Offset(-5000f, 5000f), shown, portrait, 3f))
        assertEquals(Offset.Zero, clampImagePreviewPan(Offset(Float.NaN, 1f), shown, portrait, 3f))
    }
}
