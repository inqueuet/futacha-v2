package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicDrawerPage
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.R
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

class CompatibilityDrawerReferenceTest {
    private fun candidate(key: String, dead: Boolean = false, favorite: Boolean = false) = ClassicTab(
        key = key, canonicalUrl = "https://may.2chan.net/b/res/$key.htm",
        originalUrl = "https://may.2chan.net/b/res/$key.htm", boardKey = "may-b",
        boardName = "may", threadNo = key, title = key, isDead = dead, favorite = favorite,
        insertedAtEpochMillis = Long.MAX_VALUE, contentUpdatedAtEpochMillis = Long.MAX_VALUE
    )

    @Test
    fun deletionChecksRecentTabsAndKeepsLiveFailedAndProtectedTabs() = runBlocking {
        val tabs = listOf(candidate("known", dead = true), candidate("gone"), candidate("live"),
            candidate("failed"), candidate("favorite", favorite = true))
        val requests = mutableSetOf<String>()
        assertEquals(setOf("known", "gone"), checkCompatDeadTabCloseKeys(tabs, true, { tabs }) { url ->
            requests += url.substringAfterLast('/').substringBefore('.')
            if (url.endsWith("failed.htm")) error("network unavailable")
            url.endsWith("gone.htm")
        })
        assertEquals(setOf("gone", "live", "failed"), requests)
        assertEquals(setOf("favorite"), checkCompatDeadTabCloseKeys(
            listOf(tabs.last()), false, { listOf(tabs.last()) }
        ) { true })
    }

    @Test
    fun deletionRechecksFavoritesRemovedTabsAndNewerContentAfterNetworkCheck() = runBlocking {
        val tabs = listOf(candidate("favorite"), candidate("removed"), candidate("updated"), candidate("gone"),
            candidate("revived", dead = true))
        val current = listOf(tabs[0].copy(favorite = true),
            tabs[2].copy(contentUpdatedAtEpochMillis = 1), tabs[3], candidate("new"), tabs[4].copy(isDead = false))
        assertEquals(setOf("gone"), checkCompatDeadTabCloseKeys(tabs, true, { current }) { true })
    }

    @Test
    fun cancelledDeletionDoesNotReturnAnyCloseTargets() = runBlocking<Unit> {
        val tabs = listOf(candidate("gone"))
        assertFailsWith<CancellationException> {
            checkCompatDeadTabCloseKeys(tabs, true, { tabs }) { throw CancellationException("left screen") }
        }
    }

    @Test
    fun drawerToolbarUsesFiveDistinctReferenceResourcesInReferenceOrder() {
        assertEquals(
            listOf("tabs", "history", "watcher", "check_all", "settings"),
            toshiakiReferenceDrawerToolbarKeys
        )
        val expected = listOf(
            R.drawable.menu_ico_drawer_toolbar_tab,
            R.drawable.menu_ico_drawer_toolbar_history,
            R.drawable.menu_ico_drawer_toolbar_watcher,
            R.drawable.menu_ico_drawer_toolbar_check,
            R.drawable.menu_ico_drawer_toolbar_setting
        )
        val actual = toshiakiReferenceDrawerToolbarKeys.map { key ->
            assertIs<ToshiakiToolbarArtwork.Resource>(toshiakiDrawerToolbarArtwork(key)).drawable
        }
        assertEquals(expected, actual)
        assertEquals(expected.size, actual.distinct().size)
        assertEquals(30, TOSHIAKI_REFERENCE_DRAWER_TOOLBAR_ICON_DP)
        assertEquals(50, TOSHIAKI_REFERENCE_DRAWER_THREAD_ROW_DP)
        assertEquals(40, TOSHIAKI_REFERENCE_DRAWER_THREAD_THUMBNAIL_DP)
        assertEquals(60, TOSHIAKI_REFERENCE_DRAWER_WATCHER_ROW_DP)
        assertEquals(50, TOSHIAKI_REFERENCE_DRAWER_WATCHER_THUMBNAIL_DP)
    }

    @Test
    fun drawerReplyRowsShowReadCountAndOnlyPositiveProbeDelta() {
        assertEquals(
            ToshiakiDrawerReplyPresentation(readCount = "100", increase = "+5"),
            toshiakiDrawerReplyPresentation(readReplyCount = 100, latestReplyCount = 105)
        )
        assertEquals(
            ToshiakiDrawerReplyPresentation(readCount = "100", increase = ""),
            toshiakiDrawerReplyPresentation(readReplyCount = 100, latestReplyCount = 100)
        )
        assertEquals(
            ToshiakiDrawerReplyPresentation(readCount = "", increase = "+5"),
            toshiakiDrawerReplyPresentation(readReplyCount = 0, latestReplyCount = 5)
        )
    }

    @Test
    fun drawerHeadersPutWatcherProviderFailuresInTheHeaderOnly() {
        assertEquals("閲覧中のスレッド", toshiakiDrawerHeaderTitle(ClassicDrawerPage.TABS, ToshiakiExternalWatcherSnapshot()))
        assertEquals("履歴", toshiakiDrawerHeaderTitle(ClassicDrawerPage.HISTORY, ToshiakiExternalWatcherSnapshot()))
        assertEquals("巡回結果", toshiakiDrawerHeaderTitle(ClassicDrawerPage.WATCHER, ToshiakiExternalWatcherSnapshot()))
        assertEquals(
            "にじろぐ(仮) 未インストール",
            toshiakiDrawerHeaderTitle(
                ClassicDrawerPage.WATCHER,
                ToshiakiExternalWatcherSnapshot(message = "にじろぐ(仮) 未インストール")
            )
        )
        assertEquals(
            "巡回結果",
            toshiakiDrawerHeaderTitle(
                ClassicDrawerPage.WATCHER,
                ToshiakiExternalWatcherSnapshot(
                    installed = true,
                    available = true,
                    message = "アプリ内バックグラウンド巡回の結果"
                )
            )
        )
    }

    @Test
    fun drawerRowsUseTheTwoReferenceJapaneseTimestampPatterns() {
        val utc = TimeZone.UTC
        val epoch = 1_720_368_960_000L // 2024-07-07 16:16 UTC
        assertEquals("7/7 16:16 虹裏", toshiakiDrawerThreadSubtitle(epoch, "虹裏", utc))
        assertEquals("7月7日 16:16", formatCompatDrawerWatcherTimestamp(epoch, utc))
    }

    @Test
    fun everyDrawerDeleteCommandHonorsTheDialogLocalFavoriteProtection() {
        fun tab(
            key: String,
            favorite: Boolean = false,
            dead: Boolean = false
        ) = ClassicTab(
            key = key,
            canonicalUrl = "https://may.2chan.net/b/res/$key.htm",
            originalUrl = "https://may.2chan.net/b/res/$key.htm",
            boardKey = "may-b",
            boardName = "may",
            threadNo = key,
            title = key,
            isDead = dead,
            favorite = favorite,
            insertedAtEpochMillis = key.toLong(),
            contentUpdatedAtEpochMillis = key.toLong()
        )

        val tabs = listOf(
            tab("400"),
            tab("300", favorite = true),
            tab("200", dead = true),
            tab("100", favorite = true, dead = true)
        )

        assertEquals(
            emptySet(),
            toshiakiDrawerTabCloseKeys(tabs, "300", ToshiakiDrawerTabCloseAction.SELECTED)
        )
        assertEquals(
            setOf("300"),
            toshiakiDrawerTabCloseKeys(
                tabs,
                "300",
                ToshiakiDrawerTabCloseAction.SELECTED,
                protectFavorites = false
            )
        )
        assertEquals(
            setOf("200"),
            toshiakiDrawerTabCloseKeys(tabs, "300", ToshiakiDrawerTabCloseAction.BELOW)
        )
        assertEquals(
            setOf("400", "200"),
            toshiakiDrawerTabCloseKeys(tabs, "300", ToshiakiDrawerTabCloseAction.OTHERS)
        )
        assertEquals(
            setOf("200"),
            toshiakiDrawerTabCloseKeys(tabs, "300", ToshiakiDrawerTabCloseAction.DEAD)
        )
        assertEquals(
            setOf("400", "200"),
            toshiakiDrawerTabCloseKeys(tabs, "300", ToshiakiDrawerTabCloseAction.ALL)
        )
        assertEquals(
            emptySet(),
            toshiakiDrawerTabCloseKeys(tabs, "missing", ToshiakiDrawerTabCloseAction.BELOW)
        )
        assertEquals(true, TOSHIAKI_REFERENCE_DRAWER_PROTECT_FAVORITES_DEFAULT)
    }
}
