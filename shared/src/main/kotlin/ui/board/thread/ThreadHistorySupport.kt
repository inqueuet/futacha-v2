package com.valoser.futacha.shared.ui.board.thread

internal enum class ThreadHistoryRefreshAvailability {
    Busy,
    Ready
}

internal fun resolveThreadHistoryRefreshAvailability(
    isHistoryRefreshing: Boolean
): ThreadHistoryRefreshAvailability {
    return if (isHistoryRefreshing) {
        ThreadHistoryRefreshAvailability.Busy
    } else {
        ThreadHistoryRefreshAvailability.Ready
    }
}

internal fun buildThreadHistoryRefreshSuccessMessage(): String = "履歴を更新しました"

internal fun buildThreadHistoryRefreshAlreadyRunningMessage(): String = "履歴更新はすでに実行中です"

internal fun buildThreadHistoryRefreshFailureMessage(error: Throwable): String {
    return com.valoser.futacha.shared.ui.historyRefreshFailureMessage(error)
}

