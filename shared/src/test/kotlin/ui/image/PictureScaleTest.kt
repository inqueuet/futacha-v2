package com.valoser.futacha.shared.ui.image

import androidx.compose.ui.unit.dp
import coil3.decode.DecodeUtils
import coil3.size.Scale
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PictureScaleTest {
    @Test fun aCellAsksForAtLeastItsOwnSideOnEveryScreen() {
        for (width in listOf(320, 411, 600, 800, 1280)) for (columns in 1..10) for (density in listOf(1f, 1.5f, 2f, 2.625f, 3f, 3.5f, 4f)) {
            val side = gridCellSide(width.dp, columns, 4.dp, 24.dp)
            val laidOut = ((width * density - 24 * density - 4 * density * (columns - 1)) / columns)
            assertTrue(pictureBoxPx(side, density) >= laidOut - 0.01f || laidOut < 1f, "$width dp, $columns columns, $density")
        }
        // The size it used to ask for whatever the cell was: 50 dp, 131 px at 2.625, for a cell of 194.2 px.
        assertEquals(195, pictureBoxPx(gridCellSide(411.4f.dp, 5, 4.dp, 24.dp), 2.625f))
    }

    @Test fun aCroppedPictureReachesTheBoxWithItsShortSide() {
        for ((width, height) in listOf(250 to 140, 140 to 250, 250 to 250, 250 to 60, 80 to 250)) for (box in listOf(50, 131, 216, 400)) {
            val fill = min(1.0, DecodeUtils.computeSizeMultiplier(width, height, box, box, Scale.FILL))
            assertTrue(min(width, height) * fill >= min(box, min(width, height)) - 0.01, "$width×$height in $box")
            val fit = min(1.0, DecodeUtils.computeSizeMultiplier(width, height, box, box, Scale.FIT))
            assertTrue(max(width, height) * fit <= box + 0.01, "$width×$height in $box")
        }
    }
}
