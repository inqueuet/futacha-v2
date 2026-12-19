package com.valoser.futacha.shared.ui.board.boards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test

class HistoryImportSelectionTest {
    @Test fun aToggleKeepsTheOrderAndNeverChangesTheSetGiven() {
        val selected = linkedSetOf("c", "a", "b")
        val off = toggledSelection(selected, "a", checked = false)
        assertEquals(listOf("c", "b"), off.toList())
        assertEquals(listOf("c", "a", "b"), selected.toList())
        val on = toggledSelection(off, "z", checked = true)
        assertEquals(listOf("c", "b", "z"), on.toList())
        assertNotSame(off, on)
        // On again what is on, off again what is off: the same rows.
        assertEquals(on.toList(), toggledSelection(on, "z", checked = true).toList())
        assertEquals(off.toList(), toggledSelection(off, "q", checked = false).toList())
    }

    @Test fun manyTapsOnALargeSelectionStayRight() {
        var selected: Set<String> = (0 until 5_000).mapTo(linkedSetOf()) { "s$it" }
        for (i in 0 until 5_000 step 2) selected = toggledSelection(selected, "s$i", checked = false)
        assertEquals(2_500, selected.size)
        assertEquals("s1", selected.first())
    }
}
