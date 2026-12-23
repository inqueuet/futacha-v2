package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ふたばー風's write screen is left only through futaberLeaveWriteScreen, which closes it once its text is in the drafts.
 * Before, 閉じる and the board list saved without waiting and closed whatever the answer (a refused save lost the text),
 * and a thread or catalog opened from a link or an AI command opened behind the write screen.
 *
 * - The screen is closed (`postTarget = null`) only by the leave function, after a send ([closesAfterASend]), and when its
 *   board is gone ([closesWhenItsBoardIsGone]).
 * - The ways that open something else over it go through the leave: a thread, a catalog, another post's screen.
 */
class FutaberWriteScreenLeaveArchitectureTest {
    private val futaberFiles by lazy {
        ProductionCode.files.filter { it.path.replace('\\', '/').contains("/kotlin/ui/futaber/") }
    }

    private val closesAfterASend = Regex("""onSent = \{""")
    private val closesWhenItsBoardIsGone = "boards.none { it.id == target.boardId }) postTarget = null"

    @Test fun theWriteScreenClosesOnlyThroughTheLeaveAfterASendOrWhenItsBoardIsGone() {
        val closes = futaberFiles.flatMap { file ->
            val lines = file.text.lines()
            lines.withIndex().filter { it.value.contains(Regex("""\bpostTarget = null\b""")) }.map { (i, line) ->
                val before = lines.subList(maxOf(0, i - 12), i).joinToString("\n")
                val why = when {
                    file.nameWithExtension == "FutaberAppSupport.kt" &&
                        file.text.substring(0, file.text.indexOf(line.trim())).contains("internal fun futaberLeaveWriteScreen(") -> "leave"
                    line.contains(closesWhenItsBoardIsGone) -> "board gone"
                    closesAfterASend.containsMatchIn(before) -> "sent"
                    else -> null
                }
                "${file.nameWithExtension}:${i + 1}" to why
            }
        }
        assertTrue("found only ${closes.size} closes", closes.size >= 3)
        assertEquals("closes that do not wait for the draft", emptyList<String>(), closes.filter { it.second == null }.map { it.first })
        assertEquals(setOf("leave", "board gone", "sent"), closes.mapNotNull { it.second }.toSet())
    }

    @Test fun whatOpensOverTheWriteScreenLeavesItFirst() {
        val app = futaberFiles.single { it.nameWithExtension == "FutaberApp.kt" }.text
        for (open in listOf("if (left == FutaberLeave.Left) openRefNow(", "if (left == FutaberLeave.Left) openNow() else answer(", "return@open leaveWriteScreenAnswered {")) {
            assertTrue("FutaberApp.kt does not $open", app.contains(open))
        }
        val layout = futaberFiles.single { it.nameWithExtension == "FutaberAppLayout.kt" }.text
        assertTrue("the board list leaves the write screen first", layout.contains("leaveWriteScreen {\n                        mixId = null"))
        assertTrue("閉じる leaves through the leave", layout.contains("onClose = { leaveWriteScreen {} }"))
        assertTrue("a save that does not wait is still asked from the layout", !layout.contains("saveDraftNow("))
        // One leave at a time: every way out goes through the holder that joins the ways asked while one waits.
        val calls = futaberFiles.flatMap { f -> Regex("""futaberLeaveWriteScreen\(""").findAll(f.text).map { f.nameWithExtension } }
        assertEquals("callers of the bare leave (only the holder may)", listOf("FutaberAppSupport.kt", "FutaberAppSupport.kt"), calls)
    }

    /**
     * An AI command's move (a board, a thread, a draft) waits for its answer through `moved { }`: what follows it (a
     * forwarded command, a refresh, the done message) comes only once it moved. Before, the done message and the
     * forwarded command went at once, while the write screen was still saving (and stayed when the save failed).
     */
    @Test fun anAiCommandsMoveIsAnsweredBeforeWhatFollowsIt() {
        val host = futaberFiles.single { it.nameWithExtension == "FutaberAiHost.kt" }.text
        val lines = host.lines()
        val moves = lines.withIndex().filter { Regex("""\ba\.open(Board|Thread|Draft)\(""").containsMatchIn(it.value) }
        assertTrue("found only ${moves.size} moves", moves.size >= 6)
        assertEquals("moves not waited for", emptyList<String>(), moves.filterNot { it.value.contains("moved { a.open") }.map { "${it.index + 1}: ${it.value.trim()}" })
        val follows = lines.withIndex().filter { it.value.contains(".forward(effect.command)") || it.value.contains("a.refreshCatalog()") }
        assertTrue("found only ${follows.size} steps after a move", follows.size >= 3)
        assertEquals(
            "steps after a move that do not wait for it", emptyList<String>(),
            follows.filterNot { (i, line) -> line.contains("moved {") || lines[i - 1].contains("moved {") }.map { "${it.index + 1}: ${it.value.trim()}" }
        )
    }
}
