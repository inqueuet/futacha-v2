package com.valoser.futacha.shared.watch

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The counts the watch took and the read-aloud status find their history row whatever form of the board's address the
 * row keeps. Each writer keeps its own: futacha keeps the board, or the thread's address for a thread opened by URL;
 * ふたばー and the ftutter import keep the thread's address; old rows keep `http`; あいもげ keeps its board or thread.
 * The phone's acknowledgement keys the count by the thread it sent (the board's address when the board is known), and the
 * thread screen's status carries the board's address.
 *
 * Before, the row's address and the sent one were compared as they were: a row with a thread's address never found its
 * count (the watch was told 0 new replies) nor the status (the reading disappeared from a full snapshot).
 */
class WatchThreadKeyFormsTest {
    private val nowMillis = 1_700_000_100_000L
    private val builder = WatchSnapshotBuilder(nowMillis = { nowMillis })

    private class Form(val writer: String, val boardUrl: String, val rowUrl: String, val threadId: String)

    private val uuid = "0f8e7d6c-5b4a-4321-9876-0123456789ab"
    private val forms = listOf(
        Form("futacha, the board", "https://may.2chan.net/b/futaba.php", "https://may.2chan.net/b/futaba.php", "123"),
        Form("futacha, its directory", "https://may.2chan.net/b/futaba.php", "https://may.2chan.net/b/", "123"),
        Form("futacha, a thread opened by URL", "https://may.2chan.net/b/futaba.php", "https://may.2chan.net/b/res/123.htm", "123"),
        Form("futaber", "https://may.2chan.net/b/futaba.php", "https://may.2chan.net/b/res/123.htm", "123"),
        Form("the ftutter import", "https://may.2chan.net/b/futaba.php", "https://may.2chan.net/b/res/123.htm#r5", "123"),
        Form("an old row", "https://may.2chan.net/b/futaba.php", "http://may.2chan.net/b/res/123.htm", "123"),
        Form("a catalog address", "https://may.2chan.net/b/futaba.php", "https://may.2chan.net/b/futaba.php?mode=cat", "123"),
        Form("a page file", "https://may.2chan.net/b/futaba.php", "https://may.2chan.net/b/futaba.htm", "123"),
        Form("a host in capitals", "https://may.2chan.net/b/futaba.php", "https://MAY.2chan.net/b/res/123.htm", "123"),
        Form("no scheme", "https://may.2chan.net/b/futaba.php", "may.2chan.net/b/res/123.htm", "123"),
        Form("あいもげ, the board", "https://nijiurachan.net/b/news/", "https://nijiurachan.net/b/news/", uuid),
        Form("あいもげ, a thread", "https://nijiurachan.net/b/news/", "https://nijiurachan.net/b/news/thread/$uuid", uuid),
    )

    private fun row(form: Form, replyCount: Int) = ThreadHistoryEntry(
        threadId = form.threadId, boardId = "b1", title = "スレ", titleImageUrl = "", boardName = "板", boardUrl = form.rowUrl,
        lastVisitedEpochMillis = 1L, replyCount = replyCount,
    )

    @Test fun theCountTakenFindsItsRowInEveryForm() {
        for (form in forms) {
            val board = BoardSummary("b1", "板", "", form.boardUrl, "")
            val sent = builder.build(listOf(board), listOf(row(form, 10)), emptyList()).threads.single()
            // As the phone keeps the count the watch acknowledged: by the thread it sent.
            val taken = mapOf(WatchThreadKey.of(sent.boardId, sent.boardUrl, sent.threadId) to sent.replyCount)
            val next = builder.build(listOf(board), listOf(row(form, 15)), emptyList(), previousReplyCounts = taken).threads.single()
            assertEquals(5, next.newReplyCount, "${form.writer}: the new replies since the count taken")
            // A board no longer in the list: the row's own address is sent, and found the same way.
            val unlisted = builder.build(emptyList(), listOf(row(form, 10)), emptyList()).threads.single()
            val unlistedTaken = mapOf(WatchThreadKey.of(unlisted.boardId, unlisted.boardUrl, unlisted.threadId) to 10)
            assertEquals(5, builder.build(emptyList(), listOf(row(form, 15)), emptyList(), previousReplyCounts = unlistedTaken).threads.single().newReplyCount,
                "${form.writer}, the board not listed")
        }
    }

    @Test fun theReadingOfTheThreadScreenFindsItsRowInEveryForm() {
        for (form in forms) {
            val board = BoardSummary("b1", "板", "", form.boardUrl, "")
            // The thread screen's status carries the board's address.
            val status = WatchReadAloudStatus("b1", form.boardUrl, form.threadId, WatchReadAloudPlaybackState.Speaking, null, 0, 10, nowMillis)
            val sent = builder.build(listOf(board), listOf(row(form, 10)), emptyList(), readAloudStatus = status).threads.single()
            assertEquals(status, sent.readAloudStatus, "${form.writer}: the reading in the full snapshot")
            // And the watch lays the next update over the thread it was sent.
            val laid = WatchSnapshot(nowMillis, emptyList(), listOf(sent.copy(readAloudStatus = null)), emptyList(), 0, 0)
                .withReadAloudStatusUpdate(WatchReadAloudStatusUpdate(status, nowMillis), nowMillis, byNumber = true)
            assertEquals(status, laid.threads.single().readAloudStatus, "${form.writer}: an update on the watch")
        }
    }

    @Test fun anotherBoardOrThreadIsAnotherKey() {
        val key = WatchThreadKey.of("b1", "https://may.2chan.net/b/res/123.htm", "123")
        assertEquals(false, key == WatchThreadKey.of("b1", "https://img.2chan.net/b/res/123.htm", "123"))
        assertEquals(false, key == WatchThreadKey.of("b1", "https://may.2chan.net/id/res/123.htm", "123"))
        assertEquals(false, key == WatchThreadKey.of("b1", "https://may.2chan.net/b/", "124"))
        assertEquals(false, key == WatchThreadKey.of("b2", "https://may.2chan.net/b/", "123"))
        assertEquals(false, WatchThreadKey.of("n", "https://nijiurachan.net/b/news/", "x") == WatchThreadKey.of("n", "https://nijiurachan.net/b/jun/", "x"))
    }
}
