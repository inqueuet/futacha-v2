package com.valoser.futacha.shared.ui.image

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.size.Precision

/**
 * A request for [data] decoded no larger than [width] × [height] (rounded to pixels, at least 1) for a painter:
 * `rememberAsyncImagePainter` takes no size from its layout, and a request without one decodes the whole original into
 * the memory cache (PainterSizeArchitectureTest). The size is a bound, not exact: a smaller picture stays as it is.
 * [crop]: whether it is drawn cropped to the box (see [drawnCropped]). An address follows 「サムネイルのGIFを動かす」.
 */
@Composable
fun rememberImageRequestWithin(data: Any, width: Dp, height: Dp = width, crop: Boolean): ImageRequest {
    val density = LocalDensity.current
    val widthPx = with(density) { width.roundToPx() }.coerceAtLeast(1)
    val heightPx = with(density) { height.roundToPx() }.coerceAtLeast(1)
    return rememberImageRequestWithinPx(data, widthPx, heightPx, crop)
}

/** [rememberImageRequestWithin] for a bound already in pixels (a window's size). */
@Composable
fun rememberImageRequestWithinPx(data: Any, widthPx: Int, heightPx: Int, crop: Boolean): ImageRequest {
    val context = LocalPlatformContext.current
    val width = widthPx.coerceAtLeast(1)
    val height = heightPx.coerceAtLeast(1)
    val still = thumbnailStaysStill(data as? String, LocalThumbnailGifAnimation.current)
    return remember(context, data, width, height, crop, still) {
        ImageRequest.Builder(context).data(data).size(width, height).drawnCropped(crop).precision(Precision.INEXACT)
            .stillPicture(still).build()
    }
}
