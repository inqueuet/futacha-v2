package com.valoser.futacha.shared.classic

import kotlin.test.Test
import kotlin.test.assertEquals

class CompatibilitySelectorActionsTest {
    @Test
    fun catalogContextHasTheExactTwoReferenceChoices() {
        assertEquals(
            listOf("更新の確認", "スレを閉じる"),
            classicSelectorContextChoices(threadContext = false, isCurrentTab = false)
        )
    }

    @Test
    fun updateCheckNeverFallsThroughToCatalogOrThreadReload() {
        assertEquals(
            ClassicSelectorActionEffect.CHECK_UPDATES,
            resolveCompatSelectorLongTapEffect("更新の確認", threadContext = false, isCurrentTab = false)
        )
        assertEquals(
            ClassicSelectorActionEffect.CHECK_UPDATES,
            resolveCompatSelectorLongTapEffect("更新の確認", threadContext = true, isCurrentTab = true)
        )
        assertEquals(
            ClassicSelectorActionEffect.CHECK_UPDATES,
            resolveCompatSelectorMenuEffect("更新の確認")
        )
        assertEquals(
            ClassicSelectorActionEffect.RELOAD_CURRENT,
            resolveCompatSelectorMenuEffect("再読み込み")
        )
    }

    @Test
    fun currentOnlyActionsSelectANonCurrentTabBeforeActing() {
        assertEquals(
            ClassicSelectorActionEffect.SELECT_TAB,
            resolveCompatSelectorLongTapEffect("再読み込み", threadContext = true, isCurrentTab = false)
        )
        assertEquals(
            ClassicSelectorActionEffect.SELECT_TAB,
            resolveCompatSelectorLongTapEffect("レスを書き込む", threadContext = true, isCurrentTab = false)
        )
        assertEquals(
            ClassicSelectorActionEffect.REPLY_CURRENT,
            resolveCompatSelectorLongTapEffect("レスを書き込む", threadContext = true, isCurrentTab = true)
        )
    }
}
