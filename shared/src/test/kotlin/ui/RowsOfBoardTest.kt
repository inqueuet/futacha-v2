package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicWatchResult
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.network.BoardsOfRows
import com.valoser.futacha.shared.network.RowsOfBoard
import com.valoser.futacha.shared.network.futabaAddressOfArchive
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.service.repairArchiveRewrittenHistoryBoard
import com.valoser.futacha.shared.service.resolveHistoryRefreshEntry
import com.valoser.futacha.shared.ui.ftutter.ftutterHistoryByUrl
import com.valoser.futacha.shared.ui.ftutter.ftutterHistoryIndex
import com.valoser.futacha.shared.ui.ftutter.ftutterHistoryThreadUrl
import com.valoser.futacha.shared.ui.futaber.findFutaberHistoryEntry
import com.valoser.futacha.shared.ui.futaber.futaberBoardOfSave
import com.valoser.futacha.shared.ui.futaber.futaberReadThreadIds
import com.valoser.futacha.shared.ui.futaber.futaberRefForHistory
import com.valoser.futacha.shared.ui.futaber.futaberThreadNgScopeTitles
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.watch.WatchSnapshotBuilder
import com.valoser.futacha.shared.watch.buildWatchList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

/**
 * may's board had the id "b"; it was deleted and img's was given the same id. A row of may's stays may's in every reader:
 * by id it opened img's thread of that number, where a reply or a report then went.
 */
class RowsOfBoardTest {
    /** Every shape of row beside every list of boards: the two ways to ask give one answer, and the address decides it. */
    @Test fun askingForTheBoardAndAskingOfOneBoardAgree() {
        val urls = listOf(
            "" to null, "https://img.2chan.net/b/res/100.htm" to img, "http://img.2chan.net/b/futaba.php" to img,
            "https://may.2chan.net/b/res/100.htm" to may, "https://may.2chan.net/b/" to may,
            "https://img.inqueuet.com/b/res/100.htm" to img, "https://may.inqueuet.com/b/res/100.htm" to may,
            "https://dat.2chan.net/b/res/100.htm" to null, "???" to null,
        )
        var found = 0
        for (boards in listOf(listOf(img), listOf(may), listOf(img, may), listOf(may, img))) {
            val asked = BoardsOfRows(boards)
            for ((url, owner) in urls) for (id in listOf("b", "b2", "gone")) {
                val entry = row(id, url).copy(boardName = "x")
                val expected = if (url.isEmpty()) boards.firstOrNull { it.id == id } else owner?.takeIf { it in boards }
                assertEquals(expected, asked.of(entry), "$id $url in ${boards.map { it.id }}")
                assertEquals(expected, asked.of(entry), "asked again: $id $url")
                for (board in boards) assertEquals(board == expected, RowsOfBoard(board).has(entry), "$id $url of ${board.id}")
                if (expected != null) found++
            }
        }
        check(found > 0) { "no row was found: nothing was tried" }
    }

    @Test fun anArchivesCopyNamesTheBoardItCopies() {
        assertEquals("https://may.2chan.net/b/res/1.htm", futabaAddressOfArchive("https://may.inqueuet.com/b/res/1.htm"))
        for (other in listOf("https://may.2chan.net/b/res/1.htm", "https://inqueuet.com/b/", "https://a.b.inqueuet.com/b/", "https://notinqueuet.com/b/", ""))
            assertEquals(other, futabaAddressOfArchive(other))
    }

    /** A thread shown from the archive has the archive's address in its row: it opened nowhere, though its board is registered. */
    @Test fun aRowShownFromTheArchiveOpensOnItsBoard() {
        val shown = row("b2", "https://may.inqueuet.com/b/res/100.htm")
        assertEquals("b2", resolveHistoryEntrySelection(shown, listOf(img, may))?.boardId)
        assertEquals("b2", futaberRefForHistory(shown, listOf(img, may))?.boardId)
        assertEquals("https://may.2chan.net/b/futaba.php", repairArchiveRewrittenHistoryBoard(row("b", shown.boardUrl), BoardsOfRows(listOf(img, may))).boardUrl)
        assertEquals("https://may.2chan.net/b/res/100.htm", repairArchiveRewrittenHistoryBoard(row("b", shown.boardUrl), BoardsOfRows(listOf(img))).boardUrl)
    }

    /** The refresh asked img's thread 100 for may's row: may's living thread was marked fallen, or took img's title. */
    @Test fun theRefreshAsksTheRowsOwnBoard() {
        fun asked(vararg boards: BoardSummary) = resolveHistoryRefreshEntry(
            entry = row("b", "https://may.2chan.net/b/res/100.htm"), boards = BoardsOfRows(boards.toList()),
            skipThreadIds = MutableStateFlow(emptyMap()), nowMillis = 0L, skipThreadTtlMillis = 1L
        )
        assertEquals(may.url, asked(img, may)?.baseUrl)
        assertEquals(null, asked(img)?.board, "its board is not registered any more")
        assertEquals("https://may.2chan.net/b", asked(img)?.baseUrl)
    }

    @Test fun theWatchShowsAndOpensTheRowsOwnBoard() {
        val mays = row("b", "https://may.2chan.net/b/res/100.htm")
        fun shown(vararg boards: BoardSummary) = WatchSnapshotBuilder(nowMillis = { 1L }).build(boards.toList(), listOf(mays), emptyList()).threads.single().boardUrl
        assertEquals(may.url, shown(img, may))
        assertEquals(mays.boardUrl, shown(img))
        val match = ClassicWatchResult(
            ClassicHistoryEntry(mays.boardUrl, mays.boardUrl, "b", "二次元裏", "100", "t", contentUpdatedAtEpochMillis = 1L), keyword = "", insertedAtEpochMillis = 1L
        )
        fun listed(vararg boards: BoardSummary) = buildWatchList(listOf(match), emptyList(), boards.toList(), false, emptyList()) { "" }.watchWordMatches.single().boardUrl
        assertEquals(may.url, listed(img, may))
        assertEquals("https://may.2chan.net/b/", listed(img))
    }

    @Test fun aHiddenThreadsTitleAndATabsRowAreOfTheRowsOwnBoard() {
        val mays = row("b", "https://may.2chan.net/b/futaba.php")
        assertEquals("https://may.2chan.net/b/res/100.htm", ftutterHistoryByUrl(listOf(mays), listOf(img, may)) {}.keys.single())
        assertEquals(emptySet(), ftutterHistoryByUrl(listOf(mays), listOf(img)) {}.keys)
        // The key is a hash of the thread's address: the one a row of may's own board has, and not the one of img's.
        fun scopes(row: ThreadHistoryEntry, vararg boards: BoardSummary) = futaberThreadNgScopeTitles(listOf(row), boards.toList()).filterValues { it == "t" }.keys
        assertEquals(scopes(mays.copy(boardId = "b2"), may).single(), scopes(mays, img, may).single())
        assertEquals(emptySet(), scopes(mays, img))
        assertEquals("https://may.2chan.net/b/res/100.htm", ftutterHistoryThreadUrl(row("b", "https://may.inqueuet.com/b/res/100.htm"), listOf(img)))
    }

    /** A delete that names img's thread 100 took may's row, whose id was img's too. */
    @Test fun aDeleteTakesTheRowOfTheAddressNamed() {
        val boards = listOf(AiDeleteBoard(setOf("b"), "img裏", img.url), AiDeleteBoard(setOf("b2"), "may裏", may.url))
        val mays = AiDeleteRow(setOf("b"), "https://may.2chan.net/b/res/100.htm", "二次元裏", "100", "t")
        fun pick(vararg parameters: Pair<String, String>, shown: AiShownThread? = null) = pickAiDeleteTarget(
            FutachaAiCommand(FutachaAiAction.DeleteHistoryEntry, mapOf(*parameters)), listOf(mays), { it }, boards, shown, "missing", "ambiguous"
        )
        assertIs<AiDeletePick.Refused>(pick("board" to "img裏", "thread" to "100"))
        assertIs<AiDeletePick.Refused>(pick("threadUrl" to "https://img.2chan.net/b/res/100.htm"))
        assertIs<AiDeletePick.Refused>(pick(shown = AiShownThread(setOf("b"), img.url, "100")))
        assertIs<AiDeletePick.Found<AiDeleteRow>>(pick("board" to "may裏", "thread" to "100"))
        val found = assertIs<AiDeletePick.Found<AiDeleteRow>>(pick(shown = AiShownThread(setOf("b2"), may.url, "100")))
        // After OK the row found again must be of the same address: img's 100 with the same id is another thread.
        val imgs = found.found.key.copy(boardUrlKey = "img.2chan.net/b")
        assertTrue(!found.found.key.sameAs(imgs))
        assertTrue(found.found.key.sameAs(found.found.key.copy(boardIds = setOf("b2"))))
    }

    /** A kept copy's list row has no address: the one written in the copy is read before a delete decides. */
    @Test fun aKeptCopyIsDeletedByTheAddressWrittenInIt() = runBlocking {
        val files = InMemoryFileSystem()
        val repository = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
        val save = SavedThread(threadId = "100", boardId = "b", boardName = "二次元裏", title = "t", thumbnailPath = null, savedAt = 1L,
            postCount = 0, imageCount = 0, videoCount = 0, totalSize = 1L, status = SaveStatus.COMPLETED, storageId = "b_100")
        files.writeString("$AUTO_SAVE_DIRECTORY/b_100/metadata.json", Json.encodeToString(SavedThreadMetadata.serializer(), SavedThreadMetadata(
            threadId = "100", boardId = "b", boardName = "二次元裏", boardUrl = "https://may.2chan.net/b/futaba.php", title = "t", storageId = "b_100",
            savedAt = 1L, expiresAtLabel = null, posts = emptyList(), totalSize = 1L
        ))).getOrThrow()
        repository.addThreadToIndex(save, startedAtMillis = Long.MAX_VALUE).getOrThrow()
        for (command in listOf(mapOf("threadUrl" to "https://img.2chan.net/b/res/100.htm"), mapOf("title" to "t"))) {
            val saves = repository.withAddressesFor(FutachaAiCommand(FutachaAiAction.DeleteSavedThread, command), shown = null)
            assertEquals("https://may.2chan.net/b/futaba.php", saves.rowOf(saves.saves.single()).boardUrl, "$command")
        }
    }

    private fun board(id: String, url: String, name: String = "二次元裏") = BoardSummary(id, name, "", url, "")
    private val img = board("b", "https://img.2chan.net/b/futaba.php")
    private val may = board("b2", "https://may.2chan.net/b/futaba.php")

    private fun row(id: String, url: String, thread: String = "100") = ThreadHistoryEntry(
        threadId = thread, boardId = id, title = "t", titleImageUrl = "", boardName = "二次元裏", boardUrl = url,
        lastVisitedEpochMillis = 1L, replyCount = 1
    )

    @Test fun theAddressDecidesAndTheIdOnlyWithoutOne() {
        val rows = RowsOfBoard(img)
        val cases = listOf(
            row("b", "https://img.2chan.net/b/res/100.htm") to true,
            row("other", "https://img.2chan.net/b/res/100.htm") to true,
            row("other", "http://img.2chan.net/b/futaba.php") to true,
            row("b", "https://may.2chan.net/b/res/100.htm") to false,
            // Another board whose address holds this one's as a part.
            row("b", "https://img.2chan.net/b2/res/100.htm") to false,
            row("b", "") to true,
            row("other", "") to false,
            row("", "") to false,
            // An archive's copy written into the row names no board.
            row("b", "https://img.inqueuet.com/b/res/100.htm") to true,
        )
        for ((entry, expected) in cases) assertEquals(expected, rows.has(entry), "${entry.boardId} ${entry.boardUrl}")
    }

    @Test fun aRowOfAnotherBoardWithTheSameIdIsReadNowhere() {
        val mays = row("b", "https://may.2chan.net/b/res/100.htm")
        val history = listOf(mays)
        assertEquals(null, findFutaberHistoryEntry(history, img, "100"))
        assertEquals(emptySet(), futaberReadThreadIds(history, img))
        assertEquals(emptySet(), ftutterHistoryIndex(history, img) {}.keys)
        assertEquals("b2", futaberRefForHistory(mays, listOf(img, may))?.boardId)
        assertEquals(null, futaberRefForHistory(mays, listOf(img)), "its board is not registered any more")
        assertEquals(setOf("100"), futaberReadThreadIds(history, may))
        assertEquals(setOf("100"), ftutterHistoryIndex(history, may) {}.keys)
    }

    @Test fun aSaveOpensOnTheBoardOfItsOwnAddress() {
        val save = SavedThread(threadId = "100", boardId = "b", boardName = "二次元裏", title = "t", thumbnailPath = null, savedAt = 1L,
            postCount = 1, imageCount = 0, videoCount = 0, totalSize = 1L, status = SaveStatus.COMPLETED)
        assertEquals(may, futaberBoardOfSave(save, "https://may.2chan.net/b/futaba.php", listOf(img, may)))
        assertEquals(null, futaberBoardOfSave(save, "https://may.2chan.net/b/futaba.php", listOf(img)))
        assertEquals(img, futaberBoardOfSave(save, "", listOf(img, may)), "saved without an address")
    }
}
