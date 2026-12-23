package com.valoser.futacha.shared.watch

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.matchesNormalizedWatchWords
import com.valoser.futacha.shared.model.normalizeWatchWords
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The watch marks a thread as a watch-word match exactly when the phone does: the same normalization (kana, full width,
 * case) and every word, whole. The watch had its own matching (lowercase, 50 words, each cut to 40 characters).
 */
class WatchWordMarksTest {
    private val titles = listOf(
        "ガンダムのスレ", "がんだむ実況", "ｶﾞﾝﾀﾞﾑ", "ＧＵＮＤＡＭ", "gundam", "猫スレ", "", "あ".repeat(41) + "末尾", "無関係",
    )
    private val wordSets = listOf(
        listOf("がんだむ"), listOf("ガンダム"), listOf("ｶﾞﾝﾀﾞﾑ"), listOf("Gundam"), listOf("ＧＵＮＤＡＭ"),
        listOf("あ".repeat(41) + "末尾"), listOf("あ".repeat(40) + "違う"), listOf(" 猫 ", "猫"),
        (1..60).map { "語$it" } + "猫", emptyList(), listOf(""),
    )

    @Test fun theWatchMarksWhatThePhoneMarks() {
        val board = BoardSummary(id = "b", name = "b", category = "c", url = "https://may.2chan.net/b/", description = "")
        for (words in wordSets) {
            val history = titles.mapIndexed { i, title ->
                ThreadHistoryEntry(
                    threadId = "$i", boardId = "b", title = title, titleImageUrl = "", boardName = "b",
                    boardUrl = board.url, lastVisitedEpochMillis = 1_000L + i, replyCount = 1,
                )
            }
            val snapshot = WatchSnapshotBuilder(nowMillis = { 9_999L }).build(boards = listOf(board), history = history, watchWords = words)
            val phone = normalizeWatchWords(words)
            for (thread in snapshot.threads) {
                val item = CatalogItem(id = thread.threadId, threadUrl = "", title = thread.title, thumbnailUrl = null, fullImageUrl = null, replyCount = 0)
                assertEquals(item.matchesNormalizedWatchWords(phone), thread.isWatchWordMatch, "words $words, title ${thread.title}")
            }
        }
    }
}
