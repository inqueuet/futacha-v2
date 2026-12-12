package com.valoser.futacha.shared.media.edit


import androidx.compose.ui.graphics.ImageBitmap
import coil3.Image
import coil3.request.ImageRequest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.*
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil3.request.allowHardware
import coil3.toBitmap
import java.io.ByteArrayOutputStream
import kotlin.math.min
import kotlin.math.roundToInt

internal const val IMAGE_EDIT_MAX_EDGE = 2048
internal data class EditRaster(val width: Int, val height: Int, val argb: IntArray) {
    init { require(width in 1..IMAGE_EDIT_MAX_EDGE && height in 1..IMAGE_EDIT_MAX_EDGE && argb.size == width * height) }
}

/**
 * The brush mask of the strokes drawn so far, kept between previews: an edit that only adds points (a drag) or
 * strokes draws just the new segments, instead of every segment again (2,048 points of a wide brush took most of a
 * second). Anything else (undo, another picture) starts it again. One preview uses it at a time.
 */
internal class ImageEditMaskCache {
    private var original: EditRaster? = null
    private var strokes: List<EditStroke> = emptyList()
    private var mask: ByteArray? = null

    /** The mask for [document]'s strokes on [raster]; the array is this cache's own (read it, do not keep it). */
    internal suspend fun maskFor(raster: EditRaster, document: ImageEditDocument): ByteArray {
        val drawn = strokes
        val kept = mask
        val extends = kept != null && original === raster && drawn.size <= document.strokes.size &&
            drawn.indices.all { i ->
                val now = document.strokes[i]; val before = drawn[i]
                if (i < drawn.size - 1) now == before
                else now.diameter == before.diameter && now.erase == before.erase &&
                    now.points.size >= before.points.size && now.points.subList(0, before.points.size) == before.points
            }
        val target = if (extends) kept!! else ByteArray(raster.width * raster.height)
        // Marked unusable while it changes: a render cancelled half way must not leave a half-drawn mask for the next.
        mask = null
        val from = if (extends) drawn.size - 1 else 0
        for (s in from.coerceAtLeast(0) until document.strokes.size) {
            val stroke = document.strokes[s]
            val start = if (extends && s == drawn.size - 1) drawn[s].points.size else 0
            rasterizeImageEditStroke(target, raster.width, raster.height, stroke, start)
        }
        original = raster
        strokes = document.strokes
        mask = target
        return target
    }
}

/** Marks [stroke]'s segments from [fromPoint] on in [mask] (1 painted, 0 erased), in the order they were drawn. */
private suspend fun rasterizeImageEditStroke(mask: ByteArray, w: Int, h: Int, stroke: EditStroke, fromPoint: Int = 0) {
    val context = currentCoroutineContext()
    val radius = max(0.5f, stroke.diameter * min(w, h) / 2)
    for (i in fromPoint until stroke.points.size) {
        context.ensureActive()
        val a = stroke.points[max(0, i - 1)]; val b = stroke.points[i]
        val ax = a.x * w; val ay = a.y * h; val bx = b.x * w; val by = b.y * h
        val dx = bx - ax; val dy = by - ay; val length2 = dx * dx + dy * dy
        val x0 = floor(min(ax, bx) - radius).toInt().coerceIn(0, w)
        val x1 = ceil(max(ax, bx) + radius).toInt().coerceIn(0, w)
        val y0 = floor(min(ay, by) - radius).toInt().coerceIn(0, h)
        val y1 = ceil(max(ay, by) + radius).toInt().coerceIn(0, h)
        for (y in y0 until y1) {
            if (y % 32 == 0) context.ensureActive()
            for (x in x0 until x1) {
                val t = if (length2 == 0f) 0f else (((x + .5f - ax) * dx + (y + .5f - ay) * dy) / length2).coerceIn(0f, 1f)
                val px = x + .5f - ax - t * dx; val py = y + .5f - ay - t * dy
                if (px * px + py * py <= radius * radius) mask[y * w + x] = if (stroke.erase) 0 else 1
            }
        }
    }
}

/**
 * Used for both preview and export. The input pixels are immutable. The preview passes its [maskCache]; the export
 * does not, so what is saved is always drawn whole.
 */
internal suspend fun renderImageEdit(original: EditRaster, document: ImageEditDocument, maskCache: ImageEditMaskCache? = null): EditRaster {
    document.validated()
    val context = currentCoroutineContext()
    val w = original.width; val h = original.height
    val output = original.argb.copyOf()
    val mask = if (maskCache != null) maskCache.maskFor(original, document)
    else ByteArray(output.size).also { fresh -> document.strokes.forEach { rasterizeImageEditStroke(fresh, w, h, it) } }
    // 11-12: the block size depends only on the fraction, so it is worked out once per pass, not for every pixel.
    fun blockFor(fraction: Float): Int = (min(w, h) * fraction).roundToInt().coerceAtLeast(1)
    fun sample(x: Int, y: Int, block: Int): Int {
        val sx = (x / block * block + block / 2).coerceAtMost(w - 1)
        val sy = (y / block * block + block / 2).coerceAtMost(h - 1)
        return opaqueOnWhite(original.argb[sy * w + sx])
    }
    val brushBlock = blockFor(document.brushBlockFraction)
    for (y in 0 until h) {
        if (y % 32 == 0) context.ensureActive()
        for (x in 0 until w) {
            val i = y * w + x
            output[i] = opaqueOnWhite(output[i])
            if (mask[i].toInt() != 0) output[i] = blend(output[i], sample(x, y, brushBlock), document.brushOpacity)
        }
    }
    fun visit(region: EditRegion, edit: (Int, Int, Int) -> Int) {
        val b = region.bounds
        val contour = region.contour?.dilated(region.contourMargin)
        // Cover edge pixels conservatively; no gaps when two adjacent regions meet.
        val x0 = floor(b.left * w).toInt().coerceIn(0, w)
        val x1 = ceil((b.left + b.width) * w).toInt().coerceIn(0, w)
        val y0 = floor(b.top * h).toInt().coerceIn(0, h)
        val y1 = ceil((b.top + b.height) * h).toInt().coerceIn(0, h)
        for (y in y0 until y1) {
            if (y % 32 == 0) context.ensureActive()
            for (x in x0 until x1) {
                if (contour == null || contour.intersects((x.toFloat() / w - b.left) / b.width,
                    (y.toFloat() / h - b.top) / b.height, ((x + 1f) / w - b.left) / b.width,
                    ((y + 1f) / h - b.top) / b.height)) output[y * w + x] = edit(x, y, output[y * w + x])
            }
        }
    }
    for (region in document.regions.sortedBy { it.blockFraction }) {
        if (region.style == EditStyle.MOSAIC) {
            val block = blockFor(region.blockFraction)
            visit(region) { x, y, _ -> sample(x, y, block) }
        }
    }
    // Apply covers last: a lighter overlapping mosaic must never uncover black paint.
    for (region in document.regions) {
        val darkness = if (region.style == EditStyle.BLACK) 1f else region.darkness
        if (darkness > 0f) visit(region) { _, _, color -> blend(color, 0xff000000.toInt(), darkness) }
    }
    context.ensureActive()
    return EditRaster(w, h, output)
}

// 11-12: an opaque pixel (nearly every photo pixel) is already what the blend returns at alpha 1, so it skips the
// float maths; the result is the same bit for bit (ImageEditRenderEquivalenceTest).
private fun opaqueOnWhite(argb: Int): Int =
    if (argb ushr 24 == 255) argb else blend(0xffffffff.toInt(), argb, ((argb ushr 24) and 255) / 255f)
private fun blend(from: Int, to: Int, alpha: Float): Int {
    fun channel(shift: Int): Int = ((((from ushr shift) and 255) * (1 - alpha) + ((to ushr shift) and 255) * alpha).roundToInt()).coerceIn(0, 255)
    return (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

internal fun configureImageEditDecode(builder: ImageRequest.Builder) = builder.allowHardware(false)
internal fun imageEditPixels(image: Image): EditRaster {
    require(image.width > 0 && image.height > 0)
    val scale = min(1f, IMAGE_EDIT_MAX_EDGE.toFloat() / maxOf(image.width, image.height))
    val bitmap = image.toBitmap(maxOf(1, (image.width * scale).roundToInt()), maxOf(1, (image.height * scale).roundToInt()))
    try {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return EditRaster(bitmap.width, bitmap.height, pixels)
    } finally { bitmap.recycle() }
}
internal fun imageEditBitmap(raster: EditRaster): ImageBitmap =
    Bitmap.createBitmap(raster.argb, raster.width, raster.height, Bitmap.Config.ARGB_8888).asImageBitmap()
internal fun encodeImageEditJpeg(raster: EditRaster): ByteArray {
    val bitmap = Bitmap.createBitmap(raster.argb, raster.width, raster.height, Bitmap.Config.ARGB_8888)
    return try {
        ByteArrayOutputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, output)) { "画像を書き出せませんでした" }
            output.toByteArray()
        }
    } finally { bitmap.recycle() }
}
