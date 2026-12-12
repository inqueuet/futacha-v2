package com.valoser.futacha.shared.ui.board.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtOpened
import com.valoser.futacha.shared.ui.board.ScreenContract
import com.valoser.futacha.shared.ui.board.ScreenHistoryCallbacks
import com.valoser.futacha.shared.ui.board.ThreadScreenDependencies
import com.valoser.futacha.shared.ui.board.history
import com.valoser.futacha.shared.ui.board.historyCallbacks

/**
 * An opened MHT file shown in ふたちゃ's own thread screen. It is a read-only copy: the screen writes no
 * history, no tab, no shared snapshot and no auto-save, and does not go to the network for the thread.
 */
@Composable
internal fun FutachaMhtViewer(
    board: BoardSummary,
    opened: FutaberMhtOpened,
    screenContract: ScreenContract,
    dependencies: ThreadScreenDependencies,
    onBack: () -> Unit
) {
    val thread = opened.thread
    key(board.id, thread.threadId, thread.title) {
        CompositionLocalProvider(LocalFutachaStaticThreadView provides true) {
            ThreadScreen(
                board = board,
                screenContract = screenContract.copy(history = emptyList(), historyCallbacks = ScreenHistoryCallbacks()),
                threadId = thread.threadId,
                threadTitle = thread.title,
                initialReplyCount = opened.page.posts.size,
                onBack = onBack,
                dependencies = dependencies
            )
        }
    }
}
