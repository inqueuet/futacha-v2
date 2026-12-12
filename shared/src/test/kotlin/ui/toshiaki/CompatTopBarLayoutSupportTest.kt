package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertEquals

class CompatTopBarLayoutSupportTest {
    @Test
    fun topBarGrowsWithAccessibilityFontScaleWithoutShrinkingAtDefault() {
        assertEquals(56f, toshiakiTopBarHeightDp(0.85f))
        assertEquals(56f, toshiakiTopBarHeightDp(1f))
        assertEquals(72.8f, toshiakiTopBarHeightDp(1.3f), absoluteTolerance = 0.001f)
        assertEquals(112f, toshiakiTopBarHeightDp(2f))
    }
}
