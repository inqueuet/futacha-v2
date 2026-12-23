package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ふたったー風's writes of the shared tabs run one at a time on its one queue (`ftutterTabWrites`): each reads the tabs
 * and writes them again, so two run side by side lose one. The tab writer's every change, and an import's tabs, take
 * their turn on it, and no other file of the mode's screens writes the tabs.
 */
class FtutterTabWritesArchitectureTest {
    private val tabWrite = Regex("""\.(openSharedTab|closeTabs|replaceTabViews|updateTabIfPresent|popClosedTabBatch|addTabsIfAbsent)\s*\(""")
    private val home = "FtutterSharedTabs"

    @Test fun everyTabWriteOfTheModesScreensIsInTheQueuedFile() {
        val outside = ProductionCode.files.filter { "/ui/ftutter/" in it.path && it.extension == "kt" && it.name != home }
            .filter { tabWrite.containsMatchIn(blankCommentsAndStrings(it.text)) }.map { it.name }
        assertEquals(emptyList<String>(), outside)
    }

    @Test fun everyChangeOfTheTabWriterTakesItsTurn() {
        val file = ProductionCode.files.single { "/ui/ftutter/" in it.path && it.name == home }
        val unqueued = unqueued(blankCommentsAndStrings(file.text))
        assertEquals(emptyList<String>(), unqueued)
    }

    @Test fun theRuleFindsAChangeOutsideTheQueue() {
        val earlier = """
            internal class FtutterStoreTabWriter() : FtutterTabWriter {
                override suspend fun open(url: String, seed: FtutterTabSeed?) = ftutterTabWrites.inTurn { openInTurn(url, seed) }
                override suspend fun close(urls: List<String>) {
                    store.closeTabs(urls)
                }
            }
            internal suspend fun ftutterImportTabs(store: ClassicStore?): Int {
                return 0
            }
        """.trimIndent()
        assertEquals(listOf("close", "ftutterImportTabs"), unqueued(earlier))
    }

    /** The writer's changes and the import not written as `= ftutterTabWrites.inTurn { … }`. */
    private fun unqueued(code: String): List<String> {
        val changes = Regex("""override\s+suspend\s+fun\s+(\w+)\s*\(""").findAll(code).map { it.groupValues[1] to it.range.first }.toList() +
            Regex("""internal\s+suspend\s+fun\s+(ftutterImportTabs)\s*\(""").findAll(code).map { it.groupValues[1] to it.range.first }
        assertTrue("no tab change found: the rule checks nothing", changes.isNotEmpty())
        return changes.filterNot { (_, at) ->
            val close = matchingParen(code, code.indexOf('(', at))
            Regex("""^\s*(?::\s*[\w<>?, .]+)?\s*=\s*ftutterTabWrites\.inTurn\s*\{""").containsMatchIn(code.substring(close + 1))
        }.map { it.first }
    }

    private fun matchingParen(code: String, open: Int): Int {
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) { '(' -> depth++; ')' -> if (--depth == 0) return i }
        }
        return code.length - 1
    }
}
