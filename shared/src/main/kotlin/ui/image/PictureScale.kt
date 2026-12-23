package com.valoser.futacha.shared.ui.image

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import coil3.request.ImageRequest
import coil3.size.Scale
import kotlin.math.ceil

/**
 * How a picture covers the size its request asks for, as it is drawn: [crop] fills the box (the short side reaches it),
 * otherwise the whole picture fits inside (the long side reaches it). A cropped picture asked for as a fitted one is
 * decoded with its short side below the box and stretched to it: a wide thumbnail in a square cell was blurred.
 * Every request that says a size says this too (PictureScaleArchitectureTest).
 */
internal fun ImageRequest.Builder.drawnCropped(crop: Boolean): ImageRequest.Builder =
    scale(if (crop) Scale.FILL else Scale.FIT)

/** [side] in whole pixels, rounded up: a picture is never asked for one pixel below the box it fills. */
internal fun pictureBoxPx(side: Dp, density: Float): Int = ceil(side.value * density).toInt().coerceAtLeast(1)

@Composable
internal fun pictureBoxPx(side: Dp): Int = pictureBoxPx(side, LocalDensity.current.density)

/** The side of a cell of a grid [width] wide: [columns] cells, [gap] between them and [edges] outside them in all. */
internal fun gridCellSide(width: Dp, columns: Int, gap: Dp, edges: Dp): Dp {
    val count = columns.coerceAtLeast(1)
    return ((width - edges - gap * (count - 1)) / count).coerceAtLeast(Dp(1f))
}
