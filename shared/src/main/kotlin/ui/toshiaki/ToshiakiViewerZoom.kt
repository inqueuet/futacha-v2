package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.unit.IntSize
import me.saket.telephoto.zoomable.DynamicZoomSpec
import me.saket.telephoto.zoomable.HardwareShortcutDetector
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.ZoomableState
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * The frozen modes' image viewer (としあき, ふたばー風, ふたったー風) zooms with Telephoto (owner 2026-12-09: standard parts or
 * well-known OSS), as ふたちゃ's does. These are the pieces they share; the page is ToshiakiViewerImagePage.
 */

/** Zoom limit: [TOSHIAKI_VIEWER_MAX_ZOOM] times the image as laid out (fit, width or original), as the hand-made zoom had. */
internal val ToshiakiViewerZoomSpec = DynamicZoomSpec { inputs ->
    ZoomSpec(maxZoomFactor = toshiakiViewerMaxZoomFactor(inputs.unscaledContentSize, inputs.scaledContentBounds.size))
}

/** Telephoto counts zoom against the image's own pixel size: the laid-out scale times [TOSHIAKI_VIEWER_MAX_ZOOM]. */
internal fun toshiakiViewerMaxZoomFactor(unscaled: Size, laidOut: Size): Float {
    if (!unscaled.isSpecified || !laidOut.isSpecified || unscaled.maxDimension <= 0f || laidOut.maxDimension <= 0f) {
        return TOSHIAKI_VIEWER_MAX_ZOOM
    }
    val baseScale = laidOut.maxDimension / unscaled.maxDimension
    return if (baseScale.isFinite() && baseScale > 0f) baseScale * TOSHIAKI_VIEWER_MAX_ZOOM else TOSHIAKI_VIEWER_MAX_ZOOM
}

/** The zoom over the laid-out image (1 = as laid out, [TOSHIAKI_VIEWER_MAX_ZOOM] = the limit), from Telephoto's zoom fraction. */
internal fun toshiakiViewerUserZoom(zoomFraction: Float?): Float =
    1f + (zoomFraction ?: 0f).coerceIn(0f, 1f) * (TOSHIAKI_VIEWER_MAX_ZOOM - 1f)

/** Zoomed past [TOSHIAKI_VIEWER_ZOOM_GESTURE_THRESHOLD]: the pager stops paging and the swipe to close is off. */
internal fun toshiakiViewerIsZoomed(zoomFraction: Float?): Boolean =
    toshiakiViewerUserZoom(zoomFraction) > TOSHIAKI_VIEWER_ZOOM_GESTURE_THRESHOLD

/**
 * The zoom as the viewer reports it (the accessibility state "拡大率 …% 位置 x,y"): the zoom over the laid-out image and
 * how far the image's centre is from the viewport's centre, in pixels.
 */
internal fun toshiakiViewerTelephotoTransform(state: ZoomableState, viewport: IntSize): ToshiakiViewerTransform {
    val transformation = state.contentTransformation
    if (!transformation.isSpecified) return ToshiakiViewerTransform()
    val zoom = (toshiakiViewerUserZoom(state.zoomFraction) * 100f).roundToInt() / 100f
    val bounds = state.transformedContentBounds
    val dx = bounds.center.x - viewport.width / 2f
    val dy = bounds.center.y - viewport.height / 2f
    // Whole pixels toward zero, as the hand-made zoom reported them (an odd viewport height is half a pixel off).
    return ToshiakiViewerTransform(zoom, Offset(dx.toInt().toFloat(), dy.toInt().toFloat()))
}

/** The scale Telephoto lays the image out at (no zoom), or null before it is shown. */
internal fun toshiakiViewerBaseScale(state: ZoomableState): Float? {
    val transformation = state.contentTransformation
    if (!transformation.isSpecified) return null
    val absolute = maxOf(transformation.scale.scaleX, transformation.scale.scaleY)
    val base = absolute / toshiakiViewerUserZoom(state.zoomFraction)
    return base.takeIf { it.isFinite() && it > 0f }
}

/** The image's own size (what the info dialog shows), from the shown bounds and the scale they are drawn at. */
internal fun toshiakiViewerContentSize(state: ZoomableState): IntSize? {
    val transformation = state.contentTransformation
    if (!transformation.isSpecified) return null
    val scaleX = transformation.scale.scaleX
    val scaleY = transformation.scale.scaleY
    if (!(scaleX > 0f) || !(scaleY > 0f)) return null
    val bounds = state.transformedContentBounds
    val width = (bounds.width / scaleX).roundToInt()
    val height = (bounds.height / scaleY).roundToInt()
    return if (width > 0 && height > 0) IntSize(width, height) else null
}

/** Keys as Telephoto's default; a plain mouse wheel or trackpad scroll zooms around the pointer, as the hand-made zoom did. */
internal object ToshiakiViewerShortcutDetector : HardwareShortcutDetector {
    override fun detectKey(event: KeyEvent) = HardwareShortcutDetector.Default.detectKey(event)

    override fun detectScroll(event: PointerEvent): HardwareShortcutDetector.ShortcutEvent? {
        val scrollY = event.changes.fold(0f) { acc, change -> acc + change.scrollDelta.y }
        if (scrollY == 0f) return null
        val pointer = event.changes.firstOrNull()?.position ?: Offset.Unspecified
        return HardwareShortcutDetector.ShortcutEvent.Zoom(
            direction = if (scrollY < 0f) HardwareShortcutDetector.ShortcutEvent.ZoomDirection.In
            else HardwareShortcutDetector.ShortcutEvent.ZoomDirection.Out,
            zoomFactor = (HardwareShortcutDetector.ShortcutEvent.DefaultZoomFactor / 2f) * abs(scrollY),
            centroid = pointer
        )
    }
}
