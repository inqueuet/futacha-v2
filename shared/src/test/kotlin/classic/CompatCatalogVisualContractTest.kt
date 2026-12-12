package compat

import androidx.compose.ui.graphics.Color
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiCatalogVisualContract
import com.valoser.futacha.shared.ui.toshiaki.toshiakiCatalogSurface
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPaletteFor
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiCatalogReplyCountPlacement
import com.valoser.futacha.shared.ui.toshiaki.toshiakiCatalogReplyCountPlacement
import com.valoser.futacha.shared.ui.toshiaki.toshiakiSettingsEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class CompatCatalogVisualContractTest {
    @Test
    fun sampleCatalogGeometryAndCropDefaultsAreExplicit() {
        assertEquals(5, ToshiakiCatalogVisualContract.itemTopSpacerDp)
        assertEquals(1f, ToshiakiCatalogVisualContract.thumbnailAspectRatio)
        assertEquals(2, ToshiakiCatalogVisualContract.titleHorizontalPaddingDp)
        assertFalse(ToshiakiCatalogVisualContract.defaultThumbnailCrop)
    }

    @Test
    fun catalogPreferenceDefaultMatchesSampleAdapter() {
        val entry = "catalog".toshiakiSettingsEntries()
            .single { it.preferenceKey == "catalogThumbCrop" }
        assertEquals("OFF", entry.summary)
        assertEquals(
            ToshiakiCatalogReplyCountPlacement.BELOW_TITLE,
            toshiakiCatalogReplyCountPlacement(showOnThumbnail = false)
        )
        assertEquals(
            ToshiakiCatalogReplyCountPlacement.ON_THUMBNAIL,
            toshiakiCatalogReplyCountPlacement(showOnThumbnail = true)
        )
    }

    @Test
    fun cardSurfacesAreWhiteForLightThemesAndBlackForBlackTheme() {
        assertEquals(Color.White, toshiakiCatalogSurface(toshiakiPaletteFor(null)))
        assertEquals(Color.White, toshiakiCatalogSurface(toshiakiPaletteFor("ふたば")))
        assertEquals(Color.Black, toshiakiCatalogSurface(toshiakiPaletteFor("ブラック")))
    }
}
