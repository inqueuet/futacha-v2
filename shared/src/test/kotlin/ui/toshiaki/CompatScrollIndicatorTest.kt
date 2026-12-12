package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompatScrollIndicatorTest {
    @Test
    fun aDragGoesToTheSamePlaceInTheList() {
        assertEquals(0, toshiakiScrollIndicatorTarget(0f, 1000f, 200))
        assertEquals(99, toshiakiScrollIndicatorTarget(500f, 1000f, 200))
        assertEquals(199, toshiakiScrollIndicatorTarget(1000f, 1000f, 200))
        assertEquals(199, toshiakiScrollIndicatorTarget(1500f, 1000f, 200))
        assertEquals(0, toshiakiScrollIndicatorTarget(-50f, 1000f, 200))
        assertEquals(0, toshiakiScrollIndicatorTarget(300f, 1000f, 0))
    }

    @Test
    fun theFastScrollBarTakesThePlaceOfThePlainOne() {
        assertTrue(toshiakiShowsScrollIndicator(indicatorOn = true, fastScrollOn = false))
        assertFalse(toshiakiShowsScrollIndicator(indicatorOn = true, fastScrollOn = true))
        assertFalse(toshiakiShowsScrollIndicator(indicatorOn = false, fastScrollOn = false))
    }

    @Test
    fun theBarCanBeGrabbedOnlyWhileItShows() {
        // audit2 S11-01: the rail took every touch at the right edge, shown or not.
        assertFalse(toshiakiScrollIndicatorGrabbable(scrolling = false, millisSinceStop = null, grabbing = false))
        assertTrue(toshiakiScrollIndicatorGrabbable(scrolling = true, millisSinceStop = null, grabbing = false))
        assertTrue(toshiakiScrollIndicatorGrabbable(scrolling = false, millisSinceStop = 1_000, grabbing = false))
        assertFalse(toshiakiScrollIndicatorGrabbable(scrolling = false, millisSinceStop = TOSHIAKI_SCROLL_INDICATOR_GRAB_MILLIS, grabbing = false))
        assertTrue(toshiakiScrollIndicatorGrabbable(scrolling = false, millisSinceStop = null, grabbing = true))
    }
}
