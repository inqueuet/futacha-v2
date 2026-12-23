package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.classic.toCompatHistoryEntry
import com.valoser.futacha.shared.network.BoardUrlResolver
import com.valoser.futacha.shared.network.RowsOfBoard
import com.valoser.futacha.shared.state.AppStateHistoryScrollUpdateRequest
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.HistoryOpenOutcome
import com.valoser.futacha.shared.state.HistoryOpenRequest
import com.valoser.futacha.shared.state.launchFinalHistoryScrollPersistence
import com.valoser.futacha.shared.state.launchHistoryScrollPersistence
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.safeEpochElapsedMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class FutachaHistoryMutationCallbacks(
    val onDismissHistoryEntry: (ThreadHistoryEntry) -> Unit,
    val onUpdateHistoryEntry: (ThreadHistoryEntry) -> Unit,
    val onClearHistory: () -> Unit
)

internal data class FutachaThreadMutationCallbacks(
    val onScrollPositionPersist: (String, Int, Int, String?) -> Unit,
    val onScrollPositionPersistImmediately: (String, Int, Int, String?) -> Unit
)

internal data class FutachaThreadHistoryContext(
    val title: String,
    val threadUrl: String,
    val replyCount: Int,
    val thumbnailUrl: String,
    /** False when the thread was opened without its title (from an address in a post): [title] is only a placeholder. */
    val titleKnown: Boolean = true
)

/** The history's deletes and changes a person asks for run on lasting work: leaving the screen never stops them half way. */
internal fun buildFutachaHistoryMutationCallbacks(
    work: LastingWork,
    /** Tells the person a change that failed. */
    tellFailure: (String) -> Unit,
    @com.valoser.futacha.shared.util.OutlivesTheScreen dismissHistoryEntry: suspend (ThreadHistoryEntry) -> Unit,
    updateHistoryEntry: suspend (ThreadHistoryEntry) -> Unit,
    /** Tells its own result, once it is known (the screens told a clear as they asked for it, also when the rows stayed). */
    @com.valoser.futacha.shared.util.OutlivesTheScreen clearHistory: suspend () -> Unit
): FutachaHistoryMutationCallbacks {
    return FutachaHistoryMutationCallbacks(
        onDismissHistoryEntry = { entry ->
            work.launch { runHistoryMutationTellingFailure("dismiss", tellFailure) { dismissHistoryEntry(entry) } }
        },
        onUpdateHistoryEntry = { entry ->
            work.launch { runHistoryMutationTellingFailure("update", tellFailure) { updateHistoryEntry(entry) } }
        },
        onClearHistory = {
            work.launch { runHistoryMutationTellingFailure("clear", tellFailure) { clearHistory() } }
        }
    )
}

/** What the person is told once the whole history is gone. */
internal const val HISTORY_CLEARED_NOTICE = "履歴を一括削除しました"

/** What the person is told when a change of the history failed. */
internal const val HISTORY_CHANGE_FAILED_NOTICE = "履歴を変更できませんでした"

/**
 * [block] with a failure other than a cancellation told and logged, not thrown: these run without a handler, so a storage
 * failure closed the app; only logged, a deletion that failed looked like a press that did nothing.
 */
@Suppress("TooGenericExceptionCaught") // any storage failure; a cancellation is rethrown
internal suspend fun runHistoryMutationTellingFailure(action: String, tellFailure: (String) -> Unit, block: suspend () -> Unit) {
    try {
        block()
    } catch (error: Exception) {
        if (error is kotlinx.coroutines.CancellationException) throw error
        Logger.e("FutachaAppHistory", "History $action failed", error)
        tellFailure(HISTORY_CHANGE_FAILED_NOTICE)
    }
}

internal fun buildFutachaThreadMutationCallbacks(
    coroutineScope: CoroutineScope,
    stateStore: AppStateStore,
    board: BoardSummary,
    historyContext: FutachaThreadHistoryContext
): FutachaThreadMutationCallbacks {
    return FutachaThreadMutationCallbacks(
        onScrollPositionPersist = { threadId, index, offset, postId ->
            coroutineScope.launchHistoryScrollPersistence {
                persistFutachaThreadScrollPosition(
                    stateStore = stateStore,
                    threadId = threadId,
                    index = index,
                    offset = offset,
                    postId = postId,
                    board = board,
                    context = historyContext
                )
            }
        },
        onScrollPositionPersistImmediately = { threadId, index, offset, postId ->
            // Called from the thread screen's dispose path while the UI scope is being
            // cancelled; the final save must still run (D11).
            coroutineScope.launchFinalHistoryScrollPersistence {
                persistFutachaThreadScrollPositionImmediately(
                    stateStore = stateStore,
                    threadId = threadId,
                    index = index,
                    offset = offset,
                    postId = postId,
                    board = board,
                    context = historyContext
                )
            }
        }
    )
}

internal fun buildFutachaThreadHistoryContext(
    board: BoardSummary,
    navigationState: FutachaNavigationState
): FutachaThreadHistoryContext {
    return FutachaThreadHistoryContext(
        title = navigationState.selectedThreadTitle ?: "無題",
        titleKnown = navigationState.selectedThreadTitle != null,
        threadUrl = navigationState.selectedThreadUrl ?: board.url,
        replyCount = navigationState.selectedThreadReplies ?: 0,
        thumbnailUrl = navigationState.selectedThreadThumbnailUrl.orEmpty()
    )
}

internal fun findFutachaVisitedHistoryEntry(
    history: List<ThreadHistoryEntry>,
    threadId: String,
    boardId: String,
    boardUrl: String
): ThreadHistoryEntry? {
    val rows = RowsOfBoard(boardId, boardUrl)
    return history.firstOrNull { historyEntry ->
        historyEntry.threadId == threadId && rows.has(historyEntry)
    }
}

internal fun shouldSkipFutachaVisitedHistoryUpdate(
    existingEntry: ThreadHistoryEntry?,
    boardId: String,
    currentTimeMillis: Long,
    minimumIntervalMillis: Long = 0L
): Boolean {
    return existingEntry != null &&
        existingEntry.boardId == boardId &&
        minimumIntervalMillis > 0L &&
        currentTimeMillis >= existingEntry.lastVisitedEpochMillis &&
        safeEpochElapsedMillis(currentTimeMillis, existingEntry.lastVisitedEpochMillis) < minimumIntervalMillis
}

internal fun buildFutachaVisitedHistoryEntry(
    threadId: String,
    board: BoardSummary,
    context: FutachaThreadHistoryContext,
    currentTimeMillis: Long,
    existingEntry: ThreadHistoryEntry?
): ThreadHistoryEntry {
    return ThreadHistoryEntry(
        threadId = threadId,
        boardId = board.id,
        // A thread opened without its title keeps the title it already has in the history (re-audit M34: a failed load
        // of a thread opened from an address wrote "無題" over it).
        title = if (context.titleKnown) context.title else existingEntry?.title?.takeIf { it.isNotBlank() } ?: context.title,
        titleImageUrl = context.thumbnailUrl,
        boardName = board.name,
        boardUrl = context.threadUrl,
        lastVisitedEpochMillis = currentTimeMillis,
        lastConfirmedAliveEpochMillis = existingEntry?.lastConfirmedAliveEpochMillis,
        replyCount = context.replyCount,
        lastReadItemIndex = existingEntry?.lastReadItemIndex ?: 0,
        lastReadItemOffset = existingEntry?.lastReadItemOffset ?: 0,
        hasAutoSave = existingEntry?.hasAutoSave ?: false,
        isAutoRefreshDisabled = existingEntry?.isAutoRefreshDisabled ?: false,
        hasSelfPost = existingEntry?.hasSelfPost ?: false,
        lastSelfPostEpochMillis = existingEntry?.lastSelfPostEpochMillis
    )
}

internal suspend fun recordFutachaVisitedThread(
    stateStore: AppStateStore,
    history: List<ThreadHistoryEntry>,
    threadId: String,
    board: BoardSummary,
    context: FutachaThreadHistoryContext,
    currentTimeMillis: Long,
    /** Asked when the thread's screen appeared ([AppStateStore.askHistoryOpen]); a deletion made since then wins. */
    request: HistoryOpenRequest,
    minimumIntervalMillis: Long = 0L
): Boolean {
    // A saved thread played without its board: such a row can be neither opened nor refreshed (L29).
    if (com.valoser.futacha.shared.model.isSavedThreadPlaceholderUrl(board.url)) return false
    val existingEntry = findFutachaVisitedHistoryEntry(
        history = history,
        threadId = threadId,
        boardId = board.id,
        boardUrl = context.threadUrl
    )
    if (
        shouldSkipFutachaVisitedHistoryUpdate(
            existingEntry = existingEntry,
            boardId = board.id,
            currentTimeMillis = currentTimeMillis,
            minimumIntervalMillis = minimumIntervalMillis
        )
    ) {
        return false
    }
    val outcome = stateStore.prependOrReplaceHistoryEntry(
        buildFutachaVisitedHistoryEntry(
            threadId = threadId,
            board = board,
            context = context,
            currentTimeMillis = currentTimeMillis,
            existingEntry = existingEntry
        ),
        request
    )
    return outcome == HistoryOpenOutcome.Saved
}

internal suspend fun persistFutachaThreadScrollPosition(
    stateStore: AppStateStore,
    threadId: String,
    index: Int,
    offset: Int,
    postId: String?,
    board: BoardSummary,
    context: FutachaThreadHistoryContext
) {
    stateStore.updateHistoryScrollPosition(
        AppStateHistoryScrollUpdateRequest(
            threadId = threadId,
            index = index,
            offset = offset,
            postId = postId,
            boardId = board.id,
            title = context.title,
            titleImageUrl = context.thumbnailUrl,
            boardName = board.name,
            boardUrl = context.threadUrl,
            replyCount = context.replyCount
        )
    )
}

internal suspend fun persistFutachaThreadScrollPositionImmediately(
    stateStore: AppStateStore,
    threadId: String,
    index: Int,
    offset: Int,
    postId: String?,
    board: BoardSummary,
    context: FutachaThreadHistoryContext
) {
    stateStore.updateHistoryScrollPositionImmediately(
        AppStateHistoryScrollUpdateRequest(
            threadId = threadId,
            index = index,
            offset = offset,
            postId = postId,
            boardId = board.id,
            title = context.title,
            titleImageUrl = context.thumbnailUrl,
            boardName = board.name,
            boardUrl = context.threadUrl,
            replyCount = context.replyCount,
            forcePersist = true
        )
    )
}

internal fun resolveHistoryEntryBoardId(entry: ThreadHistoryEntry): String? {
    val resolvedBoardId = entry.boardId
        .ifBlank { runCatching { BoardUrlResolver.resolveBoardSlug(entry.boardUrl) }.getOrDefault("") }
        .ifBlank { "" }
    return resolvedBoardId.ifBlank { null }
}

/**
 * Every AppState history row whose shared-history address is [canonicalUrl] (audit F7): the AppState history can hold one
 * thread under two board ids (a row imported with the address-derived key and the board's own id), and deleting only
 * the first one left the other in the AppState modes. The history holds up to 20,000 rows, each converted to compare:
 * searched away from the caller, the screen's thread.
 */
internal suspend fun findModernHistoryEntriesFor(
    history: List<ThreadHistoryEntry>,
    canonicalUrl: String
): List<ThreadHistoryEntry> = withContext(AppDispatchers.parsing) {
    history.filter { it.toCompatHistoryEntry()?.canonicalUrl == canonicalUrl }
}
