package com.valoser.futacha.shared.ui.toshiaki

import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import com.valoser.futacha.shared.state.classicstore.classicDrawingFileName

class CompatDrawingRenderSupportTest {
    @Test
    fun drawingSurfaceMatchesTheReferenceDimensionsAndBackground() {
        assertEquals(0.9f, TOSHIAKI_DRAWING_WIDTH_FRACTION)
        assertEquals(344f / 135f, TOSHIAKI_DRAWING_ASPECT_RATIO)
        assertEquals(0xFFFFFFEEL, TOSHIAKI_DRAWING_SURROUNDING_COLOR_ARGB)
        assertEquals(0xFFF0E0D6L, TOSHIAKI_DRAWING_CANVAS_COLOR_ARGB)
        assertEquals(344, TOSHIAKI_DRAWING_OUTPUT_WIDTH_PX)
        assertEquals(135, TOSHIAKI_DRAWING_OUTPUT_HEIGHT_PX)
    }

    @Test
    fun drawingBrushesAndTwelveColorPickerMatchReference() {
        assertEquals(ToshiakiDrawingBrush(0xFF800000, 6), ToshiakiDrawingBrush(TOSHIAKI_DRAWING_MAIN_COLOR_ARGB, TOSHIAKI_DRAWING_MAIN_SIZE))
        assertEquals(18f, ToshiakiDrawingBrush(TOSHIAKI_DRAWING_MAIN_COLOR_ARGB, TOSHIAKI_DRAWING_MAIN_SIZE).widthPx)
        assertEquals(ToshiakiDrawingBrush(0xFFF0E0D6, 24), ToshiakiDrawingBrush(TOSHIAKI_DRAWING_SUB_COLOR_ARGB, TOSHIAKI_DRAWING_SUB_SIZE))
        assertEquals(72f, ToshiakiDrawingBrush(TOSHIAKI_DRAWING_SUB_COLOR_ARGB, TOSHIAKI_DRAWING_SUB_SIZE).widthPx)
        assertEquals(
            listOf(
                0xFF000000, 0xFF808080, 0xFF800000, 0xFFF0E0D6,
                0xFFFFFFFF, 0xFFEC3323, 0xFFF8991D, 0xFFF6EB39,
                0xFF64AD3B, 0xFF0791CC, 0xFF7C3692, 0xFFF19EC2
            ),
            toshiakiDrawingReferencePresets
        )
    }

    @Test
    fun drawingStrokesAreScaledIntoTheReference344By135Png() {
        val scaled = scaleCompatDrawingStrokesForReferencePng(
            listOf(
                ToshiakiDrawingStroke(
                    colorArgb = 0xFF800000.toInt(),
                    widthPx = 36f,
                    points = listOf(ToshiakiDrawingPoint(688f, 270f))
                )
            ),
            sourceWidthPx = 688,
            sourceHeightPx = 270
        ).single()

        assertEquals(18f, scaled.widthPx)
        assertEquals(344f, scaled.points.single().x)
        assertEquals(135f, scaled.points.single().y)
        assertEquals("drawing_19700101_000000.png", classicDrawingFileName(0L, TimeZone.UTC))
    }

    @Test
    fun pointsFromDifferentCanvasSizesShareTheSameReferenceCoordinates() {
        assertEquals(ToshiakiDrawingPoint(280f, 100f),
            toshiakiDrawingReferencePoint(ToshiakiDrawingPoint(560f, 200f), 688, 270))
        assertEquals(ToshiakiDrawingPoint(280f, 100f),
            toshiakiDrawingReferencePoint(ToshiakiDrawingPoint(280f, 100f), 344, 135))
        // Fractional and outside-canvas input is retained; drawing clips at render time.
        assertEquals(ToshiakiDrawingPoint(-0.125f, 140.25f),
            toshiakiDrawingReferencePoint(ToshiakiDrawingPoint(-0.25f, 280.5f), 688, 270))
    }

    @Test
    fun brushWidthIsConvertedAtContactWithoutChangingExistingLogicalStrokes() {
        val widthAtContact = toshiakiDrawingReferenceWidth(18f, 688, 270)
        assertEquals(9f, widthAtContact)
        assertEquals(18f, toshiakiDrawingReferenceWidth(18f, 344, 135))
        val held = ToshiakiDrawingStroke(0, widthAtContact, listOf(ToshiakiDrawingPoint(280f, 100f)))
        assertEquals(held, scaleCompatDrawingStrokesForReferencePng(listOf(held), 344, 135).single())
    }

    @Test
    fun referenceExportRetainsTheExistingMinimumOnePixelWidth() {
        val stroke = ToshiakiDrawingStroke(0, 0.125f, listOf(ToshiakiDrawingPoint(50.125f, 30.5f)))
        val exported = scaleCompatDrawingStrokesForReferencePng(listOf(stroke), 344, 135).single()
        assertEquals(1f, exported.widthPx)
        assertEquals(stroke.points, exported.points)
    }

    @Test
    fun referenceInputRejectsAnUninitialisedCanvas() {
        assertFailsWith<IllegalArgumentException> { toshiakiDrawingReferencePoint(ToshiakiDrawingPoint(0f, 0f), 0, 135) }
        assertFailsWith<IllegalArgumentException> { toshiakiDrawingReferenceWidth(18f, 344, 0) }
    }

    @Test
    fun rejectsDimensionsWhosePixelCountExceedsSafeLimit() {
        assertFailsWith<IllegalArgumentException> {
            validateCompatDrawingRender(emptyList(), 100_000, 100_000)
        }
    }

    @Test
    fun rejectsExcessiveStrokeCount() {
        val stroke = ToshiakiDrawingStroke(0, 1f, emptyList())
        assertFailsWith<IllegalArgumentException> {
            validateCompatDrawingRender(
                List(100_001) { stroke },
                100,
                100
            )
        }
    }
}
