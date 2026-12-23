package com.valoser.futacha.shared.ui.toshiaki

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * An accepted post's draft that could not be removed is told, and keeps its file: it came back silently, without its
 * picture, and the person sent the same text again.
 */
class ToshiakiAcceptedPostDraftTest {
    @Test
    fun aDraftThatCannotBeRemovedIsToldAndKeepsItsFile() = runBlocking {
        var fileRemoved = false
        val kept = removeAcceptedToshiakiPostDraft(
            removeDraft = { throw java.io.IOException("database is locked") },
            removeDraftFile = { fileRemoved = true },
        )
        assertEquals(ToshiakiAcceptedPostDraft.Kept, kept)
        assertEquals(false, fileRemoved, "the draft left behind names a whole file")

        val removed = removeAcceptedToshiakiPostDraft(removeDraft = { true }, removeDraftFile = { fileRemoved = true })
        assertEquals(ToshiakiAcceptedPostDraft.Removed, removed)
        assertEquals(true, fileRemoved)
    }

    @Test
    fun aFileThatCannotBeRemovedLeavesTheDraftRemoved() = runBlocking {
        val removed = removeAcceptedToshiakiPostDraft(removeDraft = { true }, removeDraftFile = { throw java.io.IOException("busy") })
        assertEquals(ToshiakiAcceptedPostDraft.Removed, removed)
    }
}
