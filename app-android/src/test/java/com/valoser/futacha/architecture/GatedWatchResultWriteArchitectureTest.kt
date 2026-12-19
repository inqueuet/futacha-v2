package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Background work writes the watch results (the patrol's and the watch-word matches, [recordAll]) only inside its mode's
 * commit gate (`commitGate { }` or `runIfGenerationCurrent(…) { }`, CLAUDE.md, asynchronous 3): a generation checked
 * before the write lets a run whose mode was switched while the store opened, or while the write waited, write all the
 * same. The screens record from their own mode's screen (closed by a switch) and are not background work.
 */
class GatedWatchResultWriteArchitectureTest {
    private val files by lazy {
        ProductionCode.files.map { Triple(it.path, it.nameWithExtension, blankCommentsAndStrings(it.text)) }
    }

    @Test fun backgroundWritesOfWatchResultsRunInsideACommitGate() {
        val background = files.filter { (path, name, _) -> "/ui/" !in path && name != "ClassicWatcherRepository.kt" }
        val calls = background.flatMap { (_, name, code) -> recordCalls(code).map { name to it } }
        assertTrue("the background writers are seen", calls.map { it.first }.containsAll(listOf("HistoryRefreshWorker.kt", "ClassicBackgroundRefresher.kt")))
        val ungated = calls.filterNot { (_, call) -> call.gated }.map { (name, call) -> "$name:${call.line}" }
        assertEquals("watch results written outside a commit gate", emptyList<String>(), ungated)
    }

    @Test fun theCheckFindsWhatItLooksFor() {
        val gated = "suspend fun f() {\n if (commitGate { newUrls = watcher.recordAll(matches) }) x()\n}\n"
        val gatedRun = "suspend fun f() {\n val w = commitGate {\n val _ = watchWordMatches(s).recordAll(kept)\n }\n}\n"
        val checkedBefore = "suspend fun f() {\n if (!isCurrent()) return\n repo.recordAll(kept)\n}\n"
        assertEquals(listOf(true), recordCalls(gated).map { it.gated })
        assertEquals(listOf(true), recordCalls(gatedRun).map { it.gated })
        assertEquals(listOf(false), recordCalls(checkedBefore).map { it.gated })
    }

    private data class Call(val line: Int, val gated: Boolean)

    /** Each `.recordAll(` call, and whether the innermost block around it is the lambda of a commit gate. */
    private fun recordCalls(code: String): List<Call> = Regex("""\.recordAll\(""").findAll(code).map { match ->
        var depth = 0
        var opener = -1
        for (i in match.range.first - 1 downTo 0) {
            when (code[i]) {
                '}' -> depth++
                '{' -> if (depth == 0) { opener = i; break } else depth--
            }
        }
        val before = if (opener < 0) "" else code.substring(maxOf(0, opener - 80), opener)
        val gated = Regex("""(commitGate|runIfGenerationCurrent\([^()]*\))\s*$""").containsMatchIn(before)
        Call(code.substring(0, match.range.first).count { it == '\n' } + 1, gated)
    }.toList()
}
