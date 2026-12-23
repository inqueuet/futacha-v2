package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs

internal const val TOSHIAKI_VIEWER_DISMISS_DISTANCE_FRACTION = 0.2f
internal const val TOSHIAKI_VIEWER_DISMISS_VELOCITY_MULTIPLIER = 2f
internal const val TOSHIAKI_VIEWER_RUBBER_BAND_RESISTANCE = 2f
internal const val TOSHIAKI_VIEWER_RESET_SPRING_STIFFNESS = 1500f
internal const val TOSHIAKI_VIEWER_MAX_ZOOM = 6f
internal const val TOSHIAKI_VIEWER_ZOOM_GESTURE_THRESHOLD = 1.05f
/** The zoom a double tap goes to where the double-tap zoom is asked for (ふたばー風 only; the others cycle the display modes). */
internal const val TOSHIAKI_VIEWER_DOUBLE_TAP_ZOOM = 2f
internal const val TOSHIAKI_VIEWER_PAGE_SWIPE_FRACTION = 0.2f

/**
 * Transform state owned by the viewer screen rather than a pager item.
 * HorizontalPager is allowed to dispose and recreate off-screen pages; keeping
 * this state in the item made a decoded-source replacement appear to snap the
 * image back to the centre.
 */
internal data class ToshiakiViewerTransform(
    val scale: Float = 1f,
    val translation: Offset = Offset.Zero
)

internal fun toshiakiViewerSwipeTarget(
    currentPage: Int,
    dragDistancePx: Float,
    viewportWidthPx: Float,
    pageCount: Int
): Int? {
    if (!dragDistancePx.isFinite() || !viewportWidthPx.isFinite() || viewportWidthPx <= 0f) return null
    if (pageCount <= 1 || kotlin.math.abs(dragDistancePx) < viewportWidthPx * TOSHIAKI_VIEWER_PAGE_SWIPE_FRACTION) {
        return null
    }
    val direction = if (dragDistancePx < 0f) 1 else -1
    return (currentPage + direction).takeIf { it in 0 until pageCount }
}

internal fun dampCompatViewerVerticalDrag(deltaPx: Float): Float =
    deltaPx / TOSHIAKI_VIEWER_RUBBER_BAND_RESISTANCE

internal fun renderCompatViewerVerticalOffset(
    rawOffsetPx: Float,
    dismissalAnimating: Boolean
): Float = if (dismissalAnimating) rawOffsetPx else dampCompatViewerVerticalDrag(rawOffsetPx)

internal fun shouldDismissCompatViewer(
    offsetPx: Float,
    velocityPxPerSecond: Float,
    viewportHeightPx: Float
): Boolean {
    if (!viewportHeightPx.isFinite() || viewportHeightPx <= 0f) return false
    return abs(offsetPx) >= viewportHeightPx * TOSHIAKI_VIEWER_DISMISS_DISTANCE_FRACTION ||
        abs(velocityPxPerSecond) >= viewportHeightPx * TOSHIAKI_VIEWER_DISMISS_VELOCITY_MULTIPLIER
}

/** The way a finger slides to zoom in with the one-finger zoom (tap, touch again, hold and slide). */
internal enum class ViewerQuickZoomIn {
    /** As maps and other viewers on Android do (asked for by the people using としあき(仮)). */
    SLIDING_DOWN,

    /** ふたばー風. */
    SLIDING_UP
}

/** One-finger zoom: 300px the way that zooms in is ×e, the other way shrinks as much; kept within 1..max. */
internal fun toshiakiViewerQuickScale(startScale: Float, dragY: Float, zoomIn: ViewerQuickZoomIn): Float {
    val towardsIn = when (zoomIn) {
        ViewerQuickZoomIn.SLIDING_DOWN -> dragY
        ViewerQuickZoomIn.SLIDING_UP -> -dragY
    }
    return (startScale * kotlin.math.exp(towardsIn / 300f)).coerceIn(1f, TOSHIAKI_VIEWER_MAX_ZOOM)
}
