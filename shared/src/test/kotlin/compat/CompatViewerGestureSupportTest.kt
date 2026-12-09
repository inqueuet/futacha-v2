package com.valoser.futacha.shared.ui.compat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompatViewerGestureSupportTest {
    @Test
    fun horizontalSwipeMovesOnePageWithoutWrapping() {
        assertEquals(1, compatViewerSwipeTarget(0, -400f, 1_000f, 3))
        assertEquals(1, compatViewerSwipeTarget(2, 400f, 1_000f, 3))
        assertEquals(null, compatViewerSwipeTarget(0, 400f, 1_000f, 3))
        assertEquals(null, compatViewerSwipeTarget(2, -400f, 1_000f, 3))
        assertEquals(null, compatViewerSwipeTarget(0, -100f, 1_000f, 3))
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
        assertEquals(3f, compatViewerMaxZoomFactor(androidx.compose.ui.geometry.Size(2_000f, 1_000f), androidx.compose.ui.geometry.Size(1_000f, 500f)))
        assertEquals(COMPAT_VIEWER_MAX_ZOOM, compatViewerMaxZoomFactor(androidx.compose.ui.geometry.Size.Unspecified, androidx.compose.ui.geometry.Size(1f, 1f)))
        assertEquals(1f, compatViewerUserZoom(null))
        assertEquals(1f, compatViewerUserZoom(0f))
        assertEquals(COMPAT_VIEWER_MAX_ZOOM, compatViewerUserZoom(1f))
        assertEquals(3.5f, compatViewerUserZoom(0.5f))
        assertFalse(compatViewerIsZoomed(0f))
        assertFalse(compatViewerIsZoomed(0.005f))
        assertTrue(compatViewerIsZoomed(0.02f))
    }

    @Test
    fun theOneFingerZoomGoesInWhenSlidingUp() {
        assertTrue(compatViewerQuickScale(1f, -300f) > 2f)
        assertEquals(1f, compatViewerQuickScale(1f, 300f))
        assertEquals(COMPAT_VIEWER_MAX_ZOOM, compatViewerQuickScale(5f, -3_000f))
    }
}
