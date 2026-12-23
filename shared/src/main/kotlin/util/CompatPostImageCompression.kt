@file:MustUseReturnValues

package com.valoser.futacha.shared.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Matrix
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class CappedByteArrayOutputStream(private val maxBytes: Int) :
    ByteArrayOutputStream(minOf(maxBytes.coerceAtLeast(1), 64 * 1024)) {
    var exceeded: Boolean = false
        private set

    override fun write(value: Int) {
        if (exceeded) return
        if (count >= maxBytes) {
            exceeded = true
            return
        }
        super.write(value)
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (exceeded) return
        if (length < 0 || offset < 0 || offset > buffer.size - length) {
            throw IndexOutOfBoundsException()
        }
        if (length > maxBytes - count) {
            exceeded = true
            return
        }
        super.write(buffer, offset, length)
    }

    fun toByteArrayOrNull(): ByteArray? = if (exceeded) null else toByteArray()
}

internal suspend fun compressCompatPostImage(
    attachment: ImageData,
    maxBytes: Int,
    /**
     * Draw the picture as JPEG even where its own format could be kept (a GIF, PNG or WebP that fits) and flatten its
     * transparency onto white: ふたばー風's 「画像の品質」→「JPG圧縮」 (L-B8 C43). Off: as before, for every other caller.
     */
    forceJpeg: Boolean = false,
    /** 「位置情報・EXIFを削除」: a GIF that is kept also loses its comment/XMP blocks (MED-09). Off: as before. */
    stripGifMetadata: Boolean = false
): Result<ImageData> = withContext(Dispatchers.Default) {
    runSuspendCatchingPreservingCancellation {
        coroutineContext.ensureActive()
        require(maxBytes > 0) { "Invalid attachment size limit" }
        // The copies below are whole-size too: a big picture ran a small heap out here, where the other strips refused it.
        compatStripHeadroomFailure(attachment.bytes)?.let { throw it }
        val format = detectCompatPostImageFormat(attachment.bytes)
        // BitmapFactory never applies EXIF Orientation, so portrait photos
        // were posted sideways once the metadata was dropped (U-1).
        val orientation = compatExifOrientationTransform(
            if (format == CompatPostImageFormat.GIF) 1 else readCompatExifOrientation(attachment.bytes)
        )
        // GIF/PNG/WebP keep animation and transparency when only metadata
        // has to go and the original pixels already fit the limit.
        if (!forceJpeg) compatPostLosslessSanitizedImage(attachment.bytes, format, orientation, maxBytes, stripGifMetadata)?.let { sanitized ->
            val extension = requireNotNull(format.extension)
            return@runSuspendCatchingPreservingCancellation ImageData(
                bytes = sanitized,
                fileName = compatPostSanitizedFileName(attachment.fileName, extension),
                isHandwriting = false // redrawn; one that stays a drawing is marked by its caller (CompatLocationCheck)
            )
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(attachment.bytes, 0, attachment.bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "画像を読み込めませんでした" }
        var sampleSize = 1
        while ((bounds.outWidth / sampleSize).toLong() * (bounds.outHeight / sampleSize) > 8_000_000L) {
            sampleSize *= 2
        }
        var bitmap = requireNotNull(
            BitmapFactory.decodeByteArray(
                attachment.bytes,
                0,
                attachment.bytes.size,
                BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
            )
        ) { "画像を読み込めませんでした" }
        val (bytes, extension) = try {
            bitmap = bitmap.applyCompatOrientation(orientation)
            var result: Pair<ByteArray, String>? = null
            if (forceJpeg && bitmap.hasAlpha()) bitmap = bitmap.flattenCompatOnWhite()
            if (!forceJpeg && bitmap.hasAlpha()) {
                // Keep transparency as PNG when it fits; JPEG would turn it black.
                coroutineContext.ensureActive()
                val output = CappedByteArrayOutputStream(maxBytes)
                if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    output.toByteArrayOrNull()?.let { result = it to "png" }
                }
                if (result == null) bitmap = bitmap.flattenCompatOnWhite()
            }
            var quality = 92
            for (iteration in 0 until 18) {
                if (result != null) break
                coroutineContext.ensureActive()
                val output = CappedByteArrayOutputStream(maxBytes)
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) { "画像を圧縮できませんでした" }
                val candidate = output.toByteArrayOrNull()
                if (candidate != null) {
                    result = candidate to "jpg"
                    break
                }
                if (quality > 58) {
                    quality -= 8
                } else {
                    val nextWidth = (bitmap.width * 0.82f).toInt().coerceAtLeast(1)
                    val nextHeight = (bitmap.height * 0.82f).toInt().coerceAtLeast(1)
                    val scaled = bitmap.scale(nextWidth, nextHeight, filter = true)
                    if (scaled !== bitmap) bitmap.recycle()
                    bitmap = scaled
                    quality = 86
                }
            }
            requireNotNull(result) { "上限以内に圧縮できませんでした" }
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
        coroutineContext.ensureActive()
        ImageData(bytes = bytes, fileName = compatPostSanitizedFileName(attachment.fileName, extension), isHandwriting = false)
    }
}

internal fun readCompatExifOrientation(bytes: ByteArray): Int = try {
    ExifInterface(ByteArrayInputStream(bytes))
        .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
} catch (_: Exception) {
    ExifInterface.ORIENTATION_NORMAL
}

/** Returns the upright bitmap, recycling the receiver when a new one is created. */
private fun Bitmap.applyCompatOrientation(orientation: CompatImageOrientation): Bitmap {
    if (orientation.isIdentity) return this
    val matrix = Matrix().apply {
        setRotate(orientation.rotationDegrees.toFloat())
        if (orientation.mirrorHorizontally) postScale(-1f, 1f)
    }
    val rotated = Bitmap.createBitmap(this, 0, 0, width, height, matrix, true)
    if (rotated !== this) recycle()
    return rotated
}

/** Composites transparent pixels onto white before JPEG encoding, recycling the receiver. */
private fun Bitmap.flattenCompatOnWhite(): Bitmap {
    val flattened = createBitmap(width, height, Bitmap.Config.ARGB_8888)
    AndroidCanvas(flattened).apply {
        drawColor(AndroidColor.WHITE)
        drawBitmap(this@flattenCompatOnWhite, 0f, 0f, null)
    }
    recycle()
    return flattened
}

/** Returns a safe width/height ratio for the post-form preview, if decodable. */
