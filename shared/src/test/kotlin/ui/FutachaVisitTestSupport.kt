package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateStore

/** [recordFutachaVisitedThread] with its open asked at once, for tests that are not about the time between the two. */
internal suspend fun recordFutachaVisitedThreadNow(
    stateStore: AppStateStore,
    history: List<ThreadHistoryEntry>,
    threadId: String,
    board: BoardSummary,
    context: FutachaThreadHistoryContext,
    currentTimeMillis: Long,
    minimumIntervalMillis: Long = 0L
): Boolean = recordFutachaVisitedThread(
    stateStore = stateStore,
    history = history,
    threadId = threadId,
    board = board,
    context = context,
    currentTimeMillis = currentTimeMillis,
    request = stateStore.askHistoryOpen(threadId, board.id, context.threadUrl),
    minimumIntervalMillis = minimumIntervalMillis
)
