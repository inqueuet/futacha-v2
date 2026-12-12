package com.valoser.futacha.shared.ui.toshiaki



internal const val TOSHIAKI_THUMBNAIL_LOADING_INDICATOR_DELAY_MILLIS = 180L

private val TOSHIAKI_INLINE_THUMBNAIL_RETRY_DELAYS_MILLIS = longArrayOf(500L, 1_500L)

internal enum class ToshiakiThumbnailFailureAction {
    RETRY_CURRENT,
    FALLBACK_TO_ORIGINAL,
    SHOW_TERMINAL_ERROR
}

internal fun toshiakiThumbnailRetryDelayMillis(completedRetries: Int): Long =
    TOSHIAKI_INLINE_THUMBNAIL_RETRY_DELAYS_MILLIS[
        completedRetries.coerceIn(0, TOSHIAKI_INLINE_THUMBNAIL_RETRY_DELAYS_MILLIS.lastIndex)
    ]

internal fun toshiakiThumbnailMemoryCacheKey(
    previewUrl: String,
    usesDirectApuSource: Boolean,
    completedRetries: Int,
    reloadToken: Long
): String? {
    if (usesDirectApuSource && reloadToken == 0L) return null
    val suffix = reloadToken.takeIf { it != 0L } ?: "auto-$completedRetries"
    return "$previewUrl#compat-$suffix"
}

internal fun resolveCompatThumbnailFailureAction(
    completedRetries: Int,
    hasOriginalFallback: Boolean,
    failure: Throwable? = null
): ToshiakiThumbnailFailureAction =
    if (hasOriginalFallback && com.valoser.futacha.shared.ui.image.isMissingImage(failure)) {
        ToshiakiThumbnailFailureAction.FALLBACK_TO_ORIGINAL
    } else {
        // HTTP retries are owned by the transport. UI retries multiplied them
        // and could retry a permanently cached error without reaching the server.
        ToshiakiThumbnailFailureAction.SHOW_TERMINAL_ERROR
    }

/**
 * Catalog cells walk their preview candidates (low-quality → thumbnail →
 * original) only when the current one is missing (404/410), like the inline
 * thumbnail policy above.  Any transient failure used to download the full
 * original for every failed cell.  The tutorial board's example.com URLs can
 * never load, so they still fall through to the packaged fixture drawable.
 */
internal fun shouldAdvanceCompatCatalogPreviewCandidate(
    failedUrl: String?,
    failure: Throwable?
): Boolean =
    com.valoser.futacha.shared.ui.image.isMissingImage(failure) ||
        failedUrl.orEmpty().contains("example.com", ignoreCase = true)
