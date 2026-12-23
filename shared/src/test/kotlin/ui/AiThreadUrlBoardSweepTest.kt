package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.FutachaAiCommandOutcome
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.ui.futaber.FutaberAiContext
import com.valoser.futacha.shared.ui.futaber.FutaberAiThreadTarget
import com.valoser.futacha.shared.ui.futaber.FutaberThreadRef
import com.valoser.futacha.shared.ui.futaber.futaberAiHistoryToDelete
import com.valoser.futacha.shared.ui.futaber.futaberAiThreadTarget
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A thread URL decides its board, in every mode's AI router: a thread of board B is never filed under the board on screen
 * (A), nor under a board the command names apart from the URL. Swept over every key a thread URL comes in, every named
 * board (none, the URL's, another), every thread action, and a board whose URL is a prefix of another (`…/b` and `…/bb`).
 * Toshiaki builds its board from the URL itself (`resolvePlatformAiThread`), so it has no board to disagree with.
 */
class AiThreadUrlBoardSweepTest {
    private val a = BoardSummary("b", "二次元裏", "futaba", "https://may.2chan.net/b/futaba.php", "")
    private val b = BoardSummary("bb", "別の板", "futaba", "https://may.2chan.net/bb/futaba.php", "")
    private val boards = listOf(a, b)
    private val onB = "https://may.2chan.net/bb/res/123.htm"
    private val unregistered = "https://dat.2chan.net/b/res/123.htm"
    private val urlKeys = listOf("url", "threadUrl", "thread_url", "link")
    private val history = listOf(ThreadHistoryEntry(threadId = "123", boardId = "b", title = "Aのスレ", titleImageUrl = "",
        boardName = "二次元裏", boardUrl = "https://may.2chan.net/b/futaba.php", lastVisitedEpochMillis = 1, replyCount = 1))

    private fun named(board: BoardSummary?): Array<Pair<String, String>> = board?.let { arrayOf("boardId" to it.id) } ?: emptyArray()

    @Test
    fun futachaFilesAThreadUnderItsUrlsBoard() = runBlocking {
        var tried = 0
        for (action in listOf(FutachaAiAction.OpenThread, FutachaAiAction.OpenThreadFromUrl, FutachaAiAction.SaveThread,
            FutachaAiAction.DraftReply, FutachaAiAction.StartThreadReadAloud)) for (key in urlKeys) for (namedBoard in listOf(null, a, b)) for (url in listOf(onB, unregistered)) {
            // On screen: thread 123 of board A, the same number as the URL's.
            var state = FutachaNavigationState(selectedBoardId = a.id, selectedBoardName = a.name, selectedThreadId = "123")
            val inputs = FutachaAiRouterInputs(stateStore = AppStateStore(FakePlatformStateStorage()), boards = boards,
                history = history, navigationState = state, updateNavigationState = { state = it; FutachaAiMove.Made }, historyRefresher = null,
                savedThreadRepository = null, autoSavedThreadRepository = null, isCookieManagementAvailable = false,
                appVersion = "test", isAiCommandEnabled = true)
            val command = FutachaAiCommand(action, mapOf(key to url, *named(namedBoard)), "siri")
            val outcome = confirmAndExecuteFutachaAiCommand(command, inputs)
            val where = "$action $key=$url named=${namedBoard?.id}"
            val filedUnder = state.selectedBoardId.takeIf { outcome !is FutachaAiCommandOutcome.Failed }
            when {
                url == unregistered || namedBoard == a -> assertTrue(outcome is FutachaAiCommandOutcome.Failed, "$where: $outcome")
                else -> assertEquals(b.id, filedUnder, "$where: $outcome")
            }
            if (outcome !is FutachaAiCommandOutcome.Failed) assertEquals(b.id, state.selectedBoardId, where)
            tried++
        }
        assertEquals(5 * 4 * 3 * 2, tried)
    }

    @Test
    fun futaberFilesAThreadUnderItsUrlsBoard() {
        for (action in listOf(FutachaAiAction.OpenThread, FutachaAiAction.OpenThreadFromUrl)) for (key in urlKeys) for (namedBoard in listOf(null, a, b)) for (url in listOf(onB, unregistered)) {
            val context = FutaberAiContext(boards = boards, history = history, currentBoard = a,
                currentThread = FutaberThreadRef(a.id, "123", "Aのスレ", "", 1))
            val command = FutachaAiCommand(action, mapOf(key to url, *named(namedBoard)), "siri")
            val where = "$action $key=$url named=${namedBoard?.id}"
            when (val target = futaberAiThreadTarget(command, context, allowAdd = false)) {
                is FutaberAiThreadTarget.Found -> {
                    assertEquals(b.id, target.board.id, where)
                    assertEquals(b.id, target.ref.boardId, where)
                    assertTrue(url == onB && namedBoard != a, "$where: found $target")
                }
                is FutaberAiThreadTarget.Rejected, FutaberAiThreadTarget.Missing ->
                    assertTrue(url == unregistered || namedBoard == a, "$where: $target")
                else -> fail("$where: $target")
            }
            // The history row it names is never board A's thread with the same number.
            val row = futaberAiHistoryToDelete(command, context)
            assertTrue(row !is AiDeletePick.Found, "$where: $row")
        }
    }

    @Test
    fun aBoardUrlMatchesOnlyAtAPathBoundary() {
        assertTrue(aiUrlContainsAtPathEnd("https://may.2chan.net/b/res/1.htm", "https://may.2chan.net/b"))
        assertTrue(aiUrlContainsAtPathEnd("https://may.2chan.net/b", "https://may.2chan.net/b"))
        assertEquals(false, aiUrlContainsAtPathEnd("https://may.2chan.net/bb/res/1.htm", "https://may.2chan.net/b"))
        assertEquals(AiThreadUrlBoard.Registered(b), aiThreadUrlBoard(onB, boards))
        assertEquals(AiThreadUrlBoard.NotNamed, aiThreadUrlBoard("res/123.htm", boards))
    }

    private val aimogeBoard = BoardSummary("aimoge", "あいもげ", "aimoge", "https://nijiurachan.net/b/aimoge/", "")
    private val aimogeThread = "0193b2c4-1a2b-7c3d-8e4f-5a6b7c8d9e0f"

    /** Links and what they name: a thread of a registered board, or nothing that can be read. */
    private val links = listOf(
        onB to (b.id to "123"),
        "https://nijiurachan.net/b/aimoge/thread/$aimogeThread" to (aimogeBoard.id to aimogeThread),
        "https://may.2chan.net/bb/" to null, "https://nijiurachan.net/b/aimoge/" to null,
        "https://nijiurachan.net/b/aimoge/thread/0193b2c4" to null, "https://may.2chan.net/bb/res/" to null, "すれ" to null,
    )

    private fun threadActions() = FutachaAiAction.entries.filter {
        it in setOf(FutachaAiAction.OpenThread, FutachaAiAction.OpenThreadFromUrl, FutachaAiAction.SearchThread, FutachaAiAction.SaveThread,
            FutachaAiAction.DraftReply, FutachaAiAction.StartThreadReadAloud, FutachaAiAction.OpenThreadExternally, FutachaAiAction.RefreshCurrentThread)
    }

    /**
     * A command with a link acts on the thread the link names, or on none: never on the thread on screen (an あいもげ
     * link was read as naming no thread, and the save, the draft or the reading aloud went to the thread on screen).
     */
    @Test
    fun aLinkNeverFallsBackToTheThreadOnScreen() = withAimoge {
        val all = boards + aimogeBoard
        var refused = 0
        for (action in threadActions()) for (key in urlKeys) for ((link, names) in links) {
            val where = "$action $key=$link"
            val command = FutachaAiCommand(action, mapOf(key to link), "siri")
            var state = FutachaNavigationState(selectedBoardId = a.id, selectedBoardName = a.name, selectedThreadId = "999")
            val outcome = runBlocking {
                confirmAndExecuteFutachaAiCommand(command, FutachaAiRouterInputs(stateStore = AppStateStore(FakePlatformStateStorage()), boards = all,
                    history = history, navigationState = state, updateNavigationState = { state = it; FutachaAiMove.Made }, historyRefresher = null,
                    savedThreadRepository = null, autoSavedThreadRepository = null, isCookieManagementAvailable = false,
                    appVersion = "test", isAiCommandEnabled = true))
            }
            val context = FutaberAiContext(boards = all, history = history, currentBoard = a, currentThread = FutaberThreadRef(a.id, "999", "", "", 1))
            val futaber = futaberAiThreadTarget(command, context, allowAdd = false)
            if (names == null) {
                assertTrue(outcome is FutachaAiCommandOutcome.Failed, "$where: $outcome")
                assertEquals("999", state.selectedThreadId, where)
                assertTrue(futaber is FutaberAiThreadTarget.Rejected || futaber == FutaberAiThreadTarget.Missing, "$where: $futaber")
                refused++
            } else {
                assertEquals(names, state.selectedBoardId to state.selectedThreadId, "$where: $outcome")
                assertEquals(names, (futaber as? FutaberAiThreadTarget.Found)?.let { it.board.id to it.ref.threadId }, where)
            }
        }
        assertEquals(8 * 4 * 5, refused)
    }

    /** A thread key and a link that name two threads name neither; with a thread key the link may be the board's own. */
    @Test
    fun aThreadKeyAndALinkMustAgree() {
        fun named(vararg p: Pair<String, String>) = FutachaAiCommand(FutachaAiAction.SaveThread, mapOf(*p)).namedThread()
        assertEquals(AiNamedThread.None, named("boardId" to "bb"))
        assertEquals(AiNamedThread.Named("123"), named("threadId" to "123"))
        assertEquals(AiNamedThread.Named("123"), named("threadId" to "123", "url" to onB))
        assertEquals(AiNamedThread.Named("123"), named("threadId" to "123", "url" to "https://may.2chan.net/bb/"))
        assertTrue(named("threadId" to "124", "url" to onB) is AiNamedThread.Refused)
        assertEquals(AiNamedThread.Named("5"), named("url" to "https://board.example/x/res/5.html#p1"))
    }

    /** A thread key with a board's own address: that board's thread, never the same number on the board on screen. */
    @Test
    fun aThreadKeyWithABoardsAddressIsThatBoardsThread() {
        for (key in urlKeys) {
            var state = FutachaNavigationState(selectedBoardId = a.id, selectedBoardName = a.name, selectedThreadId = "999")
            val command = FutachaAiCommand(FutachaAiAction.OpenThread, mapOf(key to "https://may.2chan.net/bb/futaba.php", "threadId" to "123"), "siri")
            val outcome = runBlocking {
                confirmAndExecuteFutachaAiCommand(command, FutachaAiRouterInputs(stateStore = AppStateStore(FakePlatformStateStorage()), boards = boards,
                    history = history, navigationState = state, updateNavigationState = { state = it; FutachaAiMove.Made }, historyRefresher = null,
                    savedThreadRepository = null, autoSavedThreadRepository = null, isCookieManagementAvailable = false,
                    appVersion = "test", isAiCommandEnabled = true))
            }
            assertEquals(b.id to "123", state.selectedBoardId to state.selectedThreadId, "$key: $outcome")
            val context = FutaberAiContext(boards = boards, history = history, currentBoard = a, currentThread = FutaberThreadRef(a.id, "999", "", "", 1))
            val futaber = futaberAiThreadTarget(command, context, allowAdd = false)
            assertEquals(b.id to "123", (futaber as? FutaberAiThreadTarget.Found)?.let { it.board.id to it.ref.threadId }, key)
        }
    }

    private fun withAimoge(block: () -> Unit) {
        val before = com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled
        com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = true
        try { block() } finally { com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = before }
    }
}
