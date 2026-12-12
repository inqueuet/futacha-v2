package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicTab
import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CompatCatalogOpenThreadTest {
    private fun tab(key: String, board: String, no: String) = ClassicTab(
        key = key, canonicalUrl = "u$key", originalUrl = "u$key", boardKey = board, boardName = board,
        threadNo = no, title = "t", insertedAtEpochMillis = 0, contentUpdatedAtEpochMillis = 0
    )

    @Test
    fun onlyTheOpenTabOfThisBoardIsMarked() {
        val tabs = listOf(tab("a", "may/b", "1"), tab("b", "img/b", "2"))
        assertEquals("1", toshiakiCatalogOpenThreadNo(tabs, "a", "may/b"))
        assertNull(toshiakiCatalogOpenThreadNo(tabs, "b", "may/b"))
        assertNull(toshiakiCatalogOpenThreadNo(tabs, null, "may/b"))
        assertNull(toshiakiCatalogOpenThreadNo(tabs, "gone", "may/b"))
    }
}

class CompatTabUnreadBadgeTest {
    @Test
    fun theWhiteCountIsReadableOnTheBadge() {
        val badge = TOSHIAKI_NEW_REPLIES_BADGE_COLOR.luminance()
        val ratio = (1.0f + 0.05f) / (badge + 0.05f)
        kotlin.test.assertTrue(ratio >= 4.5f, "contrast $ratio")
    }
}

class CompatThreadCatalogStatusTest {
    private val base = com.valoser.futacha.shared.classic.ClassicTab(
        key = "k", canonicalUrl = "u", originalUrl = "u", boardKey = "may/b", boardName = "may",
        threadNo = "5", title = "t", insertedAtEpochMillis = 0, contentUpdatedAtEpochMillis = 0
    )
    private fun dropped(id: String, c: com.valoser.futacha.shared.classic.ClassicCatalogDroppedClass) =
        com.valoser.futacha.shared.classic.ClassicDroppedCatalogItem(
            "may/b", com.valoser.futacha.shared.model.CatalogItem(id = id, threadUrl = "x", title = null,
                thumbnailUrl = null, fullImageUrl = null, replyCount = 0), 0, classification = c)

    @Test
    fun theTabFlagsComeFirstThenTheCatalog() {
        val iso = com.valoser.futacha.shared.classic.ClassicCatalogDroppedClass.ISOLATED
        val die = com.valoser.futacha.shared.classic.ClassicCatalogDroppedClass.DIE
        assertNull(toshiakiThreadCatalogStatus(base, emptyList()))
        assertEquals(iso, toshiakiThreadCatalogStatus(base, listOf(dropped("5", iso), dropped("6", die))))
        assertNull(toshiakiThreadCatalogStatus(base, listOf(dropped("6", die))))
        assertEquals(die, toshiakiThreadCatalogStatus(base.copy(isDead = true), listOf(dropped("5", iso)).take(0)))
        assertEquals(iso, toshiakiThreadCatalogStatus(base.copy(isIsolated = true, isDead = true), emptyList()))
    }
}
