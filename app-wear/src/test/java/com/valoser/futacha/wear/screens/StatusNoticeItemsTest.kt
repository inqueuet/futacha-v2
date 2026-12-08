package com.valoser.futacha.wear.screens

import org.junit.Assert.assertEquals
import org.junit.Test

class StatusNoticeItemsTest {
    @Test
    fun noMessageGivesNoNoticeItems() {
        assertEquals(emptyList<String>(), splitStatusNotices(null))
        assertEquals(emptyList<String>(), splitStatusNotices(""))
    }

    @Test
    fun eachJoinedNoticeBecomesItsOwnItemWithoutTruncation() {
        val settings = "通知がオフです。設定→アプリ→futacha→通知で許可すると監視アラートが届きます"
        assertEquals(
            listOf("スマホのfutachaを更新してください", settings),
            splitStatusNotices("スマホのfutachaを更新してください\n$settings\n")
        )
    }
}
