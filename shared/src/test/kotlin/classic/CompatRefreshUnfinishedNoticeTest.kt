package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.ui.board.futachaCheckAllTabsNotice
import com.valoser.futacha.shared.ui.toshiaki.toshiakiRefreshAllTabsDoneNotice
import com.valoser.futacha.shared.ui.toshiaki.toshiakiWatchCheckNowNotice
import com.valoser.futacha.shared.ui.toshiaki.toshiakiWatchPatrolNotice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Re-audit L81: steps cut off by the time are not failures, but every screen other than the iOS manual refresh told
 * "失敗0件" (and "巡回完了") as if everything had been checked.
 */
// The desktop notice went with the desktop app (docs/archive/v2-android-store-test-port.md 2b-6).
class CompatRefreshUnfinishedNoticeTest {
    private val unfinishedNote = "時間内に確認しきれなかった分は次回確認します"

    private fun notices(result: ClassicBackgroundRefreshResult): List<String> = listOf(
        toshiakiRefreshAllTabsDoneNotice(result),
        toshiakiWatchPatrolNotice(result),
        toshiakiWatchCheckNowNotice(result),
        futachaCheckAllTabsNotice(result)
    )

    @Test
    fun everyToldResultSaysWhatTheTimeLeftUnchecked() {
        notices(ClassicBackgroundRefreshResult(emptyMap(), updatedTabs = 1, unfinished = 2)).forEach { notice ->
            assertTrue(notice.contains(unfinishedNote), notice)
        }
        assertFalse(toshiakiWatchPatrolNotice(ClassicBackgroundRefreshResult(emptyMap(), unfinished = 1)).contains("巡回完了"))
    }

    @Test
    fun aRunThatFinishedTellsWhatItDidBefore() {
        val finished = ClassicBackgroundRefreshResult(emptyMap(), updatedTabs = 3, deadTabs = 1, failures = 2)
        notices(finished).forEach { notice -> assertFalse(notice.contains(unfinishedNote), notice) }
        assertEquals("巡回完了：新着0件／失敗2件", toshiakiWatchPatrolNotice(finished))
        assertEquals("新たに保存 0件／失敗 2件", toshiakiWatchCheckNowNotice(finished))
        assertEquals("更新3件・落ち1件・失敗2件", futachaCheckAllTabsNotice(finished))
    }
}
