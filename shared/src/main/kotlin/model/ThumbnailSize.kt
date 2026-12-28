package com.valoser.futacha.shared.model

import kotlin.math.round

/** The square every site the app reads fits its large thumbnails in (Futaba, あいもげ, ふたボード; checked on the live servers). */
internal const val THUMBNAIL_BOX_PX = 250

/** ふたボード's own are at times one pixel over the box. */
private const val LARGEST_THUMBNAIL_EDGE_PX = THUMBNAIL_BOX_PX + 1

/**
 * The size of a thumbnail, which `Post.thumbnailWidth` and `CatalogItem.thumbnailWidth` hold. The sites say different
 * things under the same names: Futaba's pages the size of the thumbnail, the APIs of あいもげ and ふたボード the size of the
 * original. The original's size kept as the thumbnail's stretched a 250px picture over the screen and stopped the
 * sharper one from being asked for (first あいもげ, then ふたボード). So a reader has to say which of the two it was given,
 * and there is no other way to make one (ThumbnailMeaningArchitectureTest).
 */
@ConsistentCopyVisibility
internal data class ThumbnailSize private constructor(val width: Int, val height: Int) {
    companion object {
        /** The page says the size of the thumbnail itself. */
        fun ofThumbnail(width: Int?, height: Int?): ThumbnailSize? =
            if (width == null || height == null || width <= 0 || height <= 0) null else ThumbnailSize(width, height)

        /** The page says the size of the original: its thumbnail is that fitted in [THUMBNAIL_BOX_PX], never enlarged. */
        fun ofOriginal(width: Int?, height: Int?): ThumbnailSize? {
            val original = ofThumbnail(width, height) ?: return null
            val scale = minOf(1.0, THUMBNAIL_BOX_PX.toDouble() / maxOf(original.width, original.height))
            return ThumbnailSize(maxOf(1, round(original.width * scale).toInt()), maxOf(1, round(original.height * scale).toInt()))
        }

        /**
         * A size kept by an earlier version: 15.5 kept the original's for ふたボード's pictures. No thumbnail is larger than
         * its box, so a larger size there is the original's; read twice, it stays the same.
         */
        fun ofKept(isFutaboardPicture: Boolean, width: Int?, height: Int?): ThumbnailSize? {
            val kept = ofThumbnail(width, height) ?: return null
            return if (isFutaboardPicture && maxOf(kept.width, kept.height) > LARGEST_THUMBNAIL_EDGE_PX) ofOriginal(width, height) else kept
        }
    }
}
