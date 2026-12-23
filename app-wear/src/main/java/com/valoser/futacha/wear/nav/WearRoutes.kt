package com.valoser.futacha.wear.nav

import android.net.Uri
import com.valoser.futacha.shared.watch.WatchBoard
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.wear.sync.newReplyKey
import com.valoser.futacha.wear.sync.watchNewReplyKey

/** The watch app's navigation routes (Phase 9, 9-2). Arguments are [Uri.encode]d: board URLs hold `/` and `?`. */
internal object WearRoutes {
    const val HOME = "home"
    const val ARG_BOARD_ID = "boardId"
    const val ARG_BOARD_URL = "boardUrl"
    const val ARG_THREAD_ID = "threadId"
    const val BOARD = "board/{$ARG_BOARD_ID}"
    const val THREAD = "thread/{$ARG_BOARD_URL}/{$ARG_THREAD_ID}"
    const val WATCH_LIST = "watch_list"

    fun board(boardId: String): String = "board/${Uri.encode(boardId)}"

    fun thread(boardUrl: String, threadId: String): String =
        "thread/${Uri.encode(boardUrl)}/${Uri.encode(threadId)}"
}

internal fun WatchSnapshot.findBoard(boardId: String?): WatchBoard? = boards.firstOrNull { it.id == boardId }

/** The thread a page was opened for, whichever form of its board's address the snapshot names it by now. */
internal fun WatchSnapshot.findThread(boardUrl: String?, threadId: String?): WatchThreadSummary? {
    if (boardUrl == null || threadId == null) return null
    val key = watchNewReplyKey(boardUrl, threadId)
    return threads.firstOrNull { it.newReplyKey() == key }
}
