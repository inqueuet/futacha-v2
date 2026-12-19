package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every mode's past-log search goes through `searchPastThreads`, whose answer tells "none found" from "some places did
 * not answer" (`ArchiveSearchAnswer`). The places' search under it, which reports the failed places to a callback, is
 * called directly only by the toshiaki searches that ask word by word and show the failed places themselves. Before,
 * futacha, futaber and ftutter called it without the callback, and a search whose places all failed showed 「該当なし」.
 *
 * A button that asks other places is shown only where the board has them (`offersOtherArchives`, or the futacha
 * sheet's search of every place, which is null there): an あいもげ board asks only its own archive.
 */
class PastThreadSearchArchitectureTest {
    private val placesSearch = Regex("""\bsearchInqueuetArchiveThreads\(""")

    @Test fun thePlacesSearchIsCalledOnlyByTheTypedSearchAndTheToshiakiWordSearches() {
        val callers = ProductionCode.files.filter { placesSearch.containsMatchIn(it.text) }.map { it.nameWithExtension }.toSet()
        assertEquals(setOf("ArchiveSearch.kt", "ToshiakiArchiveSearchDialog.kt", "ToshiakiCatalogCacheSearchDialog.kt"), callers)
        val archive = ProductionCode.files.single { it.nameWithExtension == "ArchiveSearch.kt" }.text
        assertTrue("the places' search stays internal", "internal suspend fun searchInqueuetArchiveThreads(" in archive)
        // The two toshiaki searches pass the callback that shows the failed places.
        for (name in listOf("ToshiakiArchiveSearchDialog.kt", "ToshiakiCatalogCacheSearchDialog.kt")) {
            val text = ProductionCode.files.single { it.nameWithExtension == name }.text
            placesSearch.findAll(text).forEach { call ->
                val args = text.substring(call.range.last, minOf(text.length, call.range.last + 400))
                assertTrue("$name: a call without onSourceFailure", "onSourceFailure" in args)
            }
        }
    }

    /**
     * Whether this device's history has a found thread is the merge's set (`ToshiakiArchiveRows.onDevice`), never the
     * shown status text: a thread in an archive as well is shown with the archive's status, and a choice made on the
     * text dropped it when the words of an あいもげ search changed.
     */
    @Test fun noChoiceIsMadeOnTheHistoryStatusText() {
        val onText = Regex("""(==|!=)\s*"端末履歴"|"端末履歴"\s*(==|!=)|equals\("端末履歴"\)""")
        val found = ProductionCode.files.flatMap { file ->
            file.text.lines().mapIndexedNotNull { index, line -> if (onText.containsMatchIn(line)) "${file.nameWithExtension}:${index + 1}" else null }
        }
        assertEquals(emptyList<String>(), found)
        assertTrue(onText.containsMatchIn("""fetched.filter { it.status == "端末履歴" }"""))
    }

    @Test fun aButtonAskingOtherPlacesIsShownOnlyWhereTheBoardHasThem() {
        val guards = listOf("offersOthers", "offersOtherArchives()", "searchAllSources != null")
        var buttons = 0
        for (file in ProductionCode.files) {
            val lines = file.text.lines()
            lines.forEachIndexed { index, line ->
                if ("\"他の保存先も検索\"" !in line) return@forEachIndexed
                buttons++
                val around = lines.subList(maxOf(0, index - 2), index + 1).joinToString("\n")
                assertTrue("${file.nameWithExtension}:${index + 1} shows the button without asking the board", guards.any { it in around })
            }
        }
        // futacha, futaber, ftutter and toshiaki: zero would mean the check looked at nothing.
        assertEquals(4, buttons)
    }
}
