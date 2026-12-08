package com.valoser.futacha.shared.ui.board

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ThreadMediaPreviewNeighborTest {
    private fun entry(n: Int) = MediaPreviewEntry("https://may.2chan.net/b/src/$n.png", MediaType.Image, "$n", "t$n")

    @Test fun neighboursWrapAroundLikeThePageTurns() {
        val entries = listOf(entry(1), entry(2), entry(3))
        val state = resolveThreadMediaPreviewDialogState(ThreadMediaPreviewState(previewMediaIndex = 0), entries, false)!!
        assertEquals(entries[2], state.previousEntry)
        assertEquals(entries[1], state.nextEntry)
    }

    @Test fun aSingleAttachmentHasNoNeighbours() {
        val state = resolveThreadMediaPreviewDialogState(ThreadMediaPreviewState(previewMediaIndex = 0), listOf(entry(1)), false)!!
        assertNull(state.previousEntry)
        assertNull(state.nextEntry)
    }
}
