package com.valoser.futacha.shared.ui.util

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PointerFractionTest {
    @Test fun aPaneWithoutAreaGivesNoFraction() {
        assertNull(pointerFraction(10f, 10f, IntSize(0, 100)))
        assertNull(pointerFraction(10f, 10f, IntSize(100, 0)))
        assertNull(pointerFraction(10f, 10f, IntSize(-1, -1)))
        assertNull(pointerFraction(Float.NaN, 10f, IntSize(100, 100)))
    }

    @Test fun aPaneWithAreaGivesTheFraction() {
        assertEquals(Offset(0.5f, 0.25f), pointerFraction(50f, 25f, IntSize(100, 100)))
        assertEquals(Offset(1f, 1f), pointerFraction(1f, 1f, IntSize(1, 1)))
    }
}
