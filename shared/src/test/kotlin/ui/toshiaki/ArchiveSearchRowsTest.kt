package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.network.ArchiveSearchItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/** The archive search's rows: worked out from its inputs, and shown only for the rows they came from. */
class ArchiveSearchRowsTest {
    private val remote = item("1", "猫の話", status = null)
    private val local = item("2", "猫と犬", status = "端末履歴")
    private val fetched = listOf(remote, local)

    private val onDevice = setOf(toshiakiArchiveRowKey(local))

    private fun inputs(query: String, fetched: List<ArchiveSearchItem> = this.fetched, aimoge: Boolean = false, searched: String = "猫") =
        ToshiakiArchiveSearchInputs(fetched, onDevice, query, "OR", searched, emptyMap(), aimoge)

    @Test fun theRowsFollowTheWordsInTheField() {
        assertEquals(listOf("1", "2"), inputs("猫").archiveSearchRows().map { it.threadId })
        assertEquals(listOf("2"), inputs("犬").archiveSearchRows().map { it.threadId })
    }

    @Test fun anAimogeSearchShowsOnlyHistoryForWordsItWasNotSearchedFor() {
        assertEquals(listOf("1", "2"), inputs("猫", aimoge = true).archiveSearchRows().map { it.threadId })
        // "の" is in the fetched あいもげ row only: it was not found for "の", so it is not shown for it.
        assertEquals(listOf("1"), inputs("の").archiveSearchRows().map { it.threadId })
        assertEquals(emptyList(), inputs("の", aimoge = true).archiveSearchRows().map { it.threadId })
    }

    @Test fun rowsAreShownForTheirOwnInputsAndWhileNewWordsAreWorkedOutOfTheSameRows() {
        val shown = ToshiakiArchiveSearchShown(inputs("猫"), listOf(remote, local))
        assertSame(shown.rows, shown.rowsFor(inputs("猫")))
        // Typing: the rows for the new words are not ready yet, the ones of the same fetched rows stay.
        assertSame(shown.rows, shown.rowsFor(inputs("猫の")))
        // A new search with other rows: they are not the old one's (one with the same rows is the same input).
        assertNull(shown.rowsFor(inputs("猫", fetched = listOf(remote))))
        assertSame(shown.rows, shown.rowsFor(inputs("猫", fetched = listOf(remote, local))))
        assertNull(shown.rowsFor(ToshiakiArchiveSearchInputs(fetched, onDevice, "猫", "OR", "猫", mapOf("1" to setOf("猫")), false)))
    }

    /**
     * A thread both in あいもげ's archive and in this device's history is shown with the archive's row; changing the
     * words keeps it, as this device has it. Before, the merge kept only the archive's status, the history mark was
     * lost, and the thread went away.
     */
    @Test fun aThreadAlsoInTheHistoryStaysWhenTheWordsChange() {
        val both = item("3", "猫と鳥", status = "保存済み")
        val history = com.valoser.futacha.shared.classic.ClassicHistoryEntry(
            canonicalUrl = "https://may.2chan.net/b/res/3.htm", originalUrl = "https://may.2chan.net/b/res/3.htm", boardKey = "may-b", boardName = "may/b", threadNo = "3",
            title = "猫と鳥", replyCount = 3, contentUpdatedAtEpochMillis = 1L
        )
        val merged = mergeCompatArchiveSearchItems(listOf(both, remote), listOf(history), null)
        assertEquals(listOf("3", "1"), merged.items.map { it.threadId })
        assertEquals("保存済み", merged.items.first().status)
        val changed = ToshiakiArchiveSearchInputs(merged.items, merged.onDevice, "鳥", "OR", "猫", emptyMap(), aimoge = true)
        assertEquals(listOf("3"), changed.archiveSearchRows().map { it.threadId })
        // Each order of the two rows in the merge, and a thread only in the archive stays out.
        val reversed = mergeCompatArchiveSearchItems(listOf(remote, both), listOf(history), null)
        assertEquals(setOf(toshiakiArchiveRowKey(both)), reversed.onDevice)
        assertEquals(emptyList(), ToshiakiArchiveSearchInputs(reversed.items, reversed.onDevice, "話", "OR", "猫", emptyMap(), true)
            .archiveSearchRows().map { it.threadId })
    }

    private fun item(id: String, title: String, status: String?) =
        ArchiveSearchItem(threadId = id, server = "may", board = "b", title = title, htmlUrl = "https://may.2chan.net/b/res/$id.htm", status = status)
}
