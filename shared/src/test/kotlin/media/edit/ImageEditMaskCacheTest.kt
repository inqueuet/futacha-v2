package com.valoser.futacha.shared.media.edit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The preview keeps the brush mask between edits and draws only what was added. It must give the very pixels a whole
 * render gives, through drags, new strokes, erasing, undo and a render stopped half way, and a long drag must not cost
 * the whole stroke again on every point.
 */
class ImageEditMaskCacheTest {
    private val raster = EditRaster(64, 48, IntArray(64 * 48) { (it * 2654435761L).toInt() or 0xff000000.toInt() })

    private fun stroke(points: Int, erase: Boolean = false, shift: Float = 0f) =
        EditStroke(List(points) { EditPoint((.1f + it * .013f + shift).coerceAtMost(1f), (.2f + (it % 7) * .05f).coerceAtMost(1f)) }, .08f, erase)

    private suspend fun assertSame(cache: ImageEditMaskCache, document: ImageEditDocument) {
        assertContentEquals(renderImageEdit(raster, document).argb, renderImageEdit(raster, document, cache).argb)
    }

    @Test
    fun theCachedPreviewMatchesAWholeRender() = runBlocking<Unit> {
        val cache = ImageEditMaskCache()
        val first = stroke(40)
        // A drag, point by point.
        for (n in 1..first.points.size) assertSame(cache, ImageEditDocument(strokes = listOf(first.copy(points = first.points.take(n)))))
        // A second stroke, then an eraser across both.
        val second = stroke(20, shift = .3f)
        assertSame(cache, ImageEditDocument(strokes = listOf(first, second.copy(points = second.points.take(5)))))
        assertSame(cache, ImageEditDocument(strokes = listOf(first, second)))
        val eraser = stroke(30, erase = true, shift = .05f)
        assertSame(cache, ImageEditDocument(strokes = listOf(first, second, eraser.copy(points = eraser.points.take(3)))))
        assertSame(cache, ImageEditDocument(strokes = listOf(first, second, eraser)))
        // Undo, a stroke put back changed, and starting over.
        assertSame(cache, ImageEditDocument(strokes = listOf(first, second)))
        assertSame(cache, ImageEditDocument(strokes = listOf(first, second.copy(erase = true))))
        assertSame(cache, ImageEditDocument(strokes = listOf(first)))
        assertSame(cache, ImageEditDocument())
        // Another picture of the same size.
        val other = EditRaster(64, 48, IntArray(64 * 48) { 0xff336699.toInt() })
        val document = ImageEditDocument(strokes = listOf(first))
        assertContentEquals(renderImageEdit(other, document).argb, renderImageEdit(other, document, cache).argb)
    }

    @Test
    fun aRenderStoppedHalfWayIsNotReused() = runBlocking<Unit> {
        val cache = ImageEditMaskCache()
        val first = stroke(40)
        assertSame(cache, ImageEditDocument(strokes = listOf(first.copy(points = first.points.take(10)))))
        val stopped = Job().also { it.cancel() }
        assertFailsWith<CancellationException> {
            withContext(stopped) { renderImageEdit(raster, ImageEditDocument(strokes = listOf(first, stroke(20, erase = true))), cache) }
        }
        assertSame(cache, ImageEditDocument(strokes = listOf(first.copy(points = first.points.take(20)))))
    }

    @Test
    fun aLongDragCostsOnlyItsNewPoints() = runBlocking<Unit> {
        val big = EditRaster(2048, 2048, IntArray(2048 * 2048) { -1 })
        val path = List(2048) { EditPoint(.45f + (it % 30) * .003f, .50f) }
        val cache = ImageEditMaskCache()
        renderImageEdit(big, ImageEditDocument(strokes = listOf(EditStroke(path.take(2047), .3f, false))), cache)
        val whole = System.nanoTime()
        renderImageEdit(big, ImageEditDocument(strokes = listOf(EditStroke(path, .3f, false))))
        val wholeMillis = (System.nanoTime() - whole) / 1_000_000
        val step = System.nanoTime()
        renderImageEdit(big, ImageEditDocument(strokes = listOf(EditStroke(path, .3f, false))), cache)
        val stepMillis = (System.nanoTime() - step) / 1_000_000
        assertTrue(stepMillis * 4 < wholeMillis, "one more point took $stepMillis ms, the whole stroke $wholeMillis ms")
    }
}
