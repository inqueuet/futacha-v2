package com.valoser.futacha.shared.ui

import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiDrawerTabChoice
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPreferenceDisplayValue
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPreferenceStoredValue
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPreferenceSummaryValue
import com.valoser.futacha.shared.ui.toshiaki.toshiakiSettingsGroups
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The size of the catalog list's pictures: each mode's earlier size unless chosen, and room left for the title. */
class CatalogListPictureScaleTest {
    @Test fun storedAndShownValuesReadBackAndAnythingElseIsTheStandardSize() {
        for (scale in CatalogListPictureScale.entries) {
            val stored = toshiakiPreferenceStoredValue(CatalogListPictureScale.KEY, scale.label)
            assertEquals(scale.stored, stored)
            assertEquals(scale, CatalogListPictureScale.of(stored))
            assertEquals(scale.label, toshiakiPreferenceDisplayValue(CatalogListPictureScale.KEY, stored))
            assertEquals(scale.label, toshiakiPreferenceSummaryValue(CatalogListPictureScale.KEY, stored))
        }
        for (other in listOf(null, "", "abc", "0", "300", "150.0")) assertEquals(CatalogListPictureScale.STANDARD, CatalogListPictureScale.of(other))
    }

    @Test fun theStandardSizeIsTheEarlierOneAndALargerOneLeavesRoomForTheTitle() {
        for (base in listOf(40.dp, 72.dp, 180.dp)) for (width in listOf(200.dp, 360.dp, 1200.dp)) {
            assertEquals(base, CatalogListPictureScale.STANDARD.sizeOf(base, width))
            for (scale in CatalogListPictureScale.entries) {
                val size = scale.sizeOf(base, width)
                assertTrue(size >= base && (size == base || size <= width * 0.4f), "$scale of $base in $width: $size")
            }
        }
        assertEquals(listOf(72.dp, 90.dp, 108.dp, 144.dp), CatalogListPictureScale.entries.map { it.sizeOf(72.dp, 360.dp) })
    }

    @Test fun bothModesShowTheSetting() {
        for (modern in listOf(false, true))
            assertTrue(toshiakiSettingsGroups("catalog", modern).single { it.first == "リストビュー" }.second.any { it.preferenceKey == CatalogListPictureScale.KEY })
    }

    /** A choice that closes threads not marked as fallen says that it asks first. */
    @Test fun onlyAChoiceThatSaysSoAsksTheSitesAboutUnmarkedTabs() {
        for (choice in ToshiakiDrawerTabChoice.entries) {
            assertEquals("確認して" in choice.label, choice.asksTheSites, choice.name)
            if (choice.asksTheSites) assertEquals(null, choice.close)
        }
        assertEquals(ToshiakiDrawerTabChoice.entries.size, ToshiakiDrawerTabChoice.entries.distinctBy { it.label }.size)
    }
}
