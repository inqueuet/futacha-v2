package com.valoser.futacha.shared.testing

import kotlin.test.Test
import kotlin.test.assertEquals

class TimeBoundariesTest {
    @Test fun eachLimitIsTriedOneBeforeAtAndOneAfter() {
        assertEquals(listOf(699L, 700L, 701L, 999L, 1_000L, 1_001L), timesAround(700, 1_000))
    }

    @Test fun repeatsAndTimesBelowTheStartAreLeftOut() {
        assertEquals(listOf(1L, 2L, 3L), timesAround(1, 2))
        assertEquals(listOf(9L, 10L, 11L), timesAround(10, 10))
    }

    @Test fun aChangeBackIsTriedAtEveryGapAfterEveryFirstTime() {
        val pairs = changeAndChangeBack(listOf(1_500L, 2_000L), 700)
        assertEquals(6, pairs.size)
        assertEquals(1_500L to 2_199L, pairs.first())
        assertEquals(2_000L to 2_701L, pairs.last())
    }
}
