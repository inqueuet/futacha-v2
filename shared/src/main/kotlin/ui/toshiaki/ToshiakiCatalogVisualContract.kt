package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.ui.graphics.Color

/**
 * Visual facts measured from reference app's catalog_gridview_item.xml and
 * CatalogFragment.CatalogAdapter. Keep these values in one place so a visual
 * change cannot silently alter only one part of the catalog card.
 */
internal object ToshiakiCatalogVisualContract {
    const val itemTopSpacerDp = 5
    const val thumbnailAspectRatio = 1f
    const val titleHorizontalPaddingDp = 2
    // AppInitialize, AppSettingData and CatalogActivity in reference app all seed/read false.
    // CatalogFragment's isolated true fallback is overwritten by that initialization path.
    const val defaultThumbnailCrop = false
}

internal enum class ToshiakiCatalogReplyCountPlacement { ON_THUMBNAIL, BELOW_TITLE }

internal fun toshiakiCatalogReplyCountPlacement(showOnThumbnail: Boolean): ToshiakiCatalogReplyCountPlacement =
    if (showOnThumbnail) ToshiakiCatalogReplyCountPlacement.ON_THUMBNAIL
    else ToshiakiCatalogReplyCountPlacement.BELOW_TITLE

internal fun toshiakiCatalogSurface(palette: ToshiakiPalette): Color =
    if (palette.background == Color.Black) Color.Black else Color.White
