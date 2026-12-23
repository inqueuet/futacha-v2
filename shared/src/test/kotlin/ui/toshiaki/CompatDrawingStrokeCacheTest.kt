package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class CompatDrawingStrokeCacheTest {
    private val width = 120
    private val height = 48
    private val background = Color(TOSHIAKI_DRAWING_CANVAS_COLOR_ARGB)

    private fun render(block: DrawScope.() -> Unit): IntArray {
        return renderSized(width, height, block)
    }

    private fun renderSized(width: Int, height: Int, block: DrawScope.() -> Unit): IntArray {
        val bitmap = ImageBitmap(width, height)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), Size(width.toFloat(), height.toFloat())) {
            drawRect(background)
            block()
        }
        val map = bitmap.toPixelMap()
        return IntArray(width * height) { map[it % width, it / width].toArgb() }
    }

    private fun stroke(color: Color, vararg points: Pair<Float, Float>) = ToshiakiDrawingStroke(
        colorArgb = color.toArgb(),
        widthPx = 6f,
        points = points.map { ToshiakiDrawingPoint(it.first, it.second) }
    )

    @Test
    fun appendedStrokesAreRasterisedOnceAndMatchDirectDrawing() {
        val cache = ToshiakiDrawingStrokeCache()
        val strokes = mutableListOf(stroke(Color.Black, 5f to 5f, 60f to 30f))
        render { cache.draw(this, strokes) }
        strokes += stroke(Color.Red, 10f to 40f, 110f to 8f, 90f to 44f)
        strokes += stroke(Color.Blue, 30f to 20f)
        render { cache.draw(this, strokes) }
        val cached = render { cache.draw(this, strokes) }

        // Each stroke drawn once in total, not once per frame.
        assertEquals(3, cache.rasterisedStrokeCount)
        val direct = render { strokes.forEach { drawCompatDrawingStroke(it) } }
        assertPixelsClose(direct, cached)
    }

    @Test
    fun undoRedoAndClearRenderTheCurrentListOnly() {
        val cache = ToshiakiDrawingStrokeCache()
        val first = stroke(Color.Black, 5f to 5f, 60f to 30f)
        val second = stroke(Color.Red, 10f to 40f, 110f to 8f)
        val strokes = mutableListOf(first, second)
        render { cache.draw(this, strokes) }

        strokes.removeAt(strokes.lastIndex) // Undo
        val afterUndo = render { cache.draw(this, strokes) }
        assertPixelsClose(render { drawCompatDrawingStroke(first) }, afterUndo)

        strokes += second // Redo
        val afterRedo = render { cache.draw(this, strokes) }
        assertPixelsClose(render { drawCompatDrawingStroke(first); drawCompatDrawingStroke(second) }, afterRedo)

        // Undo followed by a new stroke within one frame must not reuse the old bitmap.
        strokes.removeAt(strokes.lastIndex)
        val replacement = stroke(Color.Blue, 100f to 40f, 20f to 10f)
        strokes += replacement
        val afterReplace = render { cache.draw(this, strokes) }
        assertPixelsClose(render { drawCompatDrawingStroke(first); drawCompatDrawingStroke(replacement) }, afterReplace)

        strokes.clear()
        assertPixelsClose(render { }, render { cache.draw(this, strokes) })
    }

    @Test
    fun logicalStrokesRerasteriseAtTheNewPhysicalSizeAndKeepTheAppendCache() {
        val cache = ToshiakiDrawingStrokeCache()
        val logicalSize = Size(344f, 135f)
        val strokes = mutableListOf(stroke(Color.Red, 280f to 30f), stroke(Color.Blue, 280f to 100f))
        val wide = renderSized(688, 270) { cache.draw(this, strokes, logicalSize) }
        assertEquals(Color.Red.toArgb(), wide[60 * 688 + 560])
        assertEquals(Color.Blue.toArgb(), wide[200 * 688 + 560])
        val small = renderSized(344, 135) { cache.draw(this, strokes, logicalSize) }
        assertEquals(Color.Red.toArgb(), small[30 * 344 + 280])
        assertEquals(Color.Blue.toArgb(), small[100 * 344 + 280])
        assertEquals(4, cache.rasterisedStrokeCount)
        strokes += stroke(Color.Black, 80f to 70f)
        val appended = renderSized(344, 135) { cache.draw(this, strokes, logicalSize) }
        assertEquals(Color.Black.toArgb(), appended[70 * 344 + 80])
        renderSized(344, 135) { cache.draw(this, strokes, logicalSize) }
        assertEquals(5, cache.rasterisedStrokeCount)
        val grown = renderSized(688, 270) { cache.draw(this, strokes, logicalSize) }
        assertEquals(Color.Red.toArgb(), grown[60 * 688 + 560])
        assertEquals(Color.Black.toArgb(), grown[140 * 688 + 160])
        assertEquals(8, cache.rasterisedStrokeCount)
    }

    @Test
    fun aChangedLogicalSpaceInvalidatesTheBitmapEvenWhenItsPhysicalSizeStaysTheSame() {
        val cache = ToshiakiDrawingStrokeCache()
        val strokes = listOf(stroke(Color.Red, 30f to 30f))
        val first = render { cache.draw(this, strokes, Size(120f, 48f)) }
        val second = render { cache.draw(this, strokes, Size(240f, 96f)) }
        assertEquals(Color.Red.toArgb(), first[30 * width + 30])
        assertEquals(background.toArgb(), second[30 * width + 30])
        assertNotEquals(background.toArgb(), second[15 * width + 15])
        assertEquals(2, cache.rasterisedStrokeCount)
    }

    /** L68: an Undo of a large drawing redraws from the nearest kept copy, not every stroke. */
    @Test
    fun anUndoRedrawsFromTheNearestCopyNotEveryStroke() {
        val cache = ToshiakiDrawingStrokeCache()
        val colors = listOf(Color.Black, Color.Red, Color.Blue)
        val strokes = MutableList(100) { stroke(colors[it % 3], (it % 110).toFloat() + 5f to 5f + it % 40, 60f to (it % 44).toFloat()) }
        render { cache.draw(this, strokes) }
        assertEquals(100, cache.rasterisedStrokeCount)

        strokes.removeAt(strokes.lastIndex) // Undo
        val afterUndo = render { cache.draw(this, strokes) }
        kotlin.test.assertTrue(cache.rasterisedStrokeCount - 100 < TOSHIAKI_DRAWING_CHECKPOINT_STROKES,
            "one Undo redrew ${cache.rasterisedStrokeCount - 100} strokes")
        assertPixelsClose(render { strokes.forEach { drawCompatDrawingStroke(it) } }, afterUndo)

        repeat(40) { strokes.removeAt(strokes.lastIndex) } // Undo, Undo, ...
        val deeper = render { cache.draw(this, strokes) }
        assertPixelsClose(render { strokes.forEach { drawCompatDrawingStroke(it) } }, deeper)

        strokes += stroke(Color.Red, 2f to 2f, 118f to 46f) // a new stroke after the Undos
        val redrawn = render { cache.draw(this, strokes) }
        assertPixelsClose(render { strokes.forEach { drawCompatDrawingStroke(it) } }, redrawn)

        strokes[0] = stroke(Color.Blue, 100f to 4f) // an early stroke changed: from the start
        val changed = render { cache.draw(this, strokes) }
        assertPixelsClose(render { strokes.forEach { drawCompatDrawingStroke(it) } }, changed)
    }

    private fun assertPixelsClose(expected: IntArray, actual: IntArray) {
        var maxDelta = 0
        for (index in expected.indices) {
            for (shift in intArrayOf(0, 8, 16, 24)) {
                val delta = kotlin.math.abs((expected[index] ushr shift and 0xFF) - (actual[index] ushr shift and 0xFF))
                if (delta > maxDelta) maxDelta = delta
            }
        }
        // Compositing a premultiplied layer can differ by rounding only. Android's canvas rounds an Undo redrawn
        // from a checkpoint copy up to 3 of 255 (desktop Skia: 2); approved 2026-11-25. On a Linux host the same
        // Robolectric canvas rounds up to 4 (x86_64 Ubuntu, 2026-12-04); the owner approved 4 there on 2026-12-04.
        val allowed = if (System.getProperty("os.name").orEmpty().startsWith("Linux")) 4 else 3
        kotlin.test.assertTrue(maxDelta <= allowed, "max channel delta $maxDelta (allowed $allowed)")
    }

    /** A frame draws only the points added since the last one, and the picture is the one a whole redraw gives. */
    @Test
    fun aGrowingStrokeIsDrawnPieceByPiece() {
        val cache = ToshiakiActiveStrokeCache()
        val points = List(200) { index -> (index * 0.5f + 5f) to (20f + index % 7) }
        var last = IntArray(0)
        for (count in 1..points.size) {
            last = render { cache.draw(this, 1, stroke(Color.Red, *points.take(count).toTypedArray()), size) }
        }
        // The dot, the first line with it, then one piece a frame.
        assertEquals(1 + 2 + (points.size - 2), cache.drawnPieces)
        assertPixelsClose(render { drawCompatDrawingStroke(stroke(Color.Red, *points.toTypedArray())) }, last)
        val next = stroke(Color.Blue, *points.reversed().toTypedArray())
        val second = render { cache.draw(this, 2, next, size) }
        assertPixelsClose(render { drawCompatDrawingStroke(next) }, second)
    }

    /** A whole redraw makes only the copies it keeps. */
    @Test
    fun aWholeRedrawMakesNoCopyItThrowsAway() {
        val strokes = List(60) { stroke(Color.Black, 5f + it % 12 * 9.5f to 4f + it / 12 * 9.5f, 6f + it % 12 * 9.5f to 4f + it / 12 * 9.5f) } // apart: each edge is blended once
        var bytes = 0L
        render { bytes = size.width.toLong() * size.height.toLong() * 4 }
        val cache = ToshiakiDrawingStrokeCache(checkpointEvery = 10, checkpointBytes = bytes * 2)
        val drawn = render { cache.draw(this, strokes) }
        assertEquals(2, cache.checkpointBitmapsMade)
        assertPixelsClose(render { strokes.forEach { drawCompatDrawingStroke(it) } }, drawn)
        val undone = render { cache.draw(this, strokes.dropLast(5)) }
        assertPixelsClose(render { strokes.dropLast(5).forEach { drawCompatDrawingStroke(it) } }, undone)
    }
}
