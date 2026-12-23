package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompatViewerGestureSupportTest {
    @Test
    fun horizontalSwipeMovesOnePageWithoutWrapping() {
        assertEquals(1, toshiakiViewerSwipeTarget(0, -400f, 1_000f, 3))
        assertEquals(1, toshiakiViewerSwipeTarget(2, 400f, 1_000f, 3))
        assertEquals(null, toshiakiViewerSwipeTarget(0, 400f, 1_000f, 3))
        assertEquals(null, toshiakiViewerSwipeTarget(2, -400f, 1_000f, 3))
        assertEquals(null, toshiakiViewerSwipeTarget(0, -100f, 1_000f, 3))
    }

    @Test
    fun dismiss_acceptsEitherDirectionAtDistanceThreshold() {
        assertFalse(shouldDismissCompatViewer(199f, 0f, 1_000f))
        assertTrue(shouldDismissCompatViewer(200f, 0f, 1_000f))
        assertTrue(shouldDismissCompatViewer(-200f, 0f, 1_000f))
    }

    @Test
    fun dismiss_acceptsEitherDirectionAtVelocityThreshold() {
        assertFalse(shouldDismissCompatViewer(0f, 1_999f, 1_000f))
        assertTrue(shouldDismissCompatViewer(0f, 2_000f, 1_000f))
        assertTrue(shouldDismissCompatViewer(0f, -2_000f, 1_000f))
        assertFalse(shouldDismissCompatViewer(500f, 9_999f, 0f))
    }

    @Test
    fun rubberBandAndZoomBoundsMatchViewerContract() {
        assertEquals(30f, dampCompatViewerVerticalDrag(60f))
        assertEquals(-30f, dampCompatViewerVerticalDrag(-60f))
        assertEquals(30f, renderCompatViewerVerticalOffset(60f, dismissalAnimating = false))
        assertEquals(60f, renderCompatViewerVerticalOffset(60f, dismissalAnimating = true))
    }

    @Test
    fun telephotoZoomIsCountedOverTheLaidOutImageUpToSixTimes() {
        // Telephoto counts its limit against the image's own pixels: six times the laid-out scale.
        assertEquals(3f, toshiakiViewerMaxZoomFactor(androidx.compose.ui.geometry.Size(2_000f, 1_000f), androidx.compose.ui.geometry.Size(1_000f, 500f)))
        assertEquals(TOSHIAKI_VIEWER_MAX_ZOOM, toshiakiViewerMaxZoomFactor(androidx.compose.ui.geometry.Size.Unspecified, androidx.compose.ui.geometry.Size(1f, 1f)))
        assertEquals(1f, toshiakiViewerUserZoom(null))
        assertEquals(1f, toshiakiViewerUserZoom(0f))
        assertEquals(TOSHIAKI_VIEWER_MAX_ZOOM, toshiakiViewerUserZoom(1f))
        assertEquals(3.5f, toshiakiViewerUserZoom(0.5f))
        assertFalse(toshiakiViewerIsZoomed(0f))
        assertFalse(toshiakiViewerIsZoomed(0.005f))
        assertTrue(toshiakiViewerIsZoomed(0.02f))
    }

    @Test
    fun theOneFingerZoomGoesInTheWayItsViewerAsksFor() {
        for ((zoomIn, inwards) in listOf(ViewerQuickZoomIn.SLIDING_DOWN to 1f, ViewerQuickZoomIn.SLIDING_UP to -1f)) {
            assertTrue(toshiakiViewerQuickScale(1f, inwards * 300f, zoomIn) > 2f, "$zoomIn")
            assertEquals(1f, toshiakiViewerQuickScale(1f, inwards * -300f, zoomIn))
            assertTrue(toshiakiViewerQuickScale(4f, inwards * -300f, zoomIn) < 2f, "$zoomIn")
            assertEquals(TOSHIAKI_VIEWER_MAX_ZOOM, toshiakiViewerQuickScale(5f, inwards * 3_000f, zoomIn))
        }
    }
}
