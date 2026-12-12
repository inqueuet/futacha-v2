package com.valoser.futacha.shared.ui.board.thread

internal fun resolveInitialThreadSummaryUiState(
    shouldShowThreadSummary: Boolean
): ThreadSummaryUiState? {
    return if (shouldShowThreadSummary) {
        ThreadSummaryUiState.Loading
    } else {
        null
    }
}
