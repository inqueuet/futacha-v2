package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.ui.compat.CompatLocationNotRemovedException
import com.valoser.futacha.shared.ui.compat.compatLocationLeft
import com.valoser.futacha.shared.ui.compat.compressCompatPostImage
import com.valoser.futacha.shared.ui.compat.stripCompatLocationChecked
import com.valoser.futacha.shared.ui.compat.stripCompatPickedPicture
import com.valoser.futacha.shared.ui.compat.stripCompatVideoChecked
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * SanitizedAttachment step 4 (docs/v2-phase13-design-SanitizedAttachment.md 7-4): each factory gives the bytes, name and
 * handwriting flag of the strip it wraps (after step 2), equality follows the picture and the policy, and a failure comes
 * back as the same failure.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SanitizedAttachmentTest {
    private fun u16le(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
    private fun u32le(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun be32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

    /** IFD0 with one GPSInfo entry -> a GPS IFD with a 24-byte latitude starting with [text]. */
    private fun gpsTiff(text: String): ByteArray {
        var t = byteArrayOf('I'.code.toByte(), 'I'.code.toByte()) + u16le(42) + u32le(8)
        t += u16le(1) + u16le(0x8825) + u16le(4) + u32le(1) + u32le(26) + u32le(0)
        t += u16le(1) + u16le(0x0002) + u16le(5) + u32le(3) + u32le(44) + u32le(0)
        return t + (text + "_RATIONAL_DATA_24").toByteArray().copyOf(24)
    }

    private fun jpeg(withGps: Boolean): ByteArray {
        val image = BufferedImage(16, 8, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 8) for (x in 0 until 16) image.setRGB(x, y, (x * 15 shl 16) or (y * 30 shl 8))
        val plain = ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
        if (!withGps) return plain
        val body = "Exif\u0000\u0000".toByteArray() + gpsTiff("LATSA")
        val app1 = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((body.size + 2) shr 8).toByte(), (body.size + 2).toByte()) + body
        return plain.copyOfRange(0, 2) + app1 + plain.copyOfRange(2, plain.size)
    }

    private val place = "+35.6586+139.7454+040.000/"
    private fun box(type: String, body: ByteArray) = be32(8 + body.size) + type.toByteArray(Charsets.ISO_8859_1) + body
    private fun mp4WithPlace() = box("ftyp", "isom".toByteArray() + be32(0) + "isommp41".toByteArray()) +
        box("moov", box("mvhd", ByteArray(100)) + box("udta", box("©xyz", be32(place.length shl 16 or 0x15c7) + place.toByteArray()))) +
        box("mdat", ByteArray(64) { it.toByte() })

    private fun assertSameAs(expected: ImageData, actual: SanitizedAttachment) {
        assertContentEquals(expected.bytes, actual.bytes)
        assertEquals(expected.fileName, actual.fileName)
        assertEquals(expected.isHandwriting, actual.isHandwriting)
        assertFalse(compatLocationLeft(actual.image))
    }

    @Test fun locationOnlyGivesTheCheckedLocationOnlyStrip() = runBlocking<Unit> {
        listOf(ImageData(jpeg(true), "a.jpg"), ImageData(jpeg(false), "b.jpg"), ImageData(jpeg(true), "c.png", isHandwriting = true)).forEach { input ->
            val made = SanitizedAttachment.locationOnly(input).getOrThrow()
            assertSameAs(stripCompatLocationChecked(input).getOrThrow(), made)
            assertEquals(AttachmentPolicy.LOCATION_ONLY, made.policy)
        }
        // Nothing to remove: the very picture.
        val plain = ImageData(jpeg(false), "b.jpg")
        assertTrue(SanitizedAttachment.locationOnly(plain).getOrThrow().image === plain)
    }

    @Test fun pickedGivesThePickedStripWithItsPolicy() = runBlocking<Unit> {
        val picture = ImageData(jpeg(true), "a.jpg")
        val made = SanitizedAttachment.picked(picture).getOrThrow()
        assertEquals(AttachmentPolicy.METADATA_DROPPED, made.policy)
        assertFalse(compatLocationLeft(made.image))
        assertEquals(stripCompatPickedPicture(picture).getOrThrow().fileName, made.fileName)
        val video = ImageData(mp4WithPlace(), "v.mp4")
        val madeVideo = SanitizedAttachment.picked(video).getOrThrow()
        assertSameAs(stripCompatPickedPicture(video).getOrThrow(), madeVideo)
        assertEquals(AttachmentPolicy.VIDEO_LOCATION, madeVideo.policy)
        val drawn = ImageData(jpeg(false), "oekaki.png", isHandwriting = true)
        val madeDrawn = SanitizedAttachment.picked(drawn).getOrThrow()
        assertTrue(madeDrawn.isHandwriting, "handwriting keeps its flag")
        assertEquals(AttachmentPolicy.LOCATION_ONLY, madeDrawn.policy)
    }

    @Test fun videoGivesTheCheckedVideoStrip() = runBlocking<Unit> {
        val video = ImageData(mp4WithPlace(), "v.mp4")
        val made = SanitizedAttachment.video(video).getOrThrow()
        assertSameAs(stripCompatVideoChecked(video).getOrThrow(), made)
        assertFalse(String(made.bytes, Charsets.ISO_8859_1).contains(place))
        assertEquals(AttachmentPolicy.VIDEO_LOCATION, made.policy)
    }

    @Test fun metadataDroppedGivesCompressCompatPostImageAndDropsTheFlagAsToday() = runBlocking<Unit> {
        val picture = ImageData(jpeg(true), "a.jpg", isHandwriting = true)
        val made = SanitizedAttachment.metadataDropped(picture, 8 * 1024 * 1024).getOrThrow()
        val today = compressCompatPostImage(picture, 8 * 1024 * 1024, stripGifMetadata = true).getOrThrow()
        assertEquals(today.fileName, made.fileName)
        assertFalse(made.isHandwriting, "N6: the flag is dropped, as compressCompatPostImage does")
        assertEquals(today.isHandwriting, made.isHandwriting)
        assertFalse(compatLocationLeft(made.image))
    }

    @Test fun aPictureTheCheckMustRedrawIsMarkedSo() = runBlocking<Unit> {
        // IPTC place names: the location-only strip leaves them; the check redraws.
        fun be16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
        val iptc = byteArrayOf(0x1C, 2, 90) + be16(5) + "OSAKA".toByteArray() + byteArrayOf(0)
        val resource = "8BIM".toByteArray() + be16(0x0404) + byteArrayOf(0, 0) + be32(iptc.size) + iptc
        val body = "Photoshop 3.0\u0000".toByteArray() + resource
        val app13 = byteArrayOf(0xFF.toByte(), 0xED.toByte()) + be16(body.size + 2) + body
        val plain = jpeg(false)
        val made = SanitizedAttachment.locationOnly(ImageData(plain.copyOfRange(0, 2) + app13 + plain.copyOfRange(2, plain.size), "iptc.jpg")).getOrThrow()
        assertEquals(AttachmentPolicy.REDRAWN_FOR_LOCATION, made.policy)
        assertFalse(String(made.bytes, Charsets.ISO_8859_1).contains("OSAKA"))
    }

    @Test fun aFailureComesBackAsTheSameFailure() = runBlocking<Unit> {
        // A JPEG that does not decode, with IPTC place names: neither removed nor redrawn.
        fun be16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
        val iptc = byteArrayOf(0x1C, 2, 90) + be16(5) + "OSAKA".toByteArray() + byteArrayOf(0)
        val resource = "8BIM".toByteArray() + be16(0x0404) + byteArrayOf(0, 0) + be32(iptc.size) + iptc
        val body = "Photoshop 3.0\u0000".toByteArray() + resource
        val app13 = byteArrayOf(0xFF.toByte(), 0xED.toByte()) + be16(body.size + 2) + body
        val broken = ImageData(byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app13 + byteArrayOf(0xFF.toByte(), 0xD9.toByte()), "x.jpg")
        val made = SanitizedAttachment.locationOnly(broken)
        val today = stripCompatLocationChecked(broken)
        assertIs<CompatLocationNotRemovedException>(made.exceptionOrNull())
        assertIs<CompatLocationNotRemovedException>(today.exceptionOrNull())
        // compressCompatPostImage's own failure is passed on as it is.
        val unreadable = ImageData(byteArrayOf(1, 2, 3), "x.jpg")
        assertEquals(
            compressCompatPostImage(unreadable, 1024).exceptionOrNull()?.javaClass,
            SanitizedAttachment.metadataDropped(unreadable, 1024).exceptionOrNull()?.javaClass,
        )
    }

    // ImageData compares its bytes by identity (the same array), so a SanitizedAttachment does too (audit 10: the form
    // states holding one compare as they did with ImageData).
    @Test fun equalityFollowsThePictureAndThePolicy() {
        val bytes = byteArrayOf(1, 2, 3)
        val a = ImageData(bytes, "a.jpg")
        assertEquals(SanitizedAttachment.forTest(a), SanitizedAttachment.forTest(ImageData(bytes, "a.jpg")))
        assertEquals(SanitizedAttachment.forTest(a).hashCode(), SanitizedAttachment.forTest(ImageData(bytes, "a.jpg")).hashCode())
        assertEquals(a == ImageData(byteArrayOf(1, 2, 3), "a.jpg"),
            SanitizedAttachment.forTest(a) == SanitizedAttachment.forTest(ImageData(byteArrayOf(1, 2, 3), "a.jpg")), "as ImageData")
        assertNotEquals(SanitizedAttachment.forTest(a), SanitizedAttachment.forTest(ImageData(bytes, "b.jpg")))
        val located = runBlocking { SanitizedAttachment.locationOnly(a).getOrThrow() }
        assertNotEquals<SanitizedAttachment>(SanitizedAttachment.forTest(a), located, "another policy")
        assertEquals(AttachmentPolicy.TEST_ONLY, SanitizedAttachment.forTest(a).policy)
    }
}
