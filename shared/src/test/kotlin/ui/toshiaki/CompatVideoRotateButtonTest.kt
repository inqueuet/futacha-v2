package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompatVideoRotateButtonTest {
    @Test
    fun onlyLandscapeVideosOfferTheButtonAndARotatedOneCanTurnBack() {
        assertTrue(toshiakiShowVideoRotateButton(true, 1920 to 1080, rotated = false))
        assertFalse(toshiakiShowVideoRotateButton(true, 1080 to 1920, rotated = false))
        assertFalse(toshiakiShowVideoRotateButton(true, null, rotated = false))
        assertTrue(toshiakiShowVideoRotateButton(true, null, rotated = true))
        assertFalse(toshiakiShowVideoRotateButton(false, 1920 to 1080, rotated = false))
    }
}
