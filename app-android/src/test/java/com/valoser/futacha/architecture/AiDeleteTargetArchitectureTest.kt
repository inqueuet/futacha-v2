package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every mode's AI delete (a history row, a saved thread, a board) takes its target from the one shared part,
 * AiDeleteTarget, through the mode's `…ToDelete(` picker. Each mode used to pick in its own way: the confirmation showed
 * the command's values while the run filled in the thread on screen, dropped a board it could not find, or never read
 * the thread URL, so another thread than the one confirmed was deleted.
 *
 * A branch on one of those actions in any production file must call a `…ToDelete(` picker, and every picker must be
 * built on the shared part (pickAiDeleteTarget or pickAiBoardToDelete). Lists of actions (`A, B ->`) and the shared
 * wording (FutachaAiCommandReception: why a command is asked first) say nothing about a target and are not branches
 * that delete.
 */
class AiDeleteTargetArchitectureTest {
    private val deleteBranch = Regex("""^(\s*)FutachaAiAction\.(DeleteHistoryEntry|DeleteSavedThread|DeleteBoard)\s*->""")
    private val picker = Regex("""\b\w+ToDelete\(""")
    private val pickerDeclaration = Regex("""\bfun\s+(?:<[^>]*>\s*)?(\w+ToDelete)\s*\(""")

    /** Files whose branches on these actions only word a question, never pick or delete. */
    // FutachaAiConfirmTarget.kt names each delete only to say its confirmation's target is the picker's own row.
    private val wordingOnly = setOf("FutachaAiCommandReception.kt", "FutachaAiConfirmTarget.kt")

    private fun withoutComments(text: String) = text.lines().joinToString("\n") { it.substringBefore("//") }

    /** The branches on a delete action in [text], as (line number, body). */
    private fun deleteBranches(text: String): List<Pair<Int, String>> {
        val lines = withoutComments(text).lines()
        return lines.indices.mapNotNull { at ->
            val match = deleteBranch.find(lines[at]) ?: return@mapNotNull null
            val indent = match.groupValues[1].length
            // The branch: its own line, and the lines after it indented deeper.
            val body = buildList {
                add(lines[at])
                for (next in lines.drop(at + 1)) {
                    if (next.isNotBlank() && next.length - next.trimStart().length <= indent) break
                    add(next)
                }
            }.joinToString("\n")
            at + 1 to body
        }
    }

    /** The branches on a delete action in [text] that take no picker: as `line: first line`. */
    private fun branchesWithoutPicker(text: String): List<String> = deleteBranches(text)
        .filterNot { (_, body) -> picker.containsMatchIn(body) }
        .map { (line, body) -> "$line: ${body.lineSequence().first().trim()}" }

    @Test fun everyDeleteBranchTakesItsTargetFromThePicker() {
        val found = ProductionCode.files.filter { it.nameWithExtension !in wordingOnly }.flatMap { file ->
            branchesWithoutPicker(file.text).map { "${file.nameWithExtension}:$it" }
        }
        assertEquals(emptyList<String>(), found)
    }

    @Test fun everyPickerIsBuiltOnTheSharedPart() {
        // The pickers the delete branches call (another function may end in "ToDelete" and pick nothing for the AI).
        val called = ProductionCode.files.flatMap { file ->
            deleteBranches(file.text).flatMap { (_, body) -> picker.findAll(body).map { it.value.removeSuffix("(") }.toList() }
        }.toSet()
        val pickers = ProductionCode.files.flatMap { file ->
            val text = withoutComments(file.text)
            pickerDeclaration.findAll(text).map { declaration ->
                val body = text.substring(declaration.range.last).let { rest ->
                    // Up to the next top-level declaration.
                    rest.substring(0, Regex("""\n(?:internal |private |public )?(?:fun|val|class|object|data|sealed) """).find(rest)?.range?.first ?: rest.length)
                }
                declaration.groupValues[1] to (body.contains("pickAiDeleteTarget(") || body.contains("pickAiBoardToDelete("))
            }.filter { (name, _) -> name in called && !name.startsWith("pickAi") }.toList()
        }
        assertTrue("no picker found: the rule reads nothing", pickers.size >= 8)
        assertEquals("a picker the branches call is declared nowhere", emptySet<String>(),
            called.filterNot { it.startsWith("pickAi") }.toSet() - pickers.map { it.first }.toSet())
        assertEquals(emptyList<String>(), pickers.filterNot { it.second }.map { it.first })
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            when (command.action) {
                FutachaAiAction.DeleteHistoryEntry -> {
                    when (val target = resolveHistoryEntryForDeletion(command, inputs)) {
                        is Found -> dismissHistoryEntry(target.entry)
                    }
                }
                FutachaAiAction.DeleteBoard -> {
                    val board = resolveAiBoard(command, inputs) ?: return missing()
                }
                FutachaAiAction.DeleteSavedThread -> when (val found = futachaSavedThreadToDelete(command, inputs, rows)) {
                    is Found -> delete(found.row)
                }
            }
        """
        assertEquals(listOf(3, 8), branchesWithoutPicker(earlier).map { it.substringBefore(':').toInt() })
    }
}
