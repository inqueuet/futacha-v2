package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.ui.board.formatCookieExpiresLabel
import com.valoser.futacha.shared.ui.board.saved.formatDate
import com.valoser.futacha.shared.ui.board.formatLastVisited
import com.valoser.futacha.shared.state.classicstore.classicDrawingFileName
import com.valoser.futacha.shared.ui.toshiaki.formatCompatBackupTimestamp
import com.valoser.futacha.shared.ui.toshiaki.formatCompatCacheStatusDate
import com.valoser.futacha.shared.ui.toshiaki.formatCompatCatalogTime
import com.valoser.futacha.shared.ui.toshiaki.formatCompatDrawerThreadTimestamp
import com.valoser.futacha.shared.ui.toshiaki.formatCompatDrawerWatcherTimestamp
import com.valoser.futacha.shared.ui.toshiaki.formatCompatDroppedLastSeen
import com.valoser.futacha.shared.ui.toshiaki.formatCompatImageNgCreatedAt
import com.valoser.futacha.shared.ui.toshiaki.formatCompatNgCreatedAt
import kotlinx.datetime.TimeZone
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Phase 14 stage 4 (11-S6, dates): the hand-written date texts, pinned before they share standard formats. One time
 * with single digits (padding) and one with two, in Tokyo time.
 */
class DateTextOutputPinTest {
    private val early = 1772568367000L // 2026-03-04 05:06:07 JST
    private val late = 1798210798000L  // 2026-12-25 23:59:58 JST
    private val tokyo = TimeZone.of("Asia/Tokyo")
    private var saved: java.util.TimeZone? = null

    @BeforeTest fun useTokyo() { saved = java.util.TimeZone.getDefault(); java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Tokyo")) }
    @AfterTest fun restore() { java.util.TimeZone.setDefault(saved) }

    @Test fun everyTextAsBefore() {
        val rows = listOf(
            "ngCreated" to { t: Long -> formatCompatNgCreatedAt(t) },
            "imageNgCreated" to { t: Long -> formatCompatImageNgCreatedAt(t) },
            "dropped" to { t: Long -> formatCompatDroppedLastSeen(t) },
            "cache" to { t: Long -> formatCompatCacheStatusDate(t, tokyo) },
            "backup" to { t: Long -> formatCompatBackupTimestamp(t, tokyo) },
            "drawing" to { t: Long -> classicDrawingFileName(t, tokyo) },
            "cookie" to { t: Long -> formatCookieExpiresLabel(t, tokyo) },
            "saved" to { t: Long -> formatDate(t) },
            "lastVisited" to { t: Long -> formatLastVisited(t) },
            "catalogTime" to { t: Long -> formatCompatCatalogTime(t) },
            "drawerThread" to { t: Long -> formatCompatDrawerThreadTimestamp(t, tokyo) },
            "drawerWatcher" to { t: Long -> formatCompatDrawerWatcherTimestamp(t, tokyo) },
        )
        val expected = mapOf(
            "ngCreated" to ("2026/03/04" to "2026/12/25"),
            "imageNgCreated" to ("2026/03/04 05:06" to "2026/12/25 23:59"),
            "dropped" to ("2026/03/04 05:06" to "2026/12/25 23:59"),
            "cache" to ("2026/03/04 05:00" to "2026/12/25 23:00"),
            "backup" to ("2026/03/04 05:06:07" to "2026/12/25 23:59:58"),
            "drawing" to ("drawing_20260304_050607.png" to "drawing_20261225_235958.png"),
            "cookie" to ("2026/03/04 05:06" to "2026/12/25 23:59"),
            "saved" to ("2026/03/04 05:06" to "2026/12/25 23:59"),
            "lastVisited" to ("2026/03/04 05:06" to "2026/12/25 23:59"),
            "catalogTime" to ("05:06" to "23:59"),
            "drawerThread" to ("3/4 05:06" to "12/25 23:59"),
            "drawerWatcher" to ("3月4日 05:06" to "12月25日 23:59"),
        )
        rows.forEach { (name, format) ->
            assertEquals(expected.getValue(name), format(early) to format(late), name)
        }
        assertEquals("-", formatCompatImageNgCreatedAt(0L))
        assertEquals("セッション", formatCookieExpiresLabel(null, tokyo))
    }
}
