package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a mode remembers of its closed tabs follows what was stored. An edit of a mode's old row answers whether the row
 * holds it (never `Unit`), and the list of closed tabs changes only after that answer: not inside the change (which runs
 * before the write) and never taken out first. Before, a failed write lost the tab from both the row and the undo.
 */
class ClosedTabUndoArchitectureTest {
    private val writers get() = ProductionCode.files.filter { Regex("""\blegacyClosed\b""").containsMatchIn(blankCommentsAndStrings(it.text)) && "editRow" in it.text }

    @Test fun everyEditOfAnOldRowAnswers() {
        assertEquals("ふたったー風's and ふたばー風's", 2, writers.size)
        assertEquals(emptyList<String>(), writers.filter { unanswered.containsMatchIn(blankCommentsAndStrings(it.text)) }.map { it.name })
        assertTrue(unanswered.containsMatchIn("private val editRow: (String, (List<String>) -> List<String>) -> Unit,"))
    }

    @Test fun theClosedTabsChangeOnlyAfterTheAnswer() {
        assertEquals(emptyList<String>(), writers.flatMap { file -> early(blankCommentsAndStrings(file.text)).map { "${file.name}: $it" } })
    }

    @Test fun theRuleFindsTheEarlierForms() {
        assertEquals(1, early("""
            private fun restoreLegacy(): Tab? {
                val closed = legacyClosed.removeLastOrNull() ?: return null
                editRow { row -> row + closed.key }
            }
        """).size)
        assertEquals(1, early("""
            private suspend fun close(rest: Set<String>) {
                val closed = rowHolds(TABS) { row ->
                    row.forEach { url -> legacyClosed.addLast(url) }
                    row - rest
                }
            }
        """).size)
        assertEquals(1, early("""
            private suspend fun close(rest: Set<String>) {
                legacyClosed.addLast(rest)
                if (!editRow { row -> row - rest }) return
            }
        """).size)
    }

    private val unanswered = Regex("""editRow:[^\n]*->\s*Unit\s*,""")
    private val change = Regex("""legacyClosed\.(add\w*|remove\w*|clear)\(""")
    private val edit = Regex("""\b(editRow|rowHolds)\b\s*(\([^)]*\))?\s*\{""")

    /** The changes of the closed tabs that stand inside an edit's change, or before the first edit of their function. */
    private fun early(code: String): List<String> = Regex("""\bfun\s""").split(code).flatMap { function ->
        val edits = edit.findAll(function).map { it.range.first to closing(function, it.range.last) }.toList()
        change.findAll(function).filter { found ->
            val at = found.range.first
            edits.none { it.second < at } || edits.any { at in it.first..it.second }
        }.map { found -> function.lineSequence().first().trim() + " " + found.value }.toList()
    }

    private fun closing(code: String, open: Int): Int {
        var depth = 0
        for (i in open until code.length) when (code[i]) { '{' -> depth++; '}' -> if (--depth == 0) return i }
        return code.length
    }
}
