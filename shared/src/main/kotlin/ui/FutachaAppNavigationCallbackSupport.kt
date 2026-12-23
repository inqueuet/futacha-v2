package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.ui.board.resolveRegisteredThreadNavigation

internal data class FutachaNavigationCallbacks(
    val onHistoryEntrySelected: (ThreadHistoryEntry) -> Unit,
    /** The save, and the board address it holds. */
    val onSavedThreadSelected: (SavedThread, String) -> Unit,
    val onCatalogThreadSelected: (
        threadId: String,
        title: String?,
        replies: Int?,
        thumbnailUrl: String?,
        threadUrl: String?
    ) -> Unit,
    val onSavedThreadsDismissed: () -> Unit,
    val onBoardSelectionCleared: () -> Unit,
    val onThreadDismissed: () -> Unit,
    val onRegisteredThreadUrlClick: (String) -> Boolean
)

internal fun buildFutachaNavigationCallbacks(
    currentBoards: () -> List<BoardSummary>,
    currentNavigationState: () -> FutachaNavigationState,
    setNavigationState: (FutachaNavigationState) -> Unit,
    /** Called when the target board is not registered in ふたちゃ (history entries carry the entry). */
    onUnregisteredBoard: (FutachaUnregisteredBoardRequest) -> Unit = {}
): FutachaNavigationCallbacks {
    return FutachaNavigationCallbacks(
        onHistoryEntrySelected = { entry ->
            val selection = resolveHistoryEntrySelection(entry, currentBoards())
            if (selection != null) {
                setNavigationState(
                    applyFutachaThreadSelection(currentNavigationState(), selection)
                )
            } else {
                onUnregisteredBoard(FutachaUnregisteredBoardRequest(entry.boardName, entry))
            }
        },
        onSavedThreadSelected = { thread, boardUrl ->
            val selection = resolveSavedThreadSelection(thread, boardUrl, currentBoards())
            if (selection != null) {
                setNavigationState(
                    selectSavedThread(currentNavigationState(), selection)
                )
            } else {
                onUnregisteredBoard(FutachaUnregisteredBoardRequest(thread.boardName))
            }
        },
        onCatalogThreadSelected = { threadId, title, replies, thumbnailUrl, threadUrl ->
            setNavigationState(
                selectCatalogThread(
                    state = currentNavigationState(),
                    threadId = threadId,
                    title = title,
                    replies = replies,
                    thumbnailUrl = thumbnailUrl,
                    threadUrl = threadUrl
                )
            )
        },
        onSavedThreadsDismissed = {
            setNavigationState(dismissSavedThreads(currentNavigationState()))
        },
        onBoardSelectionCleared = {
            setNavigationState(
                clearFutachaThreadSelection(
                    state = currentNavigationState(),
                    clearBoardSelection = true
                )
            )
        },
        onThreadDismissed = {
            val state = currentNavigationState()
            setNavigationState(
                clearFutachaThreadSelection(
                    state = state,
                    clearBoardSelection = state.isSavedThreadsVisible || state.selectedMixId != null
                )
            )
        },
        onRegisteredThreadUrlClick = { url ->
            val target = resolveRegisteredThreadNavigation(url, currentBoards())
            if (target == null) {
                false
            } else {
                val navigationState = currentNavigationState()
                if (
                    shouldApplyRegisteredThreadNavigation(
                        currentBoardId = navigationState.selectedBoardId,
                        currentThreadId = navigationState.selectedThreadId,
                        currentThreadUrl = navigationState.selectedThreadUrl,
                        target = target
                    )
                ) {
                    setNavigationState(applyRegisteredThreadNavigation(navigationState, target))
                }
                true
            }
        }
    )
}

internal fun buildFutachaUnregisteredBoardMessage(boardName: String): String {
    val label = boardName.trim().takeIf { it.isNotEmpty() }?.let { "「$it」" } ?: "この板"
    return "${label}はふたちゃに登録されていないため開けません。板一覧に追加するか、としあき(仮)モードで開いてください。"
}
