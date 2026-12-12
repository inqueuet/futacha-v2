package com.valoser.futacha.shared.ui.toshiaki

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import com.valoser.futacha.shared.util.readCompatExifOrientation

/**
 * Lint ExifInterface (audit P10): the framework ExifInterface reads WebP EXIF only from API 28, so a rotated WebP
 * posted from Android 8.x was uploaded sideways. The androidx reader handles it on the phone's minSdk 26.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class CompatExifOrientationSdk26Test {
    @Test
    fun aWebpRotatedBy90IsReadOnApi26() {
        assertEquals(6, readCompatExifOrientation(webpWithOrientation(6)))
    }

    private fun webpWithOrientation(orientation: Int): ByteArray {
        // TIFF (big endian): one IFD entry, Orientation (0x0112), SHORT, count 1.
        val tiff = byteArrayOf(
            'M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8,
            0, 1,
            0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0,
            0, 0, 0, 0
        )
        val vp8x = byteArrayOf(0x08, 0, 0, 0, 0, 0, 0, 0, 0, 0) // EXIF flag, 1x1 canvas
        val body = ByteArrayOutputStream().apply {
            write("WEBP".toByteArray())
            chunk("VP8X", vp8x)
            chunk("EXIF", tiff)
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("RIFF".toByteArray())
            le32(body.size)
            write(body)
        }.toByteArray()
    }

    private fun ByteArrayOutputStream.chunk(name: String, data: ByteArray) {
        write(name.toByteArray())
        le32(data.size)
        write(data)
        if (data.size % 2 == 1) write(0)
    }

    private fun ByteArrayOutputStream.le32(value: Int) {
        write(value and 0xff); write(value shr 8 and 0xff); write(value shr 16 and 0xff); write(value shr 24 and 0xff)
    }
}
