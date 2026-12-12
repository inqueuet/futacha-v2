package com.valoser.futacha.shared.ui.toshiaki

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import com.valoser.futacha.shared.util.ImageData
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import com.valoser.futacha.shared.util.CompatPostImageFormat
import com.valoser.futacha.shared.util.detectCompatPostImageFormat
import com.valoser.futacha.shared.util.compressCompatPostImage

/**
 * The Android side of CompatPostImageCompressionJvmTest/CompatPostImageDimensionsTest (the desktop ones go with the
 * desktop target): the same inputs through the Android [compressCompatPostImage], decoded with Android's decoder.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CompatPostImageCompressionAndroidTest {
    @Test
    fun fittingPngIsSentLosslesslyWithoutTextChunks() = runBlocking {
        val source = withTextChunk(png(transparentLeftHalf(40, 20)))
        val result = compressCompatPostImage(ImageData(source, "clip.PNG"), 1024 * 1024).getOrThrow()
        assertEquals("clip.png", result.fileName)
        assertEquals(CompatPostImageFormat.PNG, detectCompatPostImageFormat(result.bytes))
        assertTrue("secret" !in result.bytes.decodeToString(), "tEXt metadata must be removed")
        val decoded = decode(result.bytes)
        assertEquals(0, Color.alpha(decoded.getPixel(5, 10)), "transparency must survive")
    }

    @Test
    fun gifBytesAreKeptSoAnimationSurvives() = runBlocking {
        val gif = ByteArrayOutputStream().also { ImageIO.write(transparentLeftHalf(8, 8), "gif", it) }.toByteArray()
        val result = compressCompatPostImage(ImageData(gif, "anim.gif"), 1024 * 1024).getOrThrow()
        assertEquals("anim.gif", result.fileName)
        assertContentEquals(gif, result.bytes)
    }

    @Test
    fun transparentImageAboveTheLimitIsFlattenedOnWhite() = runBlocking {
        val image = transparentLeftHalf(256, 256)
        val random = Random(7)
        for (y in 0 until 256) for (x in 128 until 256) image.setRGB(x, y, (0xff shl 24) or random.nextInt(0x1000000))
        val source = png(image)
        val limit = source.size / 3
        val result = compressCompatPostImage(ImageData(source, "noise.v2.png"), limit).getOrThrow()
        assertTrue(result.bytes.size <= limit)
        assertEquals("noise.v2.jpg", result.fileName)
        val pixel = decode(result.bytes).getPixel(4, 4)
        assertTrue(Color.red(pixel) > 230 && Color.green(pixel) > 230 && Color.blue(pixel) > 230,
            "transparent area became ${Integer.toHexString(pixel)}")
    }

    @Test
    fun portraitJpegWithOrientation6IsRotatedUpright() = runBlocking {
        // Raw sensor image is landscape: red left half, blue right half. Orientation 6 = rotate 90° clockwise.
        val source = withExifOrientation(jpeg(redLeftBlueRight(80, 40)), 6)
        assertEquals(6, orientationOf(source))
        val result = compressCompatPostImage(ImageData(source, "photo.JPG"), 1024 * 1024).getOrThrow()
        assertEquals("photo.jpg", result.fileName)
        val decoded = decode(result.bytes)
        assertEquals(40, decoded.width)
        assertEquals(80, decoded.height)
        assertRed(decoded.getPixel(20, 10), "top must be the raw left (red) side")
        assertBlue(decoded.getPixel(20, 70), "bottom must be the raw right (blue) side")
        assertTrue(orientationOf(result.bytes) in setOf(0, 1), "output must not carry an orientation to apply twice")
    }

    @Test
    fun jpegWithOrientation3IsTurnedUpsideDown() = runBlocking {
        val source = withExifOrientation(jpeg(redLeftBlueRight(80, 40)), 3)
        assertEquals(3, orientationOf(source))
        val decoded = decode(compressCompatPostImage(ImageData(source, "photo.jpeg"), 1024 * 1024).getOrThrow().bytes)
        assertEquals(80, decoded.width)
        assertEquals(40, decoded.height)
        assertBlue(decoded.getPixel(10, 20), "left must be the raw right (blue) side")
        assertRed(decoded.getPixel(70, 20), "right must be the raw left (red) side")
    }

    @Test
    fun mirroredJpegWithOrientation2IsFlippedBack() = runBlocking {
        val source = withExifOrientation(jpeg(redLeftBlueRight(80, 40)), 2)
        val decoded = decode(compressCompatPostImage(ImageData(source, "photo.jpg"), 1024 * 1024).getOrThrow().bytes)
        assertEquals(80, decoded.width)
        assertBlue(decoded.getPixel(10, 20), "left must be the raw right (blue) side")
        assertRed(decoded.getPixel(70, 20), "right must be the raw left (red) side")
    }

    @Test
    fun uprightJpegKeepsItsLayout() = runBlocking {
        val source = withExifOrientation(jpeg(redLeftBlueRight(80, 40)), 1)
        val decoded = decode(compressCompatPostImage(ImageData(source, "photo.jpg"), 1024 * 1024).getOrThrow().bytes)
        assertEquals(80, decoded.width)
        assertRed(decoded.getPixel(10, 20), "left stays red")
        assertBlue(decoded.getPixel(70, 20), "right stays blue")
    }

    @Test
    fun aspectRatioIsWidthOverHeightAndNothingForNonImages() {
        assertEquals(1.5f, toshiakiPostImageAspectRatio(png(transparentLeftHalf(300, 200))))
        assertEquals(0.5f, toshiakiPostImageAspectRatio(jpeg(redLeftBlueRight(64, 128))))
        assertNull(toshiakiPostImageAspectRatio(ByteArray(0)))
        assertNull(toshiakiPostImageAspectRatio("not an image".encodeToByteArray()))
    }

    private fun decode(bytes: ByteArray): Bitmap =
        assertNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size), "the result must decode")

    private fun orientationOf(bytes: ByteArray): Int =
        ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)

    private fun redLeftBlueRight(width: Int, height: Int): BufferedImage =
        BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).apply {
            for (y in 0 until height) for (x in 0 until width) setRGB(x, y, if (x < width / 2) 0xff0000 else 0x0000ff)
        }

    private fun jpeg(image: BufferedImage): ByteArray =
        ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()

    /** Inserts a big-endian EXIF APP1 segment holding only the Orientation tag after SOI/APP0. */
    private fun withExifOrientation(jpeg: ByteArray, orientation: Int): ByteArray {
        val tiff = byteArrayOf(
            'M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8,
            0, 1,
            0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0,
            0, 0, 0, 0
        )
        val payload = "Exif\u0000\u0000".encodeToByteArray() + tiff
        val length = payload.size + 2
        val segment = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (length ushr 8).toByte(), length.toByte()) + payload
        val app0End = if ((jpeg[3].toInt() and 0xFF) == 0xE0) 4 + (((jpeg[4].toInt() and 0xFF) shl 8) or (jpeg[5].toInt() and 0xFF)) else 2
        return jpeg.copyOfRange(0, app0End) + segment + jpeg.copyOfRange(app0End, jpeg.size)
    }

    private fun assertRed(pixel: Int, message: String) =
        assertTrue(Color.red(pixel) > 180 && Color.blue(pixel) < 80, "$message: ${Integer.toHexString(pixel)}")

    private fun assertBlue(pixel: Int, message: String) =
        assertTrue(Color.blue(pixel) > 180 && Color.red(pixel) < 80, "$message: ${Integer.toHexString(pixel)}")

    private fun transparentLeftHalf(width: Int, height: Int): BufferedImage =
        BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).apply {
            for (y in 0 until height) for (x in width / 2 until width) setRGB(x, y, 0xffff0000.toInt())
        }

    private fun png(image: BufferedImage): ByteArray =
        ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()

    /** Inserts a tEXt chunk right after IHDR (8-byte signature + 25-byte IHDR chunk). */
    private fun withTextChunk(png: ByteArray): ByteArray {
        val payload = "Comment\u0000secret".encodeToByteArray()
        val chunk = ByteArray(12 + payload.size)
        chunk[3] = payload.size.toByte()
        "tEXt".encodeToByteArray().copyInto(chunk, 4)
        payload.copyInto(chunk, 8)
        val crc = java.util.zip.CRC32().apply { update(chunk, 4, 4 + payload.size) }.value
        for (index in 0 until 4) chunk[8 + payload.size + index] = (crc ushr (24 - index * 8)).toByte()
        return png.copyOfRange(0, 33) + chunk + png.copyOfRange(33, png.size)
    }
}
