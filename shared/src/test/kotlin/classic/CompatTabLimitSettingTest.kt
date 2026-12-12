package com.valoser.futacha.shared.classic

import kotlin.test.*
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey

/** Plan B9: the shared tab limit's setting (ふたちゃ and ふたったー風): the floor, the refusals and the question. */
class CompatTabLimitSettingTest {
    private val boardKey = compatBoardKey("https://may.2chan.net/b/")
    private fun tab(no: Int, favorite: Boolean = false) = "https://may.2chan.net/b/res/$no.htm".let { url ->
        ClassicTab(compatTabKey(url), url, url, boardKey, "may", "$no", "t$no", favorite = favorite,
            insertedAtEpochMillis = no.toLong(), contentUpdatedAtEpochMillis = no.toLong())
    }

    @Test fun theFloorIsTheStarsPlusTenWithinTheRange() {
        assertEquals(CLASSIC_SHARED_TAB_LIMIT_MIN, classicTabLimitFloor(emptyList()))
        assertEquals(40, classicTabLimitFloor((1..30).map { tab(it, favorite = true) }))
        assertEquals(CLASSIC_SHARED_TAB_LIMIT_MAX, classicTabLimitFloor((1..995).map { tab(it, favorite = true) }))
    }

    @Test fun aValueBelowTheFloorOrAboveTheMaximumIsRefused() {
        val tabs = (1..30).map { tab(it, favorite = true) }
        assertNotNull(classicTabLimitRefusal(39, tabs))
        assertNull(classicTabLimitRefusal(40, tabs))
        assertNotNull(classicTabLimitRefusal(CLASSIC_SHARED_TAB_LIMIT_MAX + 1, tabs))
        assertNotNull(classicTabLimitRefusal(19, emptyList()))
    }

    @Test fun loweringCountsTheTabsTheNextTrimClosesAndAsks() {
        val tabs = (1..100).map { tab(it, favorite = it <= 5) }
        // 95 without a star, limit 50: budget max(50 − 5, 25) = 45 is exceeded, kept 40, so 55 close.
        val count = classicTabLimitTrimCount(tabs, 50, activeTabKey = null, emptyMap(), emptyList(), emptyList())
        assertEquals(55, count)
        assertTrue(classicTabLimitQuestion(50, count)!!.contains("55件"))
        // The active tab is exempt: one tab fewer to count, and the budget is one smaller (44, kept 39 of 94), so 55 again.
        assertEquals(55, classicTabLimitTrimCount(tabs, 50, activeTabKey = tabs[5].key, emptyMap(), emptyList(), emptyList()))
    }

    @Test fun nothingClosingAsksNothing() {
        val tabs = (1..10).map { tab(it) }
        assertEquals(0, classicTabLimitTrimCount(tabs, 20, null, emptyMap(), emptyList(), emptyList()))
        assertNull(classicTabLimitQuestion(20, 0))
    }
}
