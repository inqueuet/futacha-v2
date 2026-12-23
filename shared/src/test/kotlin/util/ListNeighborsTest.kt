package com.valoser.futacha.shared.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ListNeighborsTest {
    private val tabs = listOf("a", "b", "c")

    @Test fun theNeighbourOfAnItemInTheList() {
        assertEquals("c", tabs.neighborOf(1) { it == "b" })
        assertEquals("a", tabs.neighborOf(-1) { it == "b" })
        assertNull(tabs.neighborOf(1) { it == "c" })
        assertNull(tabs.neighborOf(-1) { it == "a" })
    }

    /** An item not in the list has no neighbour: -1 + 1 gave the first tab. */
    @Test fun anItemNotInTheListHasNoNeighbour() {
        assertNull(tabs.neighborOf(1) { it == "gone" })
        assertNull(tabs.neighborOf(-1) { it == "gone" })
    }
}
