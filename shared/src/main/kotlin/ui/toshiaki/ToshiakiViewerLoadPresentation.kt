package com.valoser.futacha.shared.ui.toshiaki

internal enum class ToshiakiViewerLoadPresentation {
    EMPTY,
    LOADING,
    SOURCE,
    THUMBNAIL_FALLBACK,
    ERROR
}

internal fun resolveCompatViewerLoadPresentation(
    hasSource: Boolean,
    sourceReady: Boolean,
    sourceFailed: Boolean,
    hasThumbnailFallback: Boolean,
    thumbnailReady: Boolean,
    thumbnailFailed: Boolean
): ToshiakiViewerLoadPresentation = when {
    !hasSource -> ToshiakiViewerLoadPresentation.EMPTY
    sourceReady -> ToshiakiViewerLoadPresentation.SOURCE
    sourceFailed && thumbnailReady -> ToshiakiViewerLoadPresentation.THUMBNAIL_FALLBACK
    sourceFailed && (!hasThumbnailFallback || thumbnailFailed) -> ToshiakiViewerLoadPresentation.ERROR
    else -> ToshiakiViewerLoadPresentation.LOADING
}
