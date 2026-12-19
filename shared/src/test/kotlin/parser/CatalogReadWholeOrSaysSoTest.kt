package com.valoser.futacha.shared.parser

import com.valoser.futacha.shared.model.CatalogPageContent
import com.valoser.futacha.shared.repo.attachCatalogDiagnostics
import com.valoser.futacha.shared.repo.catalogThreadIdsInTable
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A catalog read either has every thread its table links to, or says it was read in part: a thread missing without a warning
 * was taken as gone (its hidden record was removed). Every way of writing a cell, at the start, the middle and the end of the
 * table, with and without its close tag, goes through the parser and the independent check together, as the board's
 * repository uses them.
 */
class CatalogReadWholeOrSaysSoTest {
    private val cellForms: List<Pair<String, (String) -> String>> = listOf(
        "plain" to { id -> "<a href='res/$id.htm'><img src='/b/cat/${id}s.jpg'></a><br><small>t$id</small><font size=2>1</font>" },
        "in bold" to { id -> "<b><a href='res/$id.htm'>t$id</a></b>" },
        "after text" to { id -> "new! <a href=\"res/$id.htm\">t$id</a>" },
        "spaces around =" to { id -> "<a href = 'res/$id.htm'>t$id</a>" },
        "not quoted" to { id -> "<a href=res/$id.htm>t$id</a>" },
        "two links to one thread" to { id -> "<a href='res/$id.htm'><img src='/b/cat/${id}s.jpg'></a><a href='res/$id.htm'>t$id</a>" },
    )

    private fun table(cells: List<String>, closeTags: Boolean): String = buildString {
        append("<html><body><a href='futaba.php?mode=cat'>cat</a><table border=1 id='cattable'><tr>")
        cells.forEach { append("<td>").append(it).append(if (closeTags) "</td>" else "") }
        append("</tr></table></body></html>")
    }

    private fun read(html: String): CatalogPageContent = runBlocking {
        attachCatalogDiagnostics(html, CatalogHtmlParserCore.parseCatalogPage(html, "https://may.2chan.net/b/"), fileSystem = null)
    }

    @Test
    fun everyCellFormAtEveryPlaceIsReadOrTheReadSaysItWasNot() {
        var cases = 0
        for ((form, cell) in cellForms) for (place in 0..2) for (closeTags in listOf(true, false)) {
            val ids = listOf("100", "101", "102")
            val cells = ids.mapIndexed { index, id -> if (index == place) cell(id) else cellForms[0].second(id) }
            val html = table(cells, closeTags)
            val page = read(html)
            val case = "$form at $place, close tags $closeTags"
            assertEquals(ids.toSet(), catalogThreadIdsInTable(html), case)
            // Every form here is one HTML allows, so all of them are read whole.
            assertEquals(ids, page.items.map { it.id }, case)
            assertTrue(!page.parseWarning.isTruncated, case)
            cases++
        }
        assertEquals(cellForms.size * 3 * 2, cases)
    }

    /** What the parser still cannot read (two threads in one cell) is said, by the parser and by the check. */
    @Test
    fun aCellNamingTwoThreadsIsSaidToBeReadInPart() {
        val html = table(listOf("<a href='res/1.htm'>a</a>", "<a href='res/2.htm'>b</a><a href='res/3.htm'>c</a>"), closeTags = true)
        val page = read(html)
        assertEquals(listOf("1", "2"), page.items.map { it.id })
        assertTrue(page.parseWarning.isTruncated)
        assertEquals(setOf("1", "2", "3"), catalogThreadIdsInTable(html))
        // Each says it alone: the parser is also read without the check.
        assertTrue(runBlocking { CatalogHtmlParserCore.parseCatalogPage(html, "https://may.2chan.net/b/") }.parseWarning.isTruncated, "the parser")
    }

    /** The check finds a thread the parser missed wherever its link sits (it used to count only a link right after <td>). */
    @Test
    fun theCheckFindsAMissedThreadWhereverItsLinkSits() = runBlocking {
        val html = table(listOf("<a href='res/1.htm'>a</a>", "<b><a href='res/2.htm'>b</a></b>"), closeTags = true)
        val parsedOnlyFirst = CatalogPageContent(items = read(html).items.take(1))
        assertTrue(attachCatalogDiagnostics(html, parsedOnlyFirst, fileSystem = null).parseWarning.isTruncated)
        // A thread read twice does not hide one that was not read.
        val twiceTheFirst = CatalogPageContent(items = parsedOnlyFirst.items + parsedOnlyFirst.items)
        assertTrue(attachCatalogDiagnostics(html, twiceTheFirst, fileSystem = null).parseWarning.isTruncated)
    }
}
