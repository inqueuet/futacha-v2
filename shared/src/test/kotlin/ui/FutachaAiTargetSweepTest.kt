package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.ai.AiBoardSelector
import com.valoser.futacha.shared.ai.AiConfirmTargetKind
import com.valoser.futacha.shared.ai.FUTACHA_AI_BOARD_ACTIONS
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.FutachaAiCommandOutcome
import com.valoser.futacha.shared.ai.boardSelector
import com.valoser.futacha.shared.ai.canBeConfirmed
import com.valoser.futacha.shared.ai.confirmTargetKind
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What an AI command acts on, in ふたちゃ:
 * - a board comes from a board action's name, query or link, or from any action's board keys, matched exactly; a search
 *   word, an author or a thread link of another command never picks a board (it picked any board whose name held it);
 * - a confirmed command goes on only on what its question showed (the screen can move while it is open);
 * - no failure of a run escapes the part that runs it ([runAiCommandTold]).
 */
class FutachaAiTargetSweepTest {
    private val open = BoardSummary("b", "二次元裏", "futaba", "https://may.2chan.net/b/", "")
    private val other = BoardSummary("img", "画像掲示板", "futaba", "https://img.2chan.net/img/", "")
    private val history = listOf(
        ThreadHistoryEntry("123", "b", "スレ123", "", "二次元裏", "https://may.2chan.net/b/res/123.htm", 1L, 10),
        ThreadHistoryEntry("456", "b", "スレ456", "", "二次元裏", "https://may.2chan.net/b/res/456.htm", 1L, 10),
    )

    private inner class Harness(
        var navigation: FutachaNavigationState = FutachaNavigationState(selectedBoardId = "b", selectedThreadId = "123"),
        val saved: SavedThreadRepository? = null,
        /** The person made a later move while the command ran: every move of the command is refused. */
        val refuseMoves: Boolean = false,
    ) {
        val storage = FakePlatformStateStorage()
        val stateStore = AppStateStore(storage)

        /** What the command left: the screen and what it stored. */
        fun left(): List<Any?> = listOf(
            navigation, storage.catalogModeMapState.value, storage.watchWordsState.value, storage.boardWatchWordsState.value,
            storage.ngWordsState.value, storage.catalogNgWordsState.value, storage.ngHeadersState.value, storage.boardsState.value,
        )
        fun inputs() = FutachaAiRouterInputs(
            stateStore = stateStore,
            boards = listOf(open, other),
            history = history,
            navigationState = navigation,
            updateNavigationState = { next -> if (refuseMoves) FutachaAiMove.Refused else { navigation = next; FutachaAiMove.Made } },
            historyRefresher = null,
            savedThreadRepository = saved,
            autoSavedThreadRepository = null,
            isCookieManagementAvailable = true,
            appVersion = "test",
            isAiCommandEnabled = true
        )

        /** Asks first when the command needs it, then says OK, as the screen does. */
        suspend fun run(command: FutachaAiCommand): FutachaAiCommandOutcome {
            val first = executeFutachaAiCommand(command, inputs())
            val asked = (first as? FutachaAiCommandOutcome.NeedsConfirmation)?.request ?: return first
            return executeFutachaAiCommand(command, inputs(), confirmedBy = asked)
        }
    }

    // ---- the board a command names ----

    /** Every action reads a name, a query or a link as a board only when it is about a board. */
    @Test fun onlyABoardActionTakesANameAQueryOrALinkForItsBoard() {
        for (action in FutachaAiAction.entries) for (alias in listOf("name", "query", "q", "url", "link")) {
            val selector = FutachaAiCommand(action, mapOf(alias to "画像")).boardSelector()
            if (action in FUTACHA_AI_BOARD_ACTIONS) assertIs<AiBoardSelector.Loose>(selector, "$action $alias")
            else assertNull(selector, "$action reads $alias as its board")
        }
        for (action in FutachaAiAction.entries) for (key in listOf("board", "boardId", "board_id", "boardName", "board_name", "boardUrl", "board_url")) {
            val selector = FutachaAiCommand(action, mapOf(key to "画像")).boardSelector()
            if (action in FUTACHA_AI_BOARD_ACTIONS) assertIs<AiBoardSelector.Loose>(selector, "$action $key")
            else assertIs<AiBoardSelector.Exact>(selector, "$action $key")
        }
    }

    /**
     * Every action that is not about a board, with every alias that is not a board key carrying another board's name,
     * part of it or its address: the screen never moves to that board. Counted: commands that moved the screen on the
     * open board must be there, so the sweep did not pass by doing nothing.
     */
    @Test fun noOtherParameterMovesACommandToAnotherBoard() = runBlocking {
        var movedOnTheOpenBoard = 0
        val values = listOf("画像掲示板", "画像", "img", "https://img.2chan.net/img/")
        for (action in FutachaAiAction.entries.filterNot { it in FUTACHA_AI_BOARD_ACTIONS }) {
            for (alias in listOf("name", "query", "q", "url", "link")) for (value in values) {
                val harness = Harness()
                val outcome = harness.run(FutachaAiCommand(action, mapOf(alias to value, "word" to "w", "mode" to "many")))
                assertNotEquals("img", harness.navigation.selectedBoardId, "$action $alias=$value moved to another board: $outcome")
                if (outcome !is FutachaAiCommandOutcome.Failed && harness.navigation.selectedBoardId == "b") movedOnTheOpenBoard++
            }
        }
        assertTrue(movedOnTheOpenBoard > 50, "only $movedOnTheOpenBoard runs acted on the open board")
    }

    /**
     * A board name no board has is never the board on screen. Every action, with every board key, run three ways: with
     * no board, with another board named exactly, and with a name no board has. When naming another board changes
     * anything (the answer, the screen or what was stored), the action is about a board, and an unknown name fails and
     * leaves everything as it was. "Names none" and "names an unknown one" were both null, and the fallback to the
     * board on screen searched, refreshed, drafted or set the order there. Counted, so the sweep cannot pass empty.
     */
    @Test fun anUnknownBoardIsNeverTheBoardOnScreen() = runBlocking {
        val base = mapOf("word" to "w", "mode" to "many", "comment" to "本文", "threadId" to "123")
        val keys = listOf("board", "boardId", "board_id", "boardName", "board_name", "boardUrl", "board_url")
        val unknown = listOf("存在しない板", "zz", "https://zz.2chan.net/zz/")
        var aboutABoard = 0
        // AddBoard's board keys are the board it adds, not one to find.
        for (action in FutachaAiAction.entries.filterNot { it == FutachaAiAction.AddBoard }) {
            val none = Harness().let { it.run(FutachaAiCommand(action, base, "deep-link")).toString() to it.left() }
            for (key in keys) {
                val named = Harness().let { it.run(FutachaAiCommand(action, base + (key to "img"), "deep-link")).toString() to it.left() }
                if (named == none) continue
                aboutABoard++
                for (value in unknown) {
                    val harness = Harness()
                    val before = harness.left()
                    val outcome = harness.run(FutachaAiCommand(action, base + (key to value), "deep-link"))
                    assertIs<FutachaAiCommandOutcome.Failed>(outcome, "$action $key=$value acted without its board")
                    assertEquals(before, harness.left(), "$action $key=$value changed something")
                }
            }
        }
        assertTrue(aboutABoard > 60, "only $aboutABoard action and key pairs were about a board")
    }

    /**
     * A watch word whose board is optional: with no board of its own list, naming another board changes nothing, so the
     * sweep above does not take it for an action about a board. A name no board has still fails before anything is
     * written (it went into the global list, as for the board on screen).
     */
    @Test fun aWatchWordForAnUnknownBoardIsNotAdded() = runBlocking {
        for (key in listOf("board", "boardId", "boardName", "boardUrl")) {
            val harness = Harness()
            val before = harness.left()
            assertIs<FutachaAiCommandOutcome.Failed>(harness.run(FutachaAiCommand(FutachaAiAction.AddWatchWord, mapOf("word" to "w", key to "zz"), "deep-link")), key)
            assertEquals(before, harness.left(), key)
        }
    }

    /**
     * The person moves while a command runs: its move of the screen is refused, and it stops and says so, without
     * handing work to the screen the person went to. Every action that moves the screen; a delete and a catalog order
     * already done before their move still say what they did. The refusal was dropped, and the command said it opened
     * what it did not. Counted.
     */
    @Test fun aRefusedMoveIsToldAndTheCommandStops() = runBlocking {
        val doneBeforeTheMove = setOf(FutachaAiAction.SetCatalogMode, FutachaAiAction.DeleteBoard)
        var moving = 0
        for (action in FutachaAiAction.entries) {
            val command = FutachaAiCommand(action, mapOf("word" to "w", "mode" to "many", "comment" to "本文", "threadId" to "456"), "deep-link")
            val allowed = Harness().also { it.run(command) }
            if (allowed.navigation == Harness().navigation) continue
            moving++
            val refused = Harness(refuseMoves = true)
            val outcome = refused.run(command)
            if (action in doneBeforeTheMove) assertIs<FutachaAiCommandOutcome.Completed>(outcome, "$action")
            else assertEquals(FutachaAiCommandOutcome.Failed(AI_MOVE_REFUSED_MESSAGE), outcome, "$action")
        }
        assertTrue(moving >= 8, "only $moving actions moved the screen")
    }

    /** A board key names its board exactly: the whole name moves there, a part of it does not. */
    @Test fun aBoardKeyNamesItsBoardExactly() = runBlocking {
        val exact = Harness()
        assertIs<FutachaAiCommandOutcome.NeedsForeground>(exact.run(FutachaAiCommand(FutachaAiAction.SearchCatalog, mapOf("board" to "画像掲示板", "query" to "x"))))
        assertEquals("img", exact.navigation.selectedBoardId)
        val part = Harness()
        // Part of a name is no board: the command fails, and never searches the board on screen.
        assertIs<FutachaAiCommandOutcome.Failed>(part.run(FutachaAiCommand(FutachaAiAction.SearchCatalog, mapOf("board" to "画像", "query" to "x"))))
        assertEquals("b", part.navigation.selectedBoardId)
        // A board action still finds a board by part of its name.
        val opened = Harness()
        assertIs<FutachaAiCommandOutcome.Completed>(opened.run(FutachaAiCommand(FutachaAiAction.OpenBoard, mapOf("name" to "画像"))))
        assertEquals("img", opened.navigation.selectedBoardId)
    }

    // ---- what a confirmation showed ----

    /** Every action that can ask first has a target kind (a new one without fails here). */
    @Test fun everyActionThatCanAskHasATarget() {
        val missing = FutachaAiAction.entries.filter { it.canBeConfirmed() && it.confirmTargetKind() == null }
        assertEquals(emptyList(), missing)
    }

    /**
     * The screen moves while the question is open: OK goes on only on what it showed. For each command on "this thread"
     * or "this board", moved to another thread or board, then left where it was.
     */
    @Test fun aConfirmedCommandGoesOnOnlyOnWhatItShowed() = runBlocking {
        val cases = listOf(
            FutachaAiCommand(FutachaAiAction.SaveCurrentThread) to FutachaNavigationState(selectedBoardId = "b", selectedThreadId = "456"),
            FutachaAiCommand(FutachaAiAction.DraftReply, mapOf("comment" to "本文")) to FutachaNavigationState(selectedBoardId = "b", selectedThreadId = "456"),
            FutachaAiCommand(FutachaAiAction.DraftThread, mapOf("comment" to "本文")) to FutachaNavigationState(selectedBoardId = "img"),
            FutachaAiCommand(FutachaAiAction.SetCatalogMode, mapOf("mode" to "many"), "deep-link") to FutachaNavigationState(selectedBoardId = "img"),
        )
        for ((command, moved) in cases) {
            assertNotEquals(null, command.action.confirmTargetKind())
            val harness = Harness()
            val asked = assertIs<FutachaAiCommandOutcome.NeedsConfirmation>(executeFutachaAiCommand(command, harness.inputs())).request
            harness.navigation = moved
            val outcome = executeFutachaAiCommand(command, harness.inputs(), confirmedBy = asked)
            assertEquals(FutachaAiCommandOutcome.Failed(AI_DELETE_TARGET_CHANGED_MESSAGE), outcome, "${command.action} went on after the screen moved")
            assertEquals(moved, harness.navigation, "${command.action} moved the screen")
            val stayed = Harness()
            val again = assertIs<FutachaAiCommandOutcome.NeedsConfirmation>(executeFutachaAiCommand(command, stayed.inputs())).request
            assertNotEquals<FutachaAiCommandOutcome>(
                FutachaAiCommandOutcome.Failed(AI_DELETE_TARGET_CHANGED_MESSAGE),
                executeFutachaAiCommand(command, stayed.inputs(), confirmedBy = again),
                "${command.action} refused with nothing moved"
            )
        }
        assertEquals(setOf(AiConfirmTargetKind.Thread, AiConfirmTargetKind.Board), cases.map { it.first.action.confirmTargetKind() }.toSet())
    }

    // ---- no failure escapes ----

    /** The part tells a failure and lets only a cancellation through. */
    @Test fun thePartTellsAFailureAndLetsACancelThrough() {
        val command = FutachaAiCommand(FutachaAiAction.DeleteSavedThread)
        assertEquals("AI操作に失敗しました: index lock", runAiCommandTold("t", command, failed = { it }) { throw IllegalStateException("index lock") })
        assertFailsWith<CancellationException> { runAiCommandTold("t", command, failed = { it }) { throw CancellationException("gone") } }
        assertEquals("ok", runAiCommandTold("t", command, failed = { it }) { "ok" })
    }

    /**
     * Every action, asked and confirmed, with saved threads whose every read throws: run through the part, nothing
     * escapes. Counted: the reads must have thrown into some runs.
     */
    @Test fun aStorageReadThatThrowsInAnyRunIsTold() = runBlocking {
        val thrown = java.util.concurrent.atomic.AtomicInteger()
        for (action in FutachaAiAction.entries) {
            val harness = Harness(saved = SavedThreadRepository(throwingFileSystem(thrown)))
            val outcome = runAiCommandTold("t", FutachaAiCommand(action), failed = { FutachaAiCommandOutcome.Failed(it) }) {
                harness.run(FutachaAiCommand(action))
            }
            assertIs<FutachaAiCommandOutcome>(outcome)
        }
        assertTrue(thrown.get() > 0, "no storage read threw: the sweep tried nothing")
    }

    private fun throwingFileSystem(thrown: java.util.concurrent.atomic.AtomicInteger): FileSystem = java.lang.reflect.Proxy.newProxyInstance(
        FileSystem::class.java.classLoader, arrayOf(FileSystem::class.java)
    ) { proxy, method, args ->
        when (method.name) {
            "toString" -> "throwing"
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args?.getOrNull(0)
            else -> { thrown.incrementAndGet(); throw IllegalStateException("storage read failed") }
        }
    } as FileSystem
}
