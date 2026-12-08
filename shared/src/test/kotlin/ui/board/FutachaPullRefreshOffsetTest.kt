package com.valoser.futacha.shared.ui.board

import kotlin.test.Test
import kotlin.test.assertEquals

/** ふたちゃ's list follows a pull and leaves a space for the indicator (owner 2026-12-09). */
class FutachaPullRefreshOffsetTest {
    @Test fun theListMovesWithThePullUpToTheGap() {
        assertEquals(0f, futachaPullRefreshContentOffsetPx(0f, 0f, 200f))
        assertEquals(100f, futachaPullRefreshContentOffsetPx(0.5f, 0f, 200f))
        assertEquals(200f, futachaPullRefreshContentOffsetPx(1.7f, 0f, 200f), "past the threshold it stops at the gap")
    }

    @Test fun aPullAtTheBottomMovesItUp() {
        assertEquals(-50f, futachaPullRefreshContentOffsetPx(0f, 0.25f, 200f))
        assertEquals(-200f, futachaPullRefreshContentOffsetPx(0f, 3f, 200f))
    }

    @Test fun oddFractionsCountAsNoPull() {
        assertEquals(0f, futachaPullRefreshContentOffsetPx(Float.NaN, -1f, 200f))
    }
}
