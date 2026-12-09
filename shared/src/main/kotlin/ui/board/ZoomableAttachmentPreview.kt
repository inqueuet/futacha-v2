package com.valoser.futacha.shared.ui.board

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.DynamicZoomSpec
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState

internal const val ATTACHMENT_PREVIEW_MAX_SCALE = 5f
internal const val ATTACHMENT_PREVIEW_DOUBLE_TAP_SCALE = 2.5f

/** A zoom and a move (the としあき viewer's video zoom). Offset is from the centre, in pixels of the box. */
internal data class AttachmentZoom(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    /** A pinch or a drag: zoom about [centroid], keep the picture over the box (it cannot be moved off to one side). */
    fun transformed(centroid: Offset, pan: Offset, zoom: Float, box: IntSize): AttachmentZoom {
        val nextScale = (scale * zoom).coerceIn(1f, ATTACHMENT_PREVIEW_MAX_SCALE)
        if (nextScale <= 1f) return AttachmentZoom()
        val centre = Offset(box.width / 2f, box.height / 2f)
        val fromCentre = centroid - centre
        // Keep the point under the fingers where it was, then follow the pan.
        val moved = (offset - fromCentre) * (nextScale / scale) + fromCentre + pan
        return AttachmentZoom(nextScale, clamp(moved, nextScale, box))
    }

    private fun clamp(offset: Offset, scale: Float, box: IntSize): Offset {
        val maxX = box.width * (scale - 1f) / 2f
        val maxY = box.height * (scale - 1f) / 2f
        return Offset(offset.x.coerceIn(-maxX, maxX), offset.y.coerceIn(-maxY, maxY))
    }
}

/**
 * A full-screen preview of an attachment that can be pinched, dragged and double-tapped (may 1447418590: the picture
 * chosen for a post could not be looked at closely). A single tap on the whole picture or the × closes it.
 * Owner 2026-12-09 (standard parts or well-known OSS): the zoom is Telephoto's, as in the viewers. Up to
 * [ATTACHMENT_PREVIEW_MAX_SCALE] times the fitted picture; a double tap goes to [ATTACHMENT_PREVIEW_DOUBLE_TAP_SCALE]
 * times around the tapped point, or back; a tap closes it only while it is not zoomed.
 */
@Composable
internal fun ZoomableAttachmentPreviewDialog(
    bytes: ByteArray,
    contentDescription: String,
    onClose: () -> Unit
) {
    FutachaAppLockAwareWindow { Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val zoomableState = key(bytes) { rememberZoomableState(zoomSpec = AttachmentPreviewZoomSpec) }
        val imageState = rememberZoomableImageState(zoomableState)
        val latestClose by rememberUpdatedState(onClose)
        Box(Modifier.fillMaxSize().background(Color.Black).testTag("attachment-zoom-preview")) {
            ZoomableAsyncImage(
                model = bytes,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
                state = imageState,
                imageLoader = LocalFutachaImageLoader.current,
                contentScale = ContentScale.Fit,
                onClick = { if (!attachmentPreviewIsZoomed(zoomableState.zoomFraction)) latestClose() },
                onDoubleClick = AttachmentPreviewDoubleTap
            )
            IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(4.dp)
                .testTag("attachment-zoom-close")) {
                Icon(Icons.Rounded.Close, contentDescription = "プレビューを閉じる", tint = Color.White)
            }
        }
    } }
}

/** Zoom limit: [ATTACHMENT_PREVIEW_MAX_SCALE] times the fitted picture (Telephoto counts against the picture's own pixels). */
private val AttachmentPreviewZoomSpec = DynamicZoomSpec { inputs ->
    ZoomSpec(maxZoomFactor = attachmentPreviewMaxZoomFactor(inputs.unscaledContentSize, inputs.scaledContentBounds.size))
}

internal fun attachmentPreviewMaxZoomFactor(unscaled: Size, fitted: Size): Float {
    if (!unscaled.isSpecified || !fitted.isSpecified || unscaled.maxDimension <= 0f || fitted.maxDimension <= 0f) {
        return ATTACHMENT_PREVIEW_MAX_SCALE
    }
    val fittedScale = fitted.maxDimension / unscaled.maxDimension
    return if (fittedScale.isFinite() && fittedScale > 0f) fittedScale * ATTACHMENT_PREVIEW_MAX_SCALE else ATTACHMENT_PREVIEW_MAX_SCALE
}

/** Zoomed at all (past 1% of the way to the limit): a tap no longer closes the preview. */
internal fun attachmentPreviewIsZoomed(zoomFraction: Float?): Boolean = (zoomFraction ?: 0f) > 0.01f

private val AttachmentPreviewDoubleTap = DoubleClickToZoomListener { state, centroid ->
    val scale = state.contentTransformation.takeIf { it.isSpecified }?.scale?.let { maxOf(it.scaleX, it.scaleY) }
    if (scale == null || attachmentPreviewIsZoomed(state.zoomFraction)) {
        state.resetZoom()
    } else {
        state.zoomTo(zoomFactor = scale * ATTACHMENT_PREVIEW_DOUBLE_TAP_SCALE, centroid = centroid)
    }
}
