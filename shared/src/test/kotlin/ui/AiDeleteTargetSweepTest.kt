package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.FutachaAiConfirmationRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Every combination of what a delete may name (a thread URL, thread numbers, a board, a title) and what is on screen,
 * against rows that look alike: the same number on two boards, an unregistered board, two boards with one name. A
 * found row must agree with every value the command named, the screen is used only when no thread is named, and the
 * run after OK deletes only the row the confirmation showed.
 */
class AiDeleteTargetSweepTest {
    private val a = AiDeleteBoard(setOf("a"), "A板", "https://may.2chan.net/a/")
    private val b = AiDeleteBoard(setOf("b"), "B板", "https://may.2chan.net/b/")
    private val same1 = AiDeleteBoard(setOf("s1"), "同名", "https://dat.2chan.net/s1/")
    private val same2 = AiDeleteBoard(setOf("s2"), "同名", "https://img.2chan.net/s2/")
    private val boards = listOf(a, b, same1, same2)

    private data class Row(val boardId: String, val boardUrl: String, val threadNo: String, val title: String)

    private val rows = listOf(
        Row("a", a.url, "11", "old"),
        Row("a", a.url, "22", "wanted"),
        Row("b", b.url, "11", "other"),
        Row("u", "https://may.2chan.net/u/", "33", "unregistered"),
        Row("s1", same1.url, "44", "same1")
    )

    private fun rowOf(row: Row) = AiDeleteRow(setOf(row.boardId), row.boardUrl, row.boardId, row.threadNo, row.title)

    private val urls = listOf(
        null,
        "https://may.2chan.net/a/res/11.htm",
        "https://may.2chan.net/a/res/22.htm",
        "https://may.2chan.net/b/res/11.htm",
        "https://may.2chan.net/u/res/33.htm",
        "https://may.2chan.net/a/futaba.htm"
    )
    private val numbers: List<Map<String, String>> = listOf(
        emptyMap(), mapOf("thread" to "11"), mapOf("threadId" to "22"), mapOf("no" to "99"), mapOf("res" to "44"),
        mapOf("thread" to "11", "no" to "22")
    )
    private val boardNames = listOf(null, "A板", "b", "存在しない", "同名", "https://may.2chan.net/b/")
    private val titles = listOf(null, "old", "wanted", "nomatch", "e")
    private val shownThreads = listOf(null, AiShownThread(setOf("a"), a.url, "11"), AiShownThread(setOf("a"), a.url, "22"))

    @Test
    fun aFoundRowAgreesWithEveryValueTheCommandNamesAndTheRunAfterOkDeletesOnlyIt() {
        var tried = 0
        var found = 0
        for (action in listOf(FutachaAiAction.DeleteHistoryEntry, FutachaAiAction.DeleteSavedThread))
            for (url in urls) for (number in numbers) for (board in boardNames) for (title in titles) for (shown in shownThreads) {
                val parameters = buildMap {
                    url?.let { put("threadUrl", it) }
                    putAll(number)
                    board?.let { put("board", it) }
                    title?.let { put("title", it) }
                }
                val command = FutachaAiCommand(action, parameters, "siri")
                val where = "$parameters shown=$shown"
                tried++
                val pick = pickAiDeleteTarget(command, rows, ::rowOf, boards, shown, "missing", "ambiguous")
                // The row the command names, worked out here on its own: found exactly when there is one.
                assertEquals(expected(url, number, board, title, shown), (pick as? AiDeletePick.Found)?.row, where)
                if (pick !is AiDeletePick.Found) continue
                found++
                val row = pick.row
                val urlNo = url?.let { Regex("""/res/(\d+)""").find(it)?.groupValues?.get(1) }
                // A URL that names no thread is never read as nothing.
                assertTrue(url == null || urlNo != null, "$where: a URL without a thread found $row")
                urlNo?.let { assertEquals(it, row.threadNo, "$where: the URL's thread") }
                url?.let { assertEquals(it.substringBefore("/res/") + "/", row.boardUrl, "$where: the URL's board") }
                assertTrue(number.values.toSet().size <= 1, "$where: two thread numbers that disagree found $row")
                number.values.singleOrNull()?.let { assertEquals(it, row.threadNo, "$where: the named number") }
                when (board) {
                    null -> Unit
                    "A板" -> assertEquals("a", row.boardId, where)
                    "b", "https://may.2chan.net/b/" -> assertEquals("b", row.boardId, where)
                    else -> fail("$where: the board $board cannot be told apart, yet $row was found")
                }
                title?.let { assertTrue(row.title.contains(it, ignoreCase = true), "$where: the title") }
                val namesAThread = url != null || number.isNotEmpty() || title != null
                if (!namesAThread) {
                    val onScreen = shown ?: fail("$where: nothing named and nothing shown, yet $row was found")
                    assertEquals(onScreen.threadNo, row.threadNo, "$where: the thread on screen")
                    assertTrue(row.boardId in onScreen.boardIds, "$where: the board on screen")
                }
                // The confirmation shows the row, and OK deletes it: unless the screen moved on to another row.
                val lines = pick.found.lines().joinToString("\n")
                assertTrue(lines.contains(row.threadNo) && lines.contains(row.title), "$where: $lines")
                val request = FutachaAiConfirmationRequest(command, "", "", target = pick.found.key.encode())
                assertEquals(row, (confirmedAiDelete(pick, request) as AiDeletePick.Found).row, where)
                for (later in shownThreads) {
                    val again = confirmedAiDelete(pickAiDeleteTarget(command, rows, ::rowOf, boards, later, "missing", "ambiguous"), request)
                    if (again is AiDeletePick.Found) assertEquals(row, again.row, "$where then shown=$later")
                }
            }
        assertEquals(2 * urls.size * numbers.size * boardNames.size * titles.size * shownThreads.size, tried)
        assertTrue(found > 50, "only $found combinations found a row: the sweep tries too little")
    }

    /** The reference: the one row named by [url], [number], [board] and [title] (or on screen when none names a thread). */
    private fun expected(url: String?, number: Map<String, String>, board: String?, title: String?, shown: AiShownThread?): Row? {
        if (number.values.toSet().size > 1) return null
        val urlNo = url?.let { Regex("""/res/(\d+)""").find(it)?.groupValues?.get(1) ?: return null }
        val no = number.values.singleOrNull()
        if (no != null && urlNo != null && no != urlNo) return null
        val urlBoard = url?.substringBefore("/res/")?.plus("/")
        val namedBoard: AiDeleteBoard? = board?.let { selector ->
            boards.filter { it.name == selector || selector in it.ids || it.url == selector }.singleOrNull() ?: return null
        }
        val registeredUrlBoard = urlBoard?.let { u -> boards.singleOrNull { it.url == u } }
        if (namedBoard != null && urlBoard != null && registeredUrlBoard != namedBoard) return null
        val namesAThread = url != null || no != null || title != null
        val threadNo: String?
        val onBoard: (Row) -> Boolean
        if (namesAThread) {
            threadNo = no ?: urlNo
            onBoard = when {
                urlBoard != null -> { row -> row.boardUrl == urlBoard }
                namedBoard != null -> { row -> row.boardId in namedBoard.ids }
                else -> { _ -> true }
            }
        } else {
            val onScreen = shown ?: return null
            if (namedBoard != null && onScreen.boardIds.none { it in namedBoard.ids }) return null
            threadNo = onScreen.threadNo
            onBoard = { row -> row.boardId in onScreen.boardIds }
        }
        val candidates = rows.filter { (threadNo == null || it.threadNo == threadNo) && onBoard(it) }
        val titled = if (title == null) candidates else candidates.filter { it.title.equals(title, ignoreCase = true) }
            .ifEmpty { candidates.filter { it.title.contains(title, ignoreCase = true) } }
        return titled.singleOrNull()
    }

    @Test
    fun aRowGoneOrChangedAfterTheConfirmationIsNotDeleted() {
        val command = FutachaAiCommand(FutachaAiAction.DeleteHistoryEntry, mapOf("thread" to "22", "board" to "A板"))
        val pick = assertIs<AiDeletePick.Found<Row>>(pickAiDeleteTarget(command, rows, ::rowOf, boards, null, "missing", "ambiguous"))
        val request = FutachaAiConfirmationRequest(command, "", "", target = pick.found.key.encode())
        val gone = pickAiDeleteTarget(command, rows.filterNot { it == pick.row }, ::rowOf, boards, null, "missing", "ambiguous")
        assertIs<AiDeletePick.Refused>(confirmedAiDelete(gone, request))
        // A request that carries no target, or one written by something else, deletes nothing.
        assertIs<AiDeletePick.Refused>(confirmedAiDelete(pick, request.copy(target = null)))
        assertIs<AiDeletePick.Refused>(confirmedAiDelete(pick, request.copy(target = "{\"threadNo\":\"22\"}")))
    }

    @Test
    fun aBoardDeleteTakesOnlyAnExactBoardAndRefusesTwoWithOneName() {
        assertEquals(a, (pickAiBoardToDelete("A板", boards, null) as AiDeletePick.Found).row)
        assertEquals(b, (pickAiBoardToDelete("https://may.2chan.net/b/futaba.php", boards, null) as AiDeletePick.Found).row)
        assertIs<AiDeletePick.Refused>(pickAiBoardToDelete("同名", boards, null))
        assertIs<AiDeletePick.Refused>(pickAiBoardToDelete("板", boards, null), "a part of a name is not a board to delete")
        assertIs<AiDeletePick.Refused>(pickAiBoardToDelete("存在しない", boards, a), "an unknown board never falls back to the one on screen")
        assertEquals(a, (pickAiBoardToDelete(null, boards, a) as AiDeletePick.Found).row)
        assertIs<AiDeletePick.Refused>(pickAiBoardToDelete(null, boards, null))
        val lines = (pickAiBoardToDelete("https://dat.2chan.net/s1/", boards, null) as AiDeletePick.Found).found.lines()
        assertTrue(lines.any { it.contains(same1.url) }, "the confirmation tells two boards with one name apart: $lines")
    }
}
