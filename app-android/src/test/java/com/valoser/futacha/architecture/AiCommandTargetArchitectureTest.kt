package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What an AI command acts on, and how its run ends, in every mode:
 *
 * - A board comes from a board action's selector or from the board keys: no other reading of the parameters puts a board
 *   key together with a search word, a thread link or a URL (a search for "img" picked the board whose name held it), and
 *   a board is matched by part of its name only for a board action's selector (`AiBoardSelector.Loose`).
 * - Every mode's runner runs inside `runAiCommandTold { }`: the commands arrive from Compose effects and scopes with no
 *   handler, and a failure outside it closed the app (ふたばー風's saved-thread delete read its saved threads outside it).
 * - Every confirmation carries what it showed (`target =`), and the run after OK goes on only on the same target.
 * - A command's board is read only through `namedBoard`, whose answer tells "names none", "names a board" and "names
 *   one no board has" apart (`AiNamedBoard`): both of the last two were null, and a fallback to the board on screen
 *   took a mistyped or removed board for it. Nothing takes the board on screen after `orShown` has said "unknown".
 */
class AiCommandTargetArchitectureTest {
    private val boardKeys = listOf("board", "boardId", "board_id", "boardName", "board_name", "boardUrl", "board_url")
    private val otherRoles = listOf("query", "q", "url", "link")

    /** The arguments of each call of [name]`(` in [text], with nested brackets kept. */
    internal fun calls(text: String, name: String): List<Pair<Int, String>> {
        val found = mutableListOf<Pair<Int, String>>()
        // The name, a type argument or none (`runAiCommandTold<Unit>(`), then its arguments.
        val call = Regex(Regex.escape(name) + """(<[^<>()]*>)?\(""")
        var from = 0
        while (true) {
            val match = call.find(text, from) ?: break
            val at = match.range.first
            val open = match.range.last
            val close = matching(text, open, '(', ')')
            found += at to text.substring(open + 1, close)
            from = close
        }
        return found
    }

    private fun matching(text: String, open: Int, opening: Char, closing: Char): Int {
        var depth = 0
        var i = open
        while (i < text.length) {
            if (text[i] == opening) depth++
            if (text[i] == closing) { depth--; if (depth == 0) return i }
            i++
        }
        return text.length - 1
    }

    /** Whether a `parameter(…)` call reads a board key together with a word, a link or a URL. */
    internal fun mixesRoles(arguments: String): Boolean {
        val names = Regex("\"([A-Za-z_]+)\"").findAll(arguments).map { it.groupValues[1] }.toSet()
        return names.any { it in boardKeys } && names.any { it in otherRoles }
    }

    /** The ranges of the trailing blocks of every `runAiCommandTold(…) { … }` in [text]. */
    internal fun toldBlocks(text: String): List<IntRange> = calls(text, "runAiCommandTold").mapNotNull { (at, arguments) ->
        val afterArguments = text.indexOf(arguments, at) + arguments.length + 1
        val open = text.indexOf('{', afterArguments).takeIf { it >= 0 && text.substring(afterArguments, it).isBlank() }
            ?: return@mapNotNull null
        open..matching(text, open, '{', '}')
    }

    @Test fun noReadingMixesABoardWithAWordALinkOrAUrl() {
        val mixed = ProductionCode.files
            .filterNot { it.nameWithExtension == "FutachaAiCommandParameterSupport.kt" }
            .flatMap { file -> calls(file.text, "parameter").filter { (_, arguments) -> mixesRoles(arguments) }.map { file.nameWithExtension } }
        assertEquals("readings that take a word, a link or a URL for a board", emptyList<String>(), mixed)
    }

    @Test fun aBoardIsMatchedByPartOfItsNameOnlyForABoardAction() {
        val loose = ProductionCode.files.filter { it.nameWithExtension.contains("Ai") }.flatMap { file ->
            file.functions(includeNested = true, includeLocal = true)
                .filter { it.text.contains("name.lowercase().contains(") }
                .map { file.nameWithExtension to it }
        }
        assertTrue("no partial board matchers found", loose.size >= 3)
        val unguarded = loose.filterNot { (_, function) -> function.text.contains("AiBoardSelector.Loose") }
            .map { (file, function) -> "$file: ${function.name}" }
        assertEquals("partial board matching without the board action's selector", emptyList<String>(), unguarded)
    }

    @Test fun everyRunnerRunsInsideThePartThatTellsItsFailures() {
        val runners = listOf("executeFutachaAiCommand", "futaberAiPlan", "runToshiakiPlatformAiCommand")
        var found = 0
        val outside = ProductionCode.files.flatMap { file ->
            val blocks = toldBlocks(file.text)
            runners.flatMap { runner ->
                calls(file.text, runner)
                    .filterNot { (at, _) -> file.text.substring(maxOf(0, at - 5), at).endsWith("fun ") }
                    .onEach { found++ }
                    .filter { (at, _) -> blocks.none { at in it } }
                    .map { "${file.nameWithExtension}: $runner" }
            }
        }
        assertTrue("found only $found runner calls", found >= 4)
        assertEquals("runners outside runAiCommandTold", emptyList<String>(), outside)
    }

    @Test fun everyConfirmationCarriesItsTarget() {
        var found = 0
        val missing = ProductionCode.files.flatMap { file ->
            listOf("FutachaAiConfirmationRequest", "FutaberAiPlan.Confirm").flatMap { name ->
                calls(file.text, name)
                    .filterNot { (at, _) -> file.text.substring(maxOf(0, at - 12), at).contains("class ") }
                    .onEach { found++ }
                    .filterNot { (_, arguments) -> arguments.contains("target =") || arguments.contains("target = ") }
                    .map { file.nameWithExtension }
            }
        }
        assertTrue("found only $found confirmations", found >= 4)
        assertEquals("confirmations without the target they showed", emptyList<String>(), missing)
    }

    /** The rules see what they look for. */
    /**
     * Readings of board keys that look no board up: a new board's name (AddBoard), and the id the router wrote into a
     * command it hands a screen (compared with that screen's own id).
     */
    private val notALookup = setOf(""""name", "board", "title", "label"""", """"boardId", "board_id"""")

    /** The places in [text] that read a command's board other than through `namedBoard`. */
    internal fun boardReadingsOutsideTheType(text: String): List<String> {
        val found = mutableListOf<String>()
        // The selector itself, except its words: a question's wording, and a delete's picker (which refuses a name no
        // row has itself).
        Regex("""boardSelector\(\)(?!\?\.value)""").findAll(text).forEach { found += it.value }
        // The board keys read apart from the selector.
        calls(text, "parameter").map { it.second.trim() }.filter { arguments ->
            arguments !in notALookup && (arguments.contains("FUTACHA_AI_BOARD_KEYS") ||
                Regex("\"([A-Za-z_]+)\"").findAll(arguments).any { it.groupValues[1] in boardKeys })
        }.forEach { found += "parameter($it)" }
        // The board on screen taken after all, once the answer said "names one no board has".
        Regex("""\.orShown\s*\{[^{}]*\}\s*\?:(?!\s*return\b)""").findAll(text).forEach { found += it.value }
        return found
    }

    @Test fun aCommandsBoardIsReadOnlyThroughTheThreeWayAnswer() {
        val outside = ProductionCode.files
            .filterNot { it.nameWithExtension == "FutachaAiCommandParameterSupport.kt" }
            .flatMap { file -> boardReadingsOutsideTheType(file.text).map { "${file.nameWithExtension}: $it" } }
        assertEquals("board readings that cannot tell an unknown board from none", emptyList<String>(), outside)
        // Each reading the rule lets through is still there (a renamed one would leave a line that lets anything by).
        val all = ProductionCode.files.joinToString("\n") { it.text }
        for (shape in notALookup) assertTrue("no reading is $shape any more", calls(all, "parameter").any { it.second.trim() == shape })
    }

    @Test fun theRulesSeeWhatTheyLookFor() {
        assertEquals(1, boardReadingsOutsideTheType("val s = command.boardSelector()\n    ?: return x").size)
        assertEquals(0, boardReadingsOutsideTheType("pick(command.boardSelector()?.value, rows)").size)
        assertEquals(1, boardReadingsOutsideTheType("""command.parameter("board", "boardId", "board_id", "boardName", "board_name")""").size)
        assertEquals(0, boardReadingsOutsideTheType("""command.parameter("name", "board", "title", "label")""").size)
        assertEquals(1, boardReadingsOutsideTheType("named.orShown { context.currentBoard } ?: context.boards.first()").size)
        assertEquals(0, boardReadingsOutsideTheType("named.orShown { context.currentBoard } ?: return missingBoard()").size)
        assertTrue(mixesRoles(""""board", "boardId", "name", "query", "q", "url", "link""""))
        assertTrue(!mixesRoles(""""name", "board", "title", "label""""))
        val text = "val a = runAiCommandTold<Unit>(t, c, failed = { it }) { executeFutachaAiCommand(c, i) }\nexecuteFutachaAiCommand(c, j)"
        val blocks = toldBlocks(text)
        val runs = calls(text, "executeFutachaAiCommand").map { it.first }
        assertTrue(blocks.any { runs[0] in it })
        assertTrue(blocks.none { runs[1] in it })
    }
}
