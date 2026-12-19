package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a save of the shared compatibility store did (a body, a catalog, a tab) is a type: saved, refused as older (with
 * the revision kept), not usable, written, unchanged, gone. Before 2026-12-15 each was a Boolean the callers could drop
 * (`@IgnorableReturnValue`): a body refused as older was taken as saved and the tab got a revision no stored body had; a tab
 * closed meanwhile was told as written. These rules keep that shape from coming back:
 * - every file answering with one of the types stops the build on an unread answer (`@MustUseReturnValues`), and no
 *   answering function is marked ignorable;
 * - every answer is handled with `when` and no `else` (a new kind of answer reaches every caller).
 *
 * Whether a background work runs ([WorkRunning]: running, not running, unknown) is under the same rules, and is never
 * compared with `==` or `!=` either (CLAUDE.md, failure 15): before, unknown was a null folded into "not running"
 * (`== true`), and a retry replaced, so cancelled, a run sending its batch.
 */
class SaveOutcomeArchitectureTest {
    private val kinds = listOf(
        "ThreadSnapshotSave", "SharedThreadSnapshotSave", "CatalogSnapshotSave", "CatalogSaveAfterRead", "TabUpdate", "TabReplyCount",
        "FutachaTabBody", "FutachaThreadTabOutcome", "WorkRunning",
    )
    private val files by lazy { ProductionCode.files.map { Triple(it.nameWithExtension, it.text, blankCommentsAndStrings(it.text)) } }

    @Test fun theScopeIsTheProductionCode() {
        assertTrue("the production code is read (${files.size} files)", files.size > 500)
    }

    private val answers = Regex("""\)\s*:\s*(${kinds.joinToString("|")})\b""")
    private val declaration = Regex("""\b(fun|class|object|interface)\b""")

    /** Whether [code] declares a function answering with a save outcome (not a class extending one). */
    private fun answersWithAnOutcome(code: String): Boolean = answers.findAll(code).any { match ->
        declaration.findAll(code.substring(0, match.range.first)).lastOrNull()?.value == "fun"
    }

    @Test fun everyAnswerStopsTheBuildWhenUnread() {
        val answering = files.filter { (_, _, code) -> answersWithAnOutcome(code) }
        assertTrue("the store answers with the types", answering.any { it.first == "AndroidCompatibilityStore.kt" })
        val unmarked = answering.filter { (_, text, _) -> "MustUseReturnValues" !in text }.map { it.first }
        assertEquals("files answering with a save outcome without @MustUseReturnValues", emptyList<String>(), unmarked)
        val ignorable = Regex("""@IgnorableReturnValue[^\n]*\n(?:\s*@[^\n]*\n)*\s*(?:override\s+)?(?:internal\s+|private\s+)?suspend\s+fun[^{=]*\)\s*:\s*(${kinds.joinToString("|")})\b""")
        val found = answering.flatMap { (name, _, code) -> ignorable.findAll(code).map { "$name: ${it.value.lines().last().trim()}" }.toList() }
        assertEquals("save outcomes marked ignorable", emptyList<String>(), found)
    }

    @Test fun everyAnswerIsHandledWithoutElse() {
        val found = files.flatMap { (name, _, code) -> kinds.flatMap { kind -> whensWithElseOver(code, kind).map { "$name:$it ($kind)" } } }
        assertEquals("a when over a save outcome with an else branch", emptyList<String>(), found)
    }

    @Test fun whetherAWorkRunsIsNeverComparedAsEqual() {
        assertTrue("the policies read it", files.any { (_, _, code) -> "WorkRunning.Unknown" in code })
        val found = files.flatMap { (name, _, code) -> foldsOf(code, "WorkRunning").map { "$name:$it" } }
        assertEquals("WorkRunning compared with == or !=", emptyList<String>(), found)
    }

    /** The lines comparing a [kind] value with `==` or `!=` (folding the cases into two). */
    private fun foldsOf(code: String, kind: String): List<Int> =
        Regex("""[!=]=\s*$kind\.|\b$kind\.\w+\s*[!=]=""").findAll(code)
            .map { match -> code.substring(0, match.range.first).count { it == '\n' } + 1 }.toList()

    @Test fun theChecksFindWhatTheyLookFor() {
        assertEquals(1, foldsOf("val r = work.isRunning(n) == WorkRunning.Running\n", "WorkRunning").size)
        assertEquals(1, foldsOf("if (WorkRunning.NotRunning != r) x()\n", "WorkRunning").size)
        assertEquals(0, foldsOf("when (r) { WorkRunning.Running, WorkRunning.Unknown -> 1\n WorkRunning.NotRunning -> 2 }\n", "WorkRunning").size)
        val withElse = "val x = when (c) {\n TabUpdate.Written -> 1\n else -> 2\n}\n"
        val withElseIs = "val x = when (c) {\n is ThreadSnapshotSave.Saved -> 1\n else -> 2\n}\n"
        val without = "val x = when (c) {\n TabUpdate.Written -> 1\n TabUpdate.Unchanged, TabUpdate.Gone -> when (y) { else -> 3 }\n}\n"
        assertEquals(1, whensWithElseOver(withElse, "TabUpdate").size)
        assertEquals(1, whensWithElseOver(withElseIs, "ThreadSnapshotSave").size)
        assertEquals(0, whensWithElseOver(without, "TabUpdate").size)
        assertTrue(answersWithAnOutcome("suspend fun f(): TabUpdate ="))
        assertTrue(!answersWithAnOutcome("data class Saved(val revision: Long) : ThreadSnapshotSave"))
        val ignorable = "@IgnorableReturnValue // x\n    override suspend fun saveThreadSnapshot(s: S): ThreadSnapshotSave = y"
        assertTrue(Regex("""@IgnorableReturnValue[^\n]*\n(?:\s*@[^\n]*\n)*\s*(?:override\s+)?(?:internal\s+|private\s+)?suspend\s+fun[^{=]*\)\s*:\s*(${kinds.joinToString("|")})\b""").containsMatchIn(ignorable))
    }

    /** The line of each `when` whose own branches start with [kind] (`Kind.` or `is Kind.`) and that has an own `else`. */
    private fun whensWithElseOver(code: String, kind: String): List<Int> {
        val found = mutableListOf<Int>()
        val branch = Regex("""(^|\n|,)\s*(is\s+)?$kind\.""")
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
            if (branch.containsMatchIn(branches) && Regex("""(^|\n)\s*else\s*->""").containsMatchIn(branches)) {
                found += code.substring(0, start.range.first).count { it == '\n' } + 1
            }
        }
        return found
    }
}
