package com.valoser.futacha.shared.state

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A history deletion is matched by the whole thread (its key and its thread URL), never by the key alone: every read
 * of the kept deletions goes through one lookup, and the thread URL comes from one function that both history stores use.
 */
class WholeThreadDeletionMatchArchitectureTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "shared/src").isDirectory }
    private fun source(path: String) = File(root, path).readText()

    @Test fun theKeptDeletionsAreReadOnlyThroughTheWholeThreadLookup() {
        val operations = source("shared/src/main/kotlin/state/AppStateHistoryOperationsSupport.kt")
        // Index reads ([key]) and lookups (in, get) of the deletions: the loader's own check, and the lookup's.
        val reads = Regex("""deletedHistoryAtByKey\[|in deletedHistoryAtByKey|deletedHistoryAtByKey\.get\(""").findAll(operations).count()
        assertEquals(4, reads, "the loader's key check and put, and the whole-thread lookup's key check and read")
        val lookup = operations.substringAfter("private fun deletionKeysOf(").substringBefore("\n    }\n")
        assertTrue("in deletedHistoryAtByKey" in lookup && "deletedKeysByUrl[url]" in lookup, "the lookup reads the key and the URL")
        assertTrue(operations.substringAfter("private fun deletionsOf(id: HistoryThreadIdentity)").substringBefore("\n\n").contains("deletionKeysOf(id)"))
    }

    @Test fun bothStoresNameAThreadByTheOneUrlFunction() {
        val sharing = source("shared/src/main/kotlin/classic/ClassicDataSharing.kt")
        val toCompat = sharing.substringAfter("fun ThreadHistoryEntry.toCompatHistoryEntry()").substringBefore("\n}\n")
        assertTrue("val canonicalUrl = historyThreadUrl() ?: return null" in toCompat, "the other mode's store keys its deletions by it")
        assertTrue("siteThreadUrlOnBoard(" !in toCompat)
        assertTrue("historyThreadUrl()" in sharing.substringAfter("private fun historyIdentity(").substringBefore("\n\n"))
    }
}
