package com.valoser.futacha.wear.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A heading says "なし" only when the phone has none; items all left out are told as on the phone. */
class WatchListLabelsTest {
    @Test fun aHeadingWithATotalButNoRowSaysToLookOnThePhone() {
        assertEquals("なし", watchListEmptyLabel(0))
        assertEquals("1 件はスマホで見てください", watchListEmptyLabel(1))
        assertEquals("ほか 2 件はスマホで見てください", watchListMoreLabel(sent = 3, total = 5))
        assertNull(watchListMoreLabel(sent = 3, total = 3))
    }
}
