package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The history has one owner (`AppStateHistoryOperations`, with the rows it reads and writes in
 * `AppStateHistoryCoordinator`): every change of the rows and of the deletions kept beside them goes through its one
 * queue, and says what it did as a `HistoryChange` (written, unchanged, unreadable, refused).
 *
 * Before 2026-12-15 three locks covered three parts of a change, the cache was replaced while a change was prepared,
 * and the store wrapped the changes in a helper that told any return as done: a history that could not be read was told
 * as a deletion done, and what one change could not write reached the disk through the next. These rules keep that
 * shape from coming back:
 * - only the owner writes the rows and the kept deletions;
 * - a `HistoryChange` is never dropped (the files that answer with one are marked `@MustUseReturnValues`, so the build
 *   stops on an unread one) and is handled with `when` and no `else` (a new kind of answer reaches every caller);
 * - the store never wraps a change in the helper that tells a return as done.
 */
class HistoryOwnerArchitectureTest {
    private val files by lazy { ProductionCode.files.map { it.nameWithExtension to blankCommentsAndStrings(it.text) } }

    @Test fun theScopeIsTheProductionCode() {
        assertTrue("the production code is read (${files.size} files)", files.size > 500)
    }

    @Test fun onlyTheOwnerWritesTheRowsAndTheKeptDeletions() {
        val writes = listOf(
            // The rows: the owner's coordinator, and the routed store that hands the write to the store it routes to.
            Regex("""\.persistHistorySnapshot\(""") to setOf("AppStateHistoryCoordinatorSupport.kt", "RoutedHistoryStore.kt"),
            // The kept deletions: what is kept is chosen and written by the owner only.
            Regex("""(?<!fun )\bselectPersistedHistoryTombstones\(""") to setOf("AppStateHistoryOperationsSupport.kt"),
        )
        val found = writes.flatMap { (call, owners) ->
            files.filter { (name, code) -> name !in owners && call.containsMatchIn(code) }
                .map { (name, _) -> "$name: ${call.pattern}" }
        }
        assertEquals("history writes outside its owner", emptyList<String>(), found)
    }

    @Test fun everyFileAnsweringWithAHistoryChangeStopsTheBuildOnAnUnreadOne() {
        val answers = Regex("""\)\s*:\s*HistoryChange<""")
        val unmarked = ProductionCode.files
            .filter { answers.containsMatchIn(blankCommentsAndStrings(it.text)) && "MustUseReturnValues" !in it.text }
            .map { it.nameWithExtension }
        assertEquals("files answering with a HistoryChange without @MustUseReturnValues", emptyList<String>(), unmarked)
        assertTrue("the owner answers with HistoryChange", files.any { (name, code) ->
            name == "AppStateHistoryOperationsSupport.kt" && answers.containsMatchIn(code)
        })
    }

    @Test fun aHistoryChangeIsHandledWithoutElse() {
        val found = files.flatMap { (name, code) -> whensWithElseOver(code, "HistoryChange.").map { "$name:$it" } }
        assertEquals("a when over HistoryChange with an else branch", emptyList<String>(), found)
    }

    /** A call of the helper (its arguments may hold lambdas) whose block calls the owner. */
    private val wrappedChange = Regex("""runReportedMutation\((?:[^{}()]|\{[^{}]*\}|\([^()]*\))*\)\s*\{[^}]*\bhistoryOperations\.""")

    @Test fun theStoreNeverTellsAChangeDoneBecauseItReturned() {
        val wrapped = wrappedChange
        val found = files.filter { (_, code) -> wrapped.containsMatchIn(code) }.map { it.first }
        assertEquals("history changes told done because they returned", emptyList<String>(), found)
    }

    @Test fun theChecksFindWhatTheyLookFor() {
        val withElse = "val x = when (c) {\n is HistoryChange.Committed -> 1\n else -> 2\n}\n"
        val without = "val x = when (c) {\n is HistoryChange.Committed -> 1\n is HistoryChange.Refused -> when (y) { else -> 3 }\n}\n"
        assertEquals(1, whensWithElseOver(withElse, "HistoryChange.").size)
        assertEquals(0, whensWithElseOver(without, "HistoryChange.").size)
        assertTrue(wrappedChange.containsMatchIn("runReportedMutation(\"x\", { \"m\" }) {\n    historyOperations.clearHistory()\n}"))
    }

    /** The line of each `when` whose own branches test [kind] and that has an `else` branch of its own. */
    private fun whensWithElseOver(code: String, kind: String): List<Int> {
        val found = mutableListOf<Int>()
        Regex("""\bwhen\b[^{\n]*\{""").findAll(code).forEach { start ->
            var depth = 0
            var i = start.range.last
            val own = StringBuilder()
            while (i < code.length) {
                val c = code[i]
                if (c == '{') depth++
                if (c == '}') { depth--; if (depth == 0) break }
                if (depth == 1) own.append(c)
                i++
            }
            val branches = own.toString()
            if ("is $kind" in branches && Regex("""(^|\n)\s*else\s*->""").containsMatchIn(branches)) {
                found += code.substring(0, start.range.first).count { it == '\n' } + 1
            }
        }
        return found
    }
}
