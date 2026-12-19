package com.valoser.futacha.shared.ui.picker

import com.valoser.futacha.shared.ui.board.fileManagerIconCacheKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * One file manager's failure leaves out only that one: a query that fails, an app removed after it was listed, a label
 * that breaks. Only a listing where every query failed is unreadable, which is not "no file manager". Before, one
 * failure while the list was read failed the whole picker.
 */
class FileManagerListingTest {
    private data class Candidate(val pkg: String?, val label: String?)

    private fun listing(vararg answers: () -> List<Candidate>) = collectFileManagers(
        queries = answers.toList(),
        query = { it() },
        packageOf = { it.pkg },
        labelOf = { it.label ?: throw IllegalStateException("the app is gone") },
    )

    @Test fun aFailingQueryOrLabelLeavesOutOnlyItself() {
        val found = listing(
            { listOf(Candidate("a", "A"), Candidate("gone", null)) },
            { throw SecurityException("this query failed") },
            { listOf(Candidate("a", "A"), Candidate("b", "B"), Candidate(null, "no package")) },
        )
        assertEquals(FileManagerListing.Found(listOf(FileManagerApp("a", "A"), FileManagerApp("b", "B")), complete = false), found)
    }

    @Test fun onlyEveryQueryFailingIsUnreadableAndNothingFoundIsEmpty() {
        assertEquals(FileManagerListing.Unavailable, listing({ throw IllegalStateException("1") }, { throw SecurityException("2") }))
        assertEquals(FileManagerListing.Found(emptyList(), complete = false), listing({ emptyList() }, { throw SecurityException("2") }))
        assertEquals(FileManagerListing.Found(emptyList(), complete = true), listing())
    }

    /** An empty answer from one query and a failure of the next: shown as empty, but never kept as the list. */
    @Test fun aListReadInPartIsShownButNotKept() {
        val part = listing({ emptyList() }, { throw SecurityException("2") }, { listOf(Candidate("a", "A")) })
        assertEquals(FileManagerListing.Found(listOf(FileManagerApp("a", "A")), complete = false), part)
        assertEquals(null, com.valoser.futacha.shared.ui.board.fileManagerListToKeep(part))
        val labelLost = listing({ listOf(Candidate("a", "A"), Candidate("gone", null)) })
        assertEquals(null, com.valoser.futacha.shared.ui.board.fileManagerListToKeep(labelLost))
        val whole = listing({ listOf(Candidate("a", "A")) }, { listOf(Candidate("b", "B")) })
        assertEquals(listOf(FileManagerApp("a", "A"), FileManagerApp("b", "B")), com.valoser.futacha.shared.ui.board.fileManagerListToKeep(whole))
        assertEquals(null, com.valoser.futacha.shared.ui.board.fileManagerListToKeep(FileManagerListing.Unavailable))
    }

    /** An app whose first candidate's label cannot be read is listed through another candidate of its own. */
    @Test fun theDuplicatesGoOnlyOnceALabelIsRead() {
        val found = listing({ listOf(Candidate(" files ", null), Candidate("docs", "Docs")) }, { listOf(Candidate("files", "Files")) })
        assertEquals(FileManagerListing.Found(listOf(FileManagerApp("files", "Files"), FileManagerApp("docs", "Docs")), complete = true), found)
    }

    @Test fun anUpdatedAppsIconIsNotTakenFromTheCache() {
        assertNotEquals(fileManagerIconCacheKey("a", 96, 1L), fileManagerIconCacheKey("a", 96, 2L))
        assertEquals(fileManagerIconCacheKey("a", 96, 1L), fileManagerIconCacheKey("a", 96, 1L))
    }
}
