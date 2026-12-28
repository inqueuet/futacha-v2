package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.mergeCompatCatalogTab
import com.valoser.futacha.shared.classic.mergeCompatHistoryEntry
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.ui.board.thread.ThreadUiState
import com.valoser.futacha.shared.ui.board.thread.ReadAloudStatus
import com.valoser.futacha.shared.ui.board.thread.buildThreadScreenDerivedUiState
import com.valoser.futacha.shared.ui.ftutter.ftutterThreadTitle
import com.valoser.futacha.shared.ui.futaber.buildFutaberOpenHistoryEntry
import com.valoser.futacha.shared.ui.futaber.toFutaberThreadRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A thread found by one of its replies is never named by that reply, nor loses the name it is known by, in any mode. */
class PostSearchTitleTest {
    private val opening = "スレの一行目"
    private val reply = "途中のレス"
    private val board = BoardSummary("may_b", "二次元裏", "", "https://may.2chan.net/b/", "")
    private val first = Post(id = "100", author = null, subject = "無念", timestamp = "", messageHtml = "$opening<br>二行目", imageUrl = null, thumbnailUrl = null)

    private fun found(openingPost: Boolean) = FutabaServerSearchResult.of(
        "100", "https://may.2chan.net/b/res/100.htm", if (openingPost) "100" else "105", openingPost,
        if (openingPost) "\n$opening\n二行目" else reply, "", "https://may.2chan.net/b/thumb/1s.jpg"
    ).thread

    private fun tab(title: String) = ClassicTab(
        key = "k", canonicalUrl = "u", originalUrl = "u", boardKey = "b", boardName = "二次元裏", threadNo = "100", title = title,
        insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 1
    )

    private fun row(title: String, at: Long) = ClassicHistoryEntry(
        canonicalUrl = "u", originalUrl = "u", boardKey = "b", boardName = "二次元裏", threadNo = "100", title = title,
        contentUpdatedAtEpochMillis = at, lastVisitedEpochMillis = at
    )

    @Test fun onlyTheOpeningPostNamesTheThread() {
        assertEquals(opening, found(true).title)
        assertEquals("https://may.2chan.net/b/thumb/1s.jpg", found(true).thumbnailUrl)
        assertNull(found(false).title)
        assertNull(found(false).thumbnailUrl)
        val html = """<script>var ret={"res":{"100":{"resto":0,"com":"$opening<br>二行目"},"105":{"resto":100,"com":"$reply"}}};</script><div id="searchResult"></div>"""
        assertEquals(listOf(opening, null), parseFutabaServerSearch(html, board.url).map { it.thread.title })
    }

    @Test fun aThreadAlreadyKnownKeepsItsNameInEveryMode() {
        listOf("No.100", "(無題)", "").forEach { standIn ->
            assertEquals(opening, mergeCompatCatalogTab(tab(opening), tab(standIn), true).title, standIn)
            assertEquals(opening, mergeCompatHistoryEntry(row(standIn, 2), row(opening, 1), recordVisit = true).title, standIn)
        }
        assertEquals("新しい題名", mergeCompatCatalogTab(tab(opening), tab("新しい題名"), true).title)
        assertEquals("新しい題名", mergeCompatHistoryEntry(row("新しい題名", 2), row("No.100", 1)).title)
        val known = ThreadHistoryEntry(threadId = "100", title = opening, titleImageUrl = "", boardName = "二次元裏", boardUrl = "u", lastVisitedEpochMillis = 1, replyCount = 1)
        assertEquals(opening, buildFutaberOpenHistoryEntry(known, board, found(false).toFutaberThreadRef(board.id), 2).title)
    }

    @Test fun aNewThreadIsNamedByItsFirstPostOnceRead() {
        assertEquals(opening + "二行目", ftutterThreadTitle(found(false).title.orEmpty(), first))
        fun shown(title: String?, state: ThreadUiState) =
            buildThreadScreenDerivedUiState(state, 1, title, false, ReadAloudStatus.Idle).resolvedThreadTitle
        val read = ThreadUiState.Success(page = ThreadPage("100", "二次元裏", null, null, listOf(first)), isRestoredSnapshot = false)
        assertEquals(opening, shown(found(false).title, read))
        assertEquals("スレッド", shown(found(false).title, ThreadUiState.Loading))
        assertEquals("題名", shown("題名", read))
    }
}
