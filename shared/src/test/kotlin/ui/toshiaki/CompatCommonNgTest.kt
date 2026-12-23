package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicOtherMenuRoute
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.buildCompatCatalogRuleIndex
import com.valoser.futacha.shared.classic.buildCompatThreadNgRuleIndex
import com.valoser.futacha.shared.classic.classicCatalogOtherMenu
import com.valoser.futacha.shared.classic.classicThreadOtherMenu
import com.valoser.futacha.shared.classic.matchesCompatThreadNg
import com.valoser.futacha.shared.model.CatalogItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompatCommonNgTest {
    @Test
    fun theCommonListsBecomeUnsavedRulesForEveryScope() {
        val rules = toshiakiCommonNgFilterRules(
            ngHeaders = listOf("ID:abc", " ", "ID:abc"),
            ngWords = listOf("荒らし"),
            catalogNgWords = listOf(" 晒し ")
        )
        assertEquals(
            listOf(
                ClassicNgKind.THREAD_REFUSE to "ID:abc",
                ClassicNgKind.THREAD_POSTER_ID to "ID:abc",
                ClassicNgKind.THREAD_IGNORE to "荒らし",
                ClassicNgKind.CATALOG_IGNORE to "晒し"
            ),
            rules.map { it.kind to it.normalizedValue }
        )
        assertTrue(rules.all { it.scopeKey == "*" && isCompatCommonNgRule(it) })
        assertEquals(emptyList(), toshiakiCommonNgFilterRules(emptyList(), emptyList(), emptyList()))
    }

    @Test
    fun theManagementSideNeverSeesThem() {
        val own = ClassicNgRule("rule-1", ClassicNgKind.THREAD_WORD, "*", "own", 0L)
        val common = toshiakiCommonNgFilterRules(listOf("h"), listOf("w"), listOf("c"))
        assertFalse(isCompatCommonNgRule(own))
        assertEquals(listOf(own), (listOf(own) + common).withoutCompatCommonNgRules())
    }

    @Test
    fun theRulesHideThroughThisModesOwnFilters() {
        val rules = toshiakiCommonNgFilterRules(listOf("ID:abc", "としあき"), listOf("荒らし"), listOf("晒し"))
        val index = buildCompatThreadNgRuleIndex(rules, scopeKey = "compat_tab_x", boardKey = "compat_board_x")
        fun post(no: String, body: String, id: String? = null) =
            ClassicPostSnapshot(position = 0, postNo = no, timestamp = "", posterId = id, messageHtml = body)
        assertTrue(post("1", "これは荒らしです").matchesCompatThreadNg(index))
        assertTrue(post("2", "普通", id = "ID:abc").matchesCompatThreadNg(index))
        assertTrue(ClassicPostSnapshot(position = 0, postNo = "4", author = "としあき", timestamp = "", messageHtml = "普通").matchesCompatThreadNg(index))
        assertFalse(post("3", "普通").matchesCompatThreadNg(index))

        val catalog = buildCompatCatalogRuleIndex(rules)
        assertTrue(catalog.hides(CatalogItem("1", "u1", "晒しスレ", null, null, replyCount = 1)))
        assertFalse(catalog.hides(CatalogItem("2", "u2", "普通のスレ", null, null, replyCount = 1)))
    }

    @Test
    fun theSwitchIsOffByDefault() {
        assertTrue(toshiakiCommonNgApplyEnabled(emptyMap())) // D-B7 (J4)
        assertFalse(toshiakiCommonNgApplyEnabled(mapOf("compat.control.controlCommonNgApply" to "OFF")))
        assertTrue(toshiakiCommonNgApplyEnabled(mapOf("compat.control.controlCommonNgApply" to "ON")))
    }

    @Test
    fun addingSkipsBlanksAndDuplicatesLikeFutacha() {
        assertEquals(listOf("a", "b"), toshiakiCommonNgAdd(listOf("a"), " b "))
        assertEquals(listOf("A"), toshiakiCommonNgAdd(listOf("A"), "a"))
        assertEquals(listOf("A"), toshiakiCommonNgAdd(listOf("A"), "  "))
    }

    @Test
    fun theNgMenusGetTheEntryOnlyWhenAsked() {
        val catalogDefault = classicCatalogOtherMenu(ClassicOtherMenuRoute.CATALOG_NG, true, false, false, false)
        val catalogWith = classicCatalogOtherMenu(ClassicOtherMenuRoute.CATALOG_NG, true, false, false, false, commonNgEnabled = true)
        assertEquals(catalogDefault, catalogWith.dropLast(1))
        assertEquals(TOSHIAKI_COMMON_NG_MENU_KEY to "共通NG（ふたちゃ・ふたばー風と共有）", catalogWith.last().key to catalogWith.last().label)
        val threadDefault = classicThreadOtherMenu(ClassicOtherMenuRoute.THREAD_NG, true, false, 0)
        val threadWith = classicThreadOtherMenu(ClassicOtherMenuRoute.THREAD_NG, true, false, 0, commonNgEnabled = true)
        assertEquals(threadDefault, threadWith.dropLast(1))
        assertEquals(TOSHIAKI_COMMON_NG_MENU_KEY, threadWith.last().key)
        // Other routes are untouched.
        assertEquals(
            classicThreadOtherMenu(ClassicOtherMenuRoute.THREAD_ROOT, true, false, 0),
            classicThreadOtherMenu(ClassicOtherMenuRoute.THREAD_ROOT, true, false, 0, commonNgEnabled = true)
        )
    }

    /** Re-audit M14: a long notice (a saved file's path, a reason) stays longer than a short one, up to 15 seconds. */
    @Test
    fun aLongNoticeStaysLonger() {
        assertEquals(4_000L, toshiakiAppNoticeMillis("取り込みました"))
        val path = "履歴をエクスポートしました: /storage/emulated/0/Download/futacha/history-2026-10-15-120000.json"
        assertTrue(toshiakiAppNoticeMillis(path) >= 8_000L, toshiakiAppNoticeMillis(path).toString())
        assertEquals(15_000L, toshiakiAppNoticeMillis("あ".repeat(1_000)))
    }

    /** Re-audit L17: "全タブ更新確認" tells its end with the counts. */
    @Test
    fun theAllTabsCheckTellsItsEnd() {
        val done = toshiakiRefreshAllTabsDoneNotice(
            com.valoser.futacha.shared.classic.ClassicBackgroundRefreshResult(emptyMap(), updatedTabs = 3, deadTabs = 1)
        )
        assertEquals("全タブの更新確認が終わりました（更新 3件、終了 1件）", done)
        val failed = toshiakiRefreshAllTabsDoneNotice(
            com.valoser.futacha.shared.classic.ClassicBackgroundRefreshResult(emptyMap(), failures = 2)
        )
        assertTrue(failed.contains("失敗 2件"), failed)
    }
}
