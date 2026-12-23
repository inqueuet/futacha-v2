package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.network.registeredBoardOf
import com.valoser.futacha.shared.ui.board.RegisteredThreadNavigation

private val FUTACHA_NAVIGATION_THREAD_URL_REGEX = Regex("""/res/\p{Nd}+\.html?""", RegexOption.IGNORE_CASE)

internal fun resolveHistoryEntrySelection(
    entry: ThreadHistoryEntry,
    boards: List<BoardSummary>
): FutachaThreadSelection? {
    val targetBoard = registeredBoardOf(entry.boardId, entry.boardName, entry.boardUrl, boards)

    return targetBoard?.let { board ->
        FutachaThreadSelection(
            boardId = board.id,
            boardName = board.name,
            threadId = entry.threadId,
            threadTitle = entry.title,
            threadReplies = entry.replyCount,
            threadThumbnailUrl = entry.titleImageUrl,
            threadUrl = entry.boardUrl.takeIf { url ->
                FUTACHA_NAVIGATION_THREAD_URL_REGEX.containsMatchIn(url)
            }
        )
    }
}

/** [boardUrl] is the address the save itself holds; null when no registered board has it. */
internal fun resolveSavedThreadSelection(
    thread: SavedThread,
    boardUrl: String,
    boards: List<BoardSummary>
): FutachaThreadSelection? {
    val targetBoard = registeredBoardOf(thread.boardId, thread.boardName, boardUrl, boards) ?: return null
    return FutachaThreadSelection(
        boardId = targetBoard.id,
        boardName = targetBoard.name,
        threadId = thread.threadId,
        threadTitle = thread.title,
        threadReplies = thread.postCount,
        threadThumbnailUrl = null,
        threadUrl = null,
        isSavedThreadsVisible = true
    )
}

internal fun shouldApplyRegisteredThreadNavigation(
    currentBoardId: String?,
    currentThreadId: String?,
    currentThreadUrl: String?,
    target: RegisteredThreadNavigation
): Boolean {
    return !(currentBoardId == target.board.id &&
        currentThreadId == target.threadId &&
        currentThreadUrl == target.threadUrl)
}

internal fun isSelectedBoardStillMissing(
    selectedBoardId: String?,
    missingBoardId: String,
    boards: List<BoardSummary>
): Boolean {
    return selectedBoardId == missingBoardId && boards.none { it.id == missingBoardId }
}

internal fun resolveMissingBoardRecoveryState(
    state: FutachaNavigationState,
    missingBoardId: String,
    boards: List<BoardSummary>
): FutachaNavigationState? {
    if (!isSelectedBoardStillMissing(state.selectedBoardId, missingBoardId, boards)) {
        return null
    }
    return clearFutachaThreadSelection(
        state = state,
        clearBoardSelection = true
    )
}
