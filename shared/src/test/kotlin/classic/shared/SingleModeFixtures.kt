package com.valoser.futacha.shared.classic.shared

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import java.nio.file.Files

/*
 * What the characterization tests of D-B0 (docs/futaber-evolution-data-2026-10-31.md §5) run on: the two stores each mode
 * writes (the compatibility store as the desktop and iOS keep it, in a temporary folder, and AppState in memory), three
 * boards and small thread pages. Each test uses one mode only and fixes what that mode stores and shows today, so that the
 * batches sharing the data can show a mode used alone is unchanged.
 */

internal object SingleMode {
    val may = BoardSummary("b", "may", "", "https://may.2chan.net/b/futaba.php", "")
    val img = BoardSummary("img", "img", "", "https://img.2chan.net/b/futaba.php", "")
    val tutorial = BoardSummary("t", "チュートリアル", "", "https://www.example.com/t/futaba.php", "")
    val boards = listOf(may, img, tutorial)

    fun threadUrl(board: BoardSummary, threadId: String): String =
        "${SharedKeys.board(board).canonicalBoardUrl}res/$threadId.htm"

    /** A tab of [board]'s thread as the compatibility store keeps it. */
    fun tab(board: BoardSummary, threadId: String, insertedAt: Long, replyCount: Int = 0, favorite: Boolean = false): ClassicTab {
        val url = threadUrl(board, threadId)
        return ClassicTab(
            compatTabKey(url), url, url, compatBoardKey(SharedKeys.board(board).canonicalBoardUrl!!), board.name, threadId,
            "スレ$threadId", replyCount = replyCount, checkedReplyCount = replyCount, favorite = favorite,
            insertedAtEpochMillis = insertedAt, contentUpdatedAtEpochMillis = insertedAt
        )
    }

    fun post(id: String, body: String, posterId: String? = null, author: String? = "としあき") = Post(
        id = id, author = author, subject = null, timestamp = "26/11/01(日)12:00:00", posterId = posterId,
        messageHtml = body, imageUrl = null, thumbnailUrl = null
    )

    fun page(threadId: String, posts: List<Post>) = ThreadPage(threadId, "may", null, null, posts)

    /** Runs [block] with an empty compatibility store holding [boards] (official ones) and an empty AppState. */
    const val FIXTURE_NOW_MILLIS = 1_000_000L

    fun withStores(
        boards: List<BoardSummary> = this.boards,
        /** 12-S3: the AppState history's store; null keeps the old single preference. */
        historyStore: AppStateHistoryStore? = null,
        block: suspend (compat: AndroidCompatibilityStore, state: AppStateStore) -> Unit
    ) = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-single-mode").toFile()
        var routed: AndroidCompatibilityStore? = null
        val state = BoardRouteForTest.appStateStore(historyStore) { checkNotNull(routed) }
        try {
            // The tests write small, made-up times (closeTabs at 100, 5, ...). The Android store sweeps closed-tab
            // records older than 24 hours by its own clock, so its clock follows the same made-up timeline.
            val compat = androidCompatibilityStore(JvmFileSystem(root), nowMillis = { FIXTURE_NOW_MILLIS })
            compat.initialize()
            routed = compat
            BoardRouteForTest.started(state, compat)
            compat.importModernBoards(boards.filter { SharedKeys.board(it).isOfficial })
            state.setBoards(boards)
            block(compat, state)
        } finally {
            state.close()
            root.deleteRecursively()
        }
    }
}
