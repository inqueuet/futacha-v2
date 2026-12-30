package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A history row's address is read (with regular expressions) through the row's memo, once: the history is published again
 * at every change with up to 20,000 rows, and reading each address again took 0.9 GB of memory to open one thread. A
 * reader outside the memo is in the table, with why the whole history does not pass it at each change.
 */
class HistoryRowAddressArchitectureTest {
    @Test fun aRowsAddressIsReadThroughItsMemo() {
        val found = ProductionCode.files.filter { "ThreadHistoryEntry" in it.text || "ClassicHistoryEntry" in it.text }
            .flatMap { file -> outsideTheMemo(blankCommentsAndStrings(file.text)).map { file.nameWithExtension } }
            .groupingBy { it }.eachCount()
        assertEquals("a row's address read outside its memo", ALLOWED.mapValues { it.value.first }, found)
    }

    @Test fun theRuleFindsTheEarlierForms() {
        assertEquals(1, outsideTheMemo("rowUrl.contains(path) && boardAddressKey(entry.boardUrl) == address").size)
        assertEquals(1, outsideTheMemo("entries.mapNotNull { entry -> threadHistoryKey(entry.canonicalUrl) }").size)
        assertEquals(1, outsideTheMemo("fun ThreadHistoryEntry.url() = canonicalizeSiteThreadUrlAsLegacy(boardUrl)").size)
        assertEquals(0, outsideTheMemo("has(entry.boardId) { entry.memo.boardKey { boardAddressKey(entry.boardUrl) } }").size)
        assertEquals(0, outsideTheMemo("val url = memo.threadUrl { canonicalizeSiteThreadUrlAsLegacy(boardUrl) }").size)
    }

    private fun outsideTheMemo(code: String): List<String> {
        val inside = MEMO.findAll(code).map { it.range.last..closing(code, it.range.last) }.toList()
        return READS.findAll(code).filter { read -> inside.none { read.range.first in it } }.map { it.value }.toList()
    }

    private fun closing(code: String, open: Int): Int {
        var depth = 0
        for (at in open until code.length) when (code[at]) { '{' -> depth++; '}' -> if (--depth == 0) return at }
        return code.length
    }

    private companion object {
        val MEMO = Regex("""\bmemo\.\w+(?:\([^(){}]*\))?\s*\{""")
        val READS = Regex(
            """\b(?:canonicalize\w+|boardAddressKey|threadHistoryKey|siteCanonicalBoardUrlOf|storeCanonical\w+|threadBoardUrlOf|""" +
                """boardSiteOf|futabaAddressOfArchive|ftutterCanonicalThreadUrl|normalizeHistoryBoardUrlForIdentity|""" +
                """boardIdentity|resolveBoardBaseUrl|resolveBoardSlug)\(\s*(?:(?:entry|it|row|modern|history|existing|candidate)\.(?:boardUrl|canonicalUrl|originalUrl)|boardUrl)\s*\)"""
        )
        val ALLOWED: Map<String, Pair<Int, String>> = mapOf(
            "HistoryThreadUrl.kt" to (3 to "the reading itself, asked only through the row's memo"),
            "FtutterTabsSupport.kt" to (1 to "the reading itself, asked only through the row's memo"),
            "HistoryEntrySupport.kt" to (2 to "the address asked for, not a row's"),
            "AutoSaveStorageMaintenance.kt" to (1 to "the rows trimmed away, and of those only the ones without a board id"),
            "FutachaAppHistorySupport.kt" to (1 to "the row deleted, when it has no board id"),
            "HistoryRefreshArchiveSupport.kt" to (1 to "a row an archive rewrote, repaired as a refresh reads it"),
            "HistoryRefresher.kt" to (1 to "once for a row in a refresh, not at each change of the history"),
            "SiteRefreshRouter.kt" to (2 to "once for a row in a refresh, not at each change of the history"),
            "FtutterBackupImport.kt" to (1 to "the rows of a file as it is imported"),
            "ToshiakiPlatformAiTargets.kt" to (2 to "as an AI command names a thread, and the tab shown"),
            "WatchListBuilder.kt" to (1 to "a patrol's or a watch word's result, no row of the history"),
            "FutachaCatalogFeatures.kt" to (1 to "the board shown"),
            "ThreadFeedbackSupport.kt" to (1 to "the board shown"),
            "FtutterCatalogSupport.kt" to (1 to "the board shown"),
        )
    }
}
