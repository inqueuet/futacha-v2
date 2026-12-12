package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertEquals

class CompatClosedTabStateTest {
    @Test
    fun closedTabStateIsKeptWhileUndoIsPossibleAndDroppedAfterwards() {
        val known = setOf("a", "b", "c")
        // "b" was just closed and can still be restored by Undo.
        assertEquals(setOf("c"), toshiakiStaleThreadStateKeys(known, open = setOf("a"), pendingClose = setOf("b")))
        // Once the Undo batch expires, its state is dropped as well.
        assertEquals(setOf("b", "c"), toshiakiStaleThreadStateKeys(known, open = setOf("a"), pendingClose = emptySet()))
        assertEquals(emptySet(), toshiakiStaleThreadStateKeys(known, open = known, pendingClose = emptySet()))
    }
}
