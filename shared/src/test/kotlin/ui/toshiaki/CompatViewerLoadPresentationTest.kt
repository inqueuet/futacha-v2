package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertEquals

class CompatViewerLoadPresentationTest {
    @Test
    fun sourceFailureWaitsForThumbnailBeforeShowingTerminalError() {
        assertEquals(
            ToshiakiViewerLoadPresentation.LOADING,
            resolveCompatViewerLoadPresentation(
                hasSource = true,
                sourceReady = false,
                sourceFailed = true,
                hasThumbnailFallback = true,
                thumbnailReady = false,
                thumbnailFailed = false
            )
        )
        assertEquals(
            ToshiakiViewerLoadPresentation.THUMBNAIL_FALLBACK,
            resolveCompatViewerLoadPresentation(true, false, true, true, true, false)
        )
        assertEquals(
            ToshiakiViewerLoadPresentation.ERROR,
            resolveCompatViewerLoadPresentation(true, false, true, true, false, true)
        )
        assertEquals(
            ToshiakiViewerLoadPresentation.ERROR,
            resolveCompatViewerLoadPresentation(true, false, true, false, false, false)
        )
    }
}
