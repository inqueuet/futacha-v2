package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A deletion of history rows answers what it did as a type (`HistoryDeletion`: done, not written, saved copies left) that
 * every caller must read, and says each case with no `else`. It took a callback for the saved copies' failures that
 * callers could leave out (the default did nothing), and it answered nothing when the history could not be written: the
 * AI said "削除しました" either way, and a saved copy a recovery brings back was left without a word.
 */
class HistoryDeletionArchitectureTest {
    @Test fun aHistoryDeletionAnswersAMustUseType() {
        val file = ProductionCode.files.single { it.nameWithExtension == "HistoryDeletion.kt" }
        assertTrue("the answers must be used", file.text.trimStart().startsWith("@file:MustUseReturnValues"))
        val code = blankCommentsAndStrings(file.text)
        for (name in listOf("dismissHistoryEntry", "dismissHistoryEntries", "clearHistory")) {
            assertTrue("$name answers a HistoryDeletion",
                Regex("""\bfun\s+$name\s*\((?:[^()]|\([^()]*\))*\)\s*:\s*HistoryDeletion\b""").containsMatchIn(code))
        }
    }

    @Test fun noDeletionTakesACallbackForItsFailures() {
        val users = ProductionCode.files.filter { "onAutoSavedThreadDeleteFailure" in blankCommentsAndStrings(it.text) }
        assertEquals("a failure told only to a callback a caller may leave out", emptyList<String>(), users.map { it.name })
    }

    @Test fun everyAnswerIsSaidCaseByCase() {
        val found = ProductionCode.files.flatMap { file -> elseBranchesOverAHistoryDeletion(blankCommentsAndStrings(file.text)).map { "${file.name}: $it" } }
        assertEquals("a `when` over a HistoryDeletion with an `else`", emptyList<String>(), found)
        val whens = ProductionCode.files.sumOf { file -> whenBlocksOverAHistoryDeletion(blankCommentsAndStrings(file.text)).size }
        assertTrue("the `when`s over a HistoryDeletion are seen (was $whens)", whens >= 6)
    }

    @Test fun theCheckFindsAnElse() {
        val code = """
            fun a() {
                when (deleted) {
                    HistoryDeletion.Done -> Unit
                    else -> tell()
                }
            }
        """.trimIndent()
        assertEquals(1, elseBranchesOverAHistoryDeletion(code).size)
    }

    private fun whenBlocksOverAHistoryDeletion(code: String): List<String> =
        Regex("""\bwhen\s*\(""").findAll(code).mapNotNull { match ->
            val open = code.indexOf('{', match.range.last)
            if (open < 0) return@mapNotNull null
            var depth = 0
            var end = open
            while (end < code.length) {
                when (code[end]) { '{' -> depth++; '}' -> depth-- }
                if (depth == 0) break
                end++
            }
            code.substring(open, minOf(end + 1, code.length)).takeIf { Regex("""^\s*\{\s*(is\s+)?(\w+\.)*HistoryDeletion\.""").containsMatchIn(it) }
        }.toList()

    private fun elseBranchesOverAHistoryDeletion(code: String): List<String> =
        whenBlocksOverAHistoryDeletion(code).filter { Regex("""\n\s*else\s*->""").containsMatchIn(it) }.map { it.lineSequence().take(3).joinToString(" ").trim() }
}
