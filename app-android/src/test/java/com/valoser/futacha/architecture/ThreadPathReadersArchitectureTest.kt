package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Which board and thread a Futaba address names is read in one place (`futabaPathOf` in `site/CompatibilityUrl.kt`),
 * so a thread's board reads back as that board and every accepted address has a key. A reader of its own, a regular
 * expression over `res/`, took `b/res/2.htm/res/3.htm` as a thread whose board no board reader took.
 *
 * The readers written before that rule are listed here, file by file with their count, as candidates to move onto the
 * one reader (none of them makes a key; see the record of the change). The rule: no new file and no more readers in a
 * listed one; a listed file that no longer has them fails too, so the list only shrinks.
 */
class ThreadPathReadersArchitectureTest {
    private val earlier = mapOf(
        "AiThreadUrlBoard.kt" to 1,
        "ArchiveReportProtocol.kt" to 1, "ArchiveSearch.kt" to 1, "BoardUtils.kt" to 1, "CatalogHtmlParserCore.kt" to 1,
        "FtutterCatalogSupport.kt" to 1, "FtutterThreadUrls.kt" to 1, "FutaberMhtThread.kt" to 1,
        "FutachaAiCommandCoalescingSupport.kt" to 1, "FutachaAppBoardUrlSupport.kt" to 1,
        "FutachaAppNavigationResolutionSupport.kt" to 1, "FutachaSharedBoardRepository.kt" to 1, "HttpBoardApiSupport.kt" to 1,
        "InAppThreadLinks.kt" to 1, "MainActivity.kt" to 1, "ThirdPartyArchiveSearch.kt" to 1, "ThreadHtmlParserCore.kt" to 1,
        "ThreadLoadSupport.kt" to 1, "ToshiakiCacheServer.kt" to 1, "ToshiakiCatalogCacheSearchDialog.kt" to 1,
        "ToshiakiThreadFetch.kt" to 1,
    )

    /** `Regex("…res/…")` and `"…res/…".toRegex(…)`. */
    private val reader = Regex("""Regex\([^\n]*res/|res/[^\n]*\.toRegex\(""")

    /** Comments out, string literals kept (the paths are literals). */
    private fun blankComments(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").replace(Regex("""(?m)(^|\s)//[^\n]*"""), "$1")

    private fun count(text: String) = reader.findAll(blankComments(text)).count()

    @Test
    fun noNewReaderOfAThreadPath() {
        val now = ProductionCode.files.groupBy { it.nameWithExtension }
            .mapValues { (_, files) -> files.sumOf { count(it.text) } }.filterValues { it > 0 }
        assertEquals(earlier, now)
    }

    /**
     * A thread's board cut from its address by hand (everything before `res/`): it misses an あいもげ thread (`thread/UUID`)
     * and cuts a board whose name ends in "res" short. The board comes from the shared readers (`threadBoardUrlOf`). The
     * cuts written before are listed, as candidates for it (the frozen modes keep theirs); the list only shrinks.
     */
    private val earlierCuts = mapOf(
        "AiThreadUrlBoard.kt" to 1, "FtutterBoardUrls.kt" to 1, "FtutterBoards.kt" to 1, "FtutterNgSupport.kt" to 1,
        "FutaberMhtSupport.kt" to 1, "FutachaAiCommandRouter.kt" to 1, "SharedKeys.kt" to 1,
        // Only a key to remember by: the board itself is read by the shared reader from it.
        "BoardOfRow.kt" to 1,
    )

    private val cut = Regex("""substringBefore(Last)?\("/?res/"""")

    private fun cuts(text: String) = cut.findAll(blankComments(text)).count()

    @Test
    fun noNewBoardCutAtRes() {
        val now = ProductionCode.files.groupBy { it.nameWithExtension }
            .mapValues { (_, files) -> files.sumOf { cuts(it.text) } }.filterValues { it > 0 }
        assertEquals(earlierCuts, now)
    }

    @Test
    fun theRuleFindsACut() {
        assertEquals(1, cuts("""val boardUrl = url.substringBefore("res/", missingDelimiterValue = "")"""))
        assertEquals(1, cuts("""?: threadUrl.substringBefore("/res/")"""))
        assertEquals(1, cuts("""url.substringBeforeLast("/res/")"""))
        assertEquals(0, cuts("// url.substringBefore(\"/res/\") in a comment"))
    }

    @Test
    fun theRuleFindsAReader() {
        assertEquals(1, count("""private val threadPathRegex = Regex("^/(.+?)/res/([0-9]+)\\.htm/?$")"""))
        assertEquals(1, count("private val id = Regex(\"\"\"/res/(\\p{Nd}+)\\.html?\"\"\", RegexOption.IGNORE_CASE)"))
        assertEquals(1, count("private val id = \"\"\"res/(\\p{Nd}+)\\.html?\"\"\".toRegex(RegexOption.IGNORE_CASE)"))
        assertEquals(0, count("// Regex(\"/res/\") in a comment"))
        assertEquals(0, count("val url = \"\${board}res/\$no.htm\""))
    }
}
