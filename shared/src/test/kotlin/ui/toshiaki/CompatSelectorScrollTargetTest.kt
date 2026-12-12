package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** aimg seq45: the tab strip keeps the thread being read in view. */
class CompatSelectorScrollTargetTest {
    @Test
    fun aCurrentTabInViewDoesNotMoveTheRow() {
        assertNull(toshiakiSelectorScrollTarget(3, listOf(2, 3, 4, 5), 6))
    }

    @Test
    fun aCurrentTabOffScreenComesToTheMiddle() {
        assertEquals(17, toshiakiSelectorScrollTarget(20, listOf(0, 1, 2, 3, 4, 5), 6))
        assertEquals(0, toshiakiSelectorScrollTarget(1, emptyList(), 6))
    }
}
