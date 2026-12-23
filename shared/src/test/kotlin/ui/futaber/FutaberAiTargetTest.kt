package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.ui.AI_DELETE_TARGET_CHANGED_MESSAGE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

/**
 * What a ふたばー風 AI command acts on: its board only from a board action's selector or its board keys (matched exactly),
 * and, once confirmed, only what its question showed.
 */
class FutaberAiTargetTest {
    private val may = BoardSummary("may-b", "may", "二次元裏", "https://may.2chan.net/b/futaba.php", "")
    private val img = BoardSummary("img-b", "img", "二次元裏", "https://img.2chan.net/b/futaba.php", "")
    private val boards = listOf(may, img)
    private fun context(board: BoardSummary? = may, thread: FutaberThreadRef? = null) = FutaberAiContext(
        boards = boards, history = emptyList(), currentBoard = board, currentThread = thread,
        historyRefreshAvailable = true, cookiesAvailable = true, savedThreadsAvailable = true, appVersion = "12.8"
    )
    private fun command(action: FutachaAiAction, vararg parameters: Pair<String, String>, source: String = "siri") =
        FutachaAiCommand(action, parameters.toMap(), source)

    /** A catalog mode change with a name, a query or a link changes the board on screen, never the one they hold. */
    @Test fun aCatalogModeChangeKeepsTheBoardOnScreen() {
        for (alias in listOf("name", "query", "q", "url", "link")) for (value in listOf("img", "im", img.url)) {
            val plan = assertIs<FutaberAiPlan.Run>(futaberAiPlan(command(FutachaAiAction.SetCatalogMode, "mode" to "new", alias to value), context(), enabled = true))
            assertEquals(FutaberAiEffect.SetCatalogMode(may, CatalogMode.New), plan.effect, "$alias=$value")
        }
    }

    /** A plan, said OK to when it asks first, as the screen does. */
    private fun planned(command: FutachaAiCommand, context: FutaberAiContext): FutaberAiPlan {
        val first = futaberAiPlan(command, context, enabled = true)
        return if (first is FutaberAiPlan.Confirm) futaberAiPlan(command, context, enabled = true, confirmedBy = first) else first
    }

    /**
     * A board name no board has is never the board on screen. Every action, with every board key: when naming another
     * board changes the plan, the action is about a board, and an unknown name fails (or, for a board action given an
     * address, offers to add that board). Both were null, and the plan went on on the board on screen. Counted.
     */
    @Test fun anUnknownBoardIsNeverTheBoardOnScreen() {
        val shown = FutaberThreadRef(may.id, "123", "今のスレ", "", 5)
        val base = arrayOf("word" to "w", "mode" to "new", "comment" to "本文", "threadId" to "123")
        val keys = listOf("board", "boardId", "board_id", "boardName", "board_name", "boardUrl", "board_url")
        var aboutABoard = 0
        // AddBoard's board keys are the board it adds, not one to find.
        for (action in FutachaAiAction.entries.filterNot { it == FutachaAiAction.AddBoard }) {
            val none = planned(command(action, *base), context(thread = shown))
            for (key in keys) {
                val named = planned(command(action, *base, key to img.id), context(thread = shown))
                if (named == none) continue
                aboutABoard++
                for (value in listOf("存在しない板", "zz", "https://zz.2chan.net/zz/futaba.php")) {
                    val plan = planned(command(action, *base, key to value), context(thread = shown))
                    val addsThatBoard = plan is FutaberAiPlan.Run && plan.effect is FutaberAiEffect.AddBoardAndOpen
                    if (!addsThatBoard) assertIs<FutaberAiPlan.Fail>(plan, "$action $key=$value went on without its board")
                }
            }
        }
        kotlin.test.assertTrue(aboutABoard > 40, "only $aboutABoard action and key pairs were about a board")
    }

    /**
     * A board key names its board exactly: part of a name is no board, and the command fails (it searched the board on
     * screen). A board action still matches part of one.
     */
    @Test fun aBoardKeyNamesItsBoardExactly() {
        assertIs<FutaberAiPlan.Fail>(futaberAiPlan(command(FutachaAiAction.SearchCatalog, "board" to "im", "query" to "x"), context(), enabled = true))
        val whole = assertIs<FutaberAiPlan.Run>(futaberAiPlan(command(FutachaAiAction.SearchCatalog, "board" to "img", "query" to "x"), context(), enabled = true))
        assertEquals(img, (whole.effect as FutaberAiEffect.CatalogCommand).board)
        val opened = assertIs<FutaberAiPlan.Run>(futaberAiPlan(command(FutachaAiAction.OpenBoard, "name" to "im"), context(), enabled = true))
        assertEquals(FutaberAiEffect.OpenBoard(img), opened.effect)
    }

    /** The thread on screen changes while the question is open: OK goes on only on the one it showed. */
    @Test fun aConfirmedDraftGoesOnOnlyOnTheThreadItShowed() {
        val shown = FutaberThreadRef(may.id, "123", "今のスレ", "", 5)
        val draft = command(FutachaAiAction.DraftReply, "comment" to "本文")
        val asked = assertIs<FutaberAiPlan.Confirm>(futaberAiPlan(draft, context(thread = shown), enabled = true))
        val moved = futaberAiPlan(draft, context(thread = FutaberThreadRef(may.id, "456", "別のスレ", "", 5)), enabled = true, confirmedBy = asked)
        assertEquals(FutaberAiPlan.Fail(AI_DELETE_TARGET_CHANGED_MESSAGE), moved)
        // A refresh of the same thread (its title or replies changed) is still the thread it showed.
        val refreshed = futaberAiPlan(draft, context(thread = shown.copy(title = "更新後", replyCount = 9)), enabled = true, confirmedBy = asked)
        assertIs<FutaberAiPlan.Run>(refreshed)
        // A new-thread draft on another board after the question.
        val build = command(FutachaAiAction.DraftThread, "comment" to "本文")
        val askedBuild = assertIs<FutaberAiPlan.Confirm>(futaberAiPlan(build, context(), enabled = true))
        assertNotEquals<FutaberAiPlan>(
            FutaberAiPlan.Fail(AI_DELETE_TARGET_CHANGED_MESSAGE),
            futaberAiPlan(build, context(), enabled = true, confirmedBy = askedBuild)
        )
        assertEquals(
            FutaberAiPlan.Fail(AI_DELETE_TARGET_CHANGED_MESSAGE),
            futaberAiPlan(build, context(board = img), enabled = true, confirmedBy = askedBuild)
        )
    }
}
