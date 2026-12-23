package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.ui.board.boards.BOARD_MANAGEMENT_ADD_NOT_SAVED_MESSAGE
import com.valoser.futacha.shared.ui.board.boards.BOARD_MANAGEMENT_DELETE_NOT_SAVED_MESSAGE
import com.valoser.futacha.shared.ui.board.boards.BOARD_MANAGEMENT_ORDER_NOT_SAVED_MESSAGE
import com.valoser.futacha.shared.ui.board.boards.BoardManagementBoardInteractionInputs
import com.valoser.futacha.shared.ui.board.boards.BoardManagementHistoryInteractionInputs
import com.valoser.futacha.shared.ui.board.boards.BoardManagementInteractionBindingsBundle
import com.valoser.futacha.shared.ui.board.boards.BoardManagementOverlayInteractionInputs
import com.valoser.futacha.shared.ui.board.boards.BoardManagementOverlayState
import com.valoser.futacha.shared.ui.board.boards.BoardManagementStateInteractionInputs
import com.valoser.futacha.shared.ui.board.boards.buildBoardManagementAddBoardSuccessMessage
import com.valoser.futacha.shared.ui.board.boards.buildBoardManagementBulkAddPartlySavedMessage
import com.valoser.futacha.shared.ui.board.boards.buildBoardManagementDeleteBoardSuccessMessage
import com.valoser.futacha.shared.ui.board.boards.buildBoardManagementInteractionBindingsBundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** futacha's board screen says a board was added, deleted or moved only when the store saved it. */
class FutachaBoardSaveFailureTest {
    private fun board(id: String) =
        BoardSummary(id = id, name = id, category = "", url = "https://may.2chan.net/$id/futaba.php", description = "")

    /** The real screen bindings over the real app callbacks and a real store whose board writes [storage] decides. */
    private class Harness(scope: CoroutineScope, val store: AppStateStore) {
        val messages = mutableListOf<String>()
        var navigation = FutachaNavigationState(selectedBoardId = "a")
        val app = buildFutachaBoardScreenCallbacks(
            coroutineScope = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(scope),
            inputs = FutachaBoardScreenCallbackInputs(
                currentNavigationState = { navigation },
                setNavigationState = { navigation = it },
                updateBoards = store::updateBoards
            )
        )
        val screen: BoardManagementInteractionBindingsBundle = buildBoardManagementInteractionBindingsBundle(
            lastingWork = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(scope),
            historyInputs = BoardManagementHistoryInteractionInputs(
                coroutineScope = scope, closeDrawer = {}, openDrawer = {}, onExternalMenuAction = {},
                onHistoryEntrySelected = {}, onHistoryRefresh = {}, onHistoryCleared = {}, showSnackbar = { messages += it }
            ),
            stateInputs = BoardManagementStateInteractionInputs(
                currentIsDeleteMode = { false }, currentIsReorderMode = { true }, currentIsHistoryRefreshing = { false },
                setIsDeleteMode = {}, setIsReorderMode = {}, setIsHistoryRefreshing = {},
                currentIsMenuExpanded = { false }, setIsMenuExpanded = {}
            ),
            overlayInputs = BoardManagementOverlayInteractionInputs(
                currentOverlayState = { BoardManagementOverlayState() }, setOverlayState = {}, hasCookieRepository = false
            ),
            boardInputs = BoardManagementBoardInteractionInputs(
                onAddBoard = app.onAddBoard, onBoardDeleted = app.onBoardDeleted, onBoardSelected = app.onBoardSelected,
                onBoardsReordered = app.onBoardsReordered
            )
        )
    }

    private suspend fun harness(scope: CoroutineScope, failWrites: Boolean): Pair<Harness, FakePlatformStateStorage> {
        val storage = FakePlatformStateStorage()
        val store = AppStateStore(storage)
        store.setBoards(listOf(board("a"), board("b")))
        storage.failBoardsUpdate = failWrites
        return Harness(scope, store) to storage
    }

    // Waits for the saves and notices launched in the test's scope to finish (a fixed number of yields did not, when a
    // save hopped to another thread), with a limit so a save that never ends fails the test instead of hanging it.
    private suspend fun settle() = kotlinx.coroutines.withTimeout(10_000) {
        val self = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!
        val job = self.parent!!
        while (true) {
            val running = job.children.filter { it.isActive && it != self }.toList()
            if (running.isEmpty()) break
            running.forEach { it.join() }
        }
    }

    @Test fun anAddThatIsNotSavedSaysSoAndNotThatItWasAdded() = runBlocking {
        val (h, _) = harness(this, failWrites = true)
        assertFalse(h.app.onAddBoard("c", "https://may.2chan.net/c/futaba.php"))
        h.screen.dialogCallbacks.onAddBoardSubmitted("c", "https://may.2chan.net/c/futaba.php")
        settle()
        assertEquals(listOf(BOARD_MANAGEMENT_ADD_NOT_SAVED_MESSAGE), h.messages)
        assertEquals(listOf("a", "b"), h.store.boards.first().map { it.id })
    }

    @Test fun aSavedAddStillSaysItWasAdded() = runBlocking {
        val (h, _) = harness(this, failWrites = false)
        h.screen.dialogCallbacks.onAddBoardSubmitted("c", "https://may.2chan.net/c/futaba.php")
        settle()
        assertEquals(listOf(buildBoardManagementAddBoardSuccessMessage("c")), h.messages)
        // A board already there changes nothing and is still a success.
        assertTrue(h.app.onAddBoard("again", "https://may.2chan.net/a/futaba.php"))
    }

    @Test fun aBulkAddWithBoardsNotSavedSaysHowManyWereNot() = runBlocking {
        val (h, _) = harness(this, failWrites = true)
        h.screen.dialogCallbacks.onAddBoardsSubmitted(listOf("c" to "https://may.2chan.net/c/futaba.php", "d" to "https://may.2chan.net/d/futaba.php"))
        settle()
        assertEquals(listOf(buildBoardManagementBulkAddPartlySavedMessage(0, 2)), h.messages)
    }

    /** A deletion that is not saved says so, and the board stays open. */
    @Test fun aDeletionThatIsNotSavedSaysSoAndKeepsTheBoardOpen() = runBlocking {
        val (h, _) = harness(this, failWrites = true)
        h.screen.dialogCallbacks.onDeleteBoardConfirmed(board("a"))
        settle()
        assertEquals(listOf(BOARD_MANAGEMENT_DELETE_NOT_SAVED_MESSAGE), h.messages)
        assertEquals("a", h.navigation.selectedBoardId)
        assertEquals(listOf("a", "b"), h.store.boards.first().map { it.id })
    }

    @Test fun aSavedDeletionStillSaysItWasDeleted() = runBlocking {
        val (h, _) = harness(this, failWrites = false)
        h.screen.dialogCallbacks.onDeleteBoardConfirmed(board("b"))
        settle()
        assertEquals(listOf(buildBoardManagementDeleteBoardSuccessMessage(board("b"))), h.messages)
    }

    @Test fun aMoveThatIsNotSavedSaysSo() = runBlocking {
        val (h, _) = harness(this, failWrites = true)
        val shown = h.store.boards.first()
        h.screen.boardListCallbacks.onMoveDown(shown, 0)
        settle()
        assertEquals(listOf(BOARD_MANAGEMENT_ORDER_NOT_SAVED_MESSAGE), h.messages)
        assertEquals(listOf("a", "b"), h.store.boards.first().map { it.id })
    }
}
