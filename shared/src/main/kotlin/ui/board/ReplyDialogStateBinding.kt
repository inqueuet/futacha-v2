package com.valoser.futacha.shared.ui.board
import com.valoser.futacha.shared.ui.board.thread.ThreadReplyDialogState



internal data class ThreadReplyDialogStateBinding(
    val currentState: () -> ThreadReplyDialogState,
    val setState: (ThreadReplyDialogState) -> Unit
)
