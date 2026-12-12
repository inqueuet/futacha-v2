package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.ui.board.boards.BoardManagementMenuAction
import com.valoser.futacha.shared.ui.board.boards.applyBoardListUpdate
import com.valoser.futacha.shared.ui.board.boards.createCustomBoardSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async

internal data class FutachaBoardScreenCallbackInputs(
    val currentNavigationState: () -> FutachaNavigationState,
    val setNavigationState: (FutachaNavigationState) -> Unit,
    /** True when the change is saved (a change that leaves the list as it was counts as saved). */
    val updateBoards: suspend ((List<BoardSummary>) -> List<BoardSummary>) -> Boolean
)

internal data class FutachaBoardScreenCallbacks(
    val onBoardSelected: (BoardSummary) -> Unit,
    val onAddBoard: suspend (String, String) -> Boolean,
    val onMenuAction: (BoardManagementMenuAction) -> Unit,
    val onBoardDeleted: suspend (BoardSummary) -> Boolean,
    val onBoardsReordered: suspend (List<BoardSummary>) -> Boolean
)

internal fun buildFutachaBoardScreenCallbacks(
    coroutineScope: CoroutineScope,
    inputs: FutachaBoardScreenCallbackInputs
): FutachaBoardScreenCallbacks {
    return FutachaBoardScreenCallbacks(
        onBoardSelected = { board ->
            inputs.setNavigationState(selectFutachaBoard(inputs.currentNavigationState(), board.id))
        },
        onAddBoard = { name, url ->
            awaitFutachaBoardSave(coroutineScope) {
                val normalizedUrl = normalizeBoardUrl(url)
                inputs.updateBoards { boards ->
                    if (boards.any { it.url.equals(normalizedUrl, ignoreCase = true) }) {
                        boards
                    } else {
                        boards + createCustomBoardSummary(
                            name = name,
                            url = normalizedUrl,
                            existingBoards = boards
                        )
                    }
                }
            }
        },
        onMenuAction = { action ->
            if (action == BoardManagementMenuAction.SAVED_THREADS) {
                inputs.setNavigationState(
                    inputs.currentNavigationState().copy(isSavedThreadsVisible = true)
                )
            }
        },
        onBoardDeleted = { board ->
            awaitFutachaBoardSave(coroutineScope) {
                inputs.updateBoards { boards ->
                    boards.filter { it.id != board.id }
                }
            }
        },
        onBoardsReordered = { reorderedBoards ->
            awaitFutachaBoardSave(coroutineScope) {
                // Applied to the latest stored list, not the one the screen showed (U-3).
                inputs.updateBoards { latest -> applyBoardListUpdate(latest, reorderedBoards) }
            }
        }
    )
}

/**
 * Runs [save] in the app's [coroutineScope] (leaving the screen does not cut a save short) and waits for whether it
 * was saved, so the screen says 「追加しました」 only for a board that is.
 */
/** Runs [save] in the app's scope (it goes on when the screen that asked leaves) and returns its result. */
internal suspend fun awaitFutachaBoardSave(coroutineScope: CoroutineScope, save: suspend () -> Boolean): Boolean =
    coroutineScope.async(start = CoroutineStart.UNDISPATCHED) { save() }.await()
