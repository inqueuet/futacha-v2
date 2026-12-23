package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A stored history row is tied to a board only by `RowsOfBoard` and `BoardsOfRows` (the row's address, then its id).
 * An id is given out again after its board is deleted: a comparison by id opened another board's thread.
 */
class RowsOfBoardArchitectureTest {
    private val byId = listOf(
        // history.filter { it.boardId == board.id }, history.none { it.threadId == x && it.boardId != current.id }
        Regex("""[hH]istory[\w\[\]]*\s*\.\s*(filter|filterNot|first|firstOrNull|last|lastOrNull|any|none|count|indexOfFirst)\s*\{[^}]*boardId\s*[!=]=\s*(board\.id|current\.id|target\.id|boardId\b)"""),
        // boards.firstOrNull { it.id == entry.boardId }
        Regex("""[bB]oards\s*\.\s*(first|firstOrNull|find|single|singleOrNull)\s*\{[^}]*\.id\s*==\s*(entry|row|history\w*)\.boardId"""),
        Regex("""\b(entry|row|historyEntry)\.boardId\s*==\s*(board\.id|boardId)\b"""),
        // boardById[entry.boardId]: the board out of a map by the row's id
        Regex("""\w*[bB]oard\w*\s*\[\s*(it|entry|row|history\w*)\.boardId(\.\w+\(\))?\s*]"""),
        // boards.firstOrNull { it.id == history.boardKey }
        Regex("""[bB]oards\s*\.\s*(first|firstOrNull|find|single|singleOrNull)\s*\{[^}]*\.id\s*==\s*\w+(\.\w+)*\.boardKey"""),
        // A map of the boards by id: what it is asked with is a row's id sooner or later.
        Regex("""[bB]oards\s*\.\s*(associateBy|groupBy)\s*(\{\s*it\.id\b|\(\s*BoardSummary::id)"""),
    )

    private fun found(text: String) = byId.sumOf { it.findAll(text).count() }

    /** File to how many, each with why the id is right there. */
    private val byIdOnPurpose = mapOf(
        // The mark of a live thread follows futaberHistoryMarkAlive on the row the screen itself wrote.
        "FtutterThreadMemory.kt" to 1,
        // The id was taken from the registered boards a moment before, by the tab's address.
        "FtutterAppActions.kt" to 1,
        // The strip's own keys, made with the board's id and moved with it; not stored rows. In both files of the name: the
        // strip made from the shared tabs, and the shared tabs made from the strip.
        "FutaberSharedTabs.kt" to 2,
    )

    @Test fun aRowIsTiedToABoardOnlyByTheSharedPart() {
        val places = ProductionCode.files.filter { it.extension == "kt" }.byName { found(it) }.filterValues { it > 0 }
        assertEquals(byIdOnPurpose, places)
    }

    @Test fun theRuleSeesTheForms() {
        assertEquals(1, found("history.filter { it.boardId == board.id }.maxByOrNull { it.x }"))
        assertEquals(1, found("context.history\n    .firstOrNull { it.threadId == threadId && (it.boardId == board.id || it.boardId.isBlank()) }"))
        assertEquals(1, found("latestFeedbackHistory[0].filter { it.boardId == board.id }"))
        assertEquals(1, found("val board = boards.firstOrNull { it.id == entry.boardId }"))
        assertEquals(1, found("rows.map { entry -> if (entry.boardId == boardId) x else y }"))
        assertEquals(1, found("val board = boardById[entry.boardId]"))
        assertEquals(1, found("rowOf = { Row(boardsById[it.boardId.lowercase()]?.url) }"))
        assertEquals(1, found("WatchListKind.WatchWordMatch -> boards.firstOrNull { it.id == history.boardKey }"))
        assertEquals(1, found("val boardById = boards.associateBy { it.id }"))
        assertEquals(0, found("history.filter(RowsOfBoard(board)::has)"))
        assertEquals(0, found("BoardsOfRows(boards).of(entry)"))
        assertEquals(0, found("tabs.filter { it.boardId == board.id }"))
    }
}
