package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.network.isHttpBoardApiHandwritingPng
import com.valoser.futacha.shared.util.ImageData
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import com.valoser.futacha.shared.util.compatLocationLeft
import com.valoser.futacha.shared.util.embeddedIsoBmffStart
import com.valoser.futacha.shared.util.stripCompatLocationOnly
import com.valoser.futacha.shared.util.CompatPostImageFormat
import com.valoser.futacha.shared.util.detectCompatPostImageFormat
import com.valoser.futacha.shared.util.stripCompatLocationChecked
import com.valoser.futacha.shared.util.compressCompatPostImage
import com.valoser.futacha.shared.util.stripCompatPickedPicture

/**
 * SanitizedAttachment step 1 (docs/archive/v2-phase13-design-SanitizedAttachment.md 7-1): today's bytes of every strip path, for
 * the samples of the design's 1-4 table, before step 2 changes any of them.
 *
 * - "today": the row stays as it is after step 2 (the output is pinned: its bytes, or its SHA-256 below).
 * - "step 2": the row is one of design 1-4's leaks (N2, N3, 7a, 7e, 7f, 7g). Step 1 pinned the place left in; step 2
 *   changed these expectations (the reason is on each row and in the result): the check ([compatLocationLeft]) now finds
 *   the place, and [stripCompatLocationChecked] - what every caller uses - removes it in place or by redrawing.
 * - Redrawn outputs (stripCompatPickedPicture's image branch) come from the platform encoder: they are checked by what
 *   they hold (the place gone, a picture that decodes), not by a hash (design 7-1, audit 11).
 * - The futacha form's reopen applies stripCompatLocationOnly again to what it holds (ThreadFormComponents' M-07 effect):
 *   for every picked output this returns the same bytes (design 4-1), pinned in [reopeningChangesNothingThePickedPathMade].
 * - HEIF/AVIF rows need a device decoder: app-android's AttachmentHeifLocationInstrumentedTest.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AttachmentBytesCharacterizationTest {

    // --- samples -------------------------------------------------------------------------------------------------

    private fun u16le(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
    private fun u32le(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun be16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
    private fun be32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    private fun ByteArray.has(text: String) = String(this, Charsets.ISO_8859_1).contains(text)
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).hex()

    /**
     * A little-endian TIFF: IFD0 with Orientation = 1 and one GPSInfo entry per latitude text, each pointing at its own
     * GPS IFD (GPSLatitude, 24 bytes starting with the text). [gpsAt] overrides the first GPSInfo offset (an unreadable one).
     */
    private fun tiff(vararg latitudes: String, gpsAt: Int? = null, ifd0At: Int = 8): ByteArray {
        val ifd0Size = 2 + 12 * (1 + latitudes.size) + 4
        val gpsBlock = 2 + 12 + 4 + 24
        var out = byteArrayOf('I'.code.toByte(), 'I'.code.toByte()) + u16le(42) + u32le(ifd0At)
        out += u16le(1 + latitudes.size)
        out += u16le(0x0112) + u16le(3) + u32le(1) + u16le(1) + u16le(0)
        latitudes.indices.forEach { k ->
            val at = if (k == 0 && gpsAt != null) gpsAt else 8 + ifd0Size + k * gpsBlock
            out += u16le(0x8825) + u16le(4) + u32le(1) + u32le(at)
        }
        out += u32le(0)
        latitudes.forEachIndexed { k, text ->
            val start = 8 + ifd0Size + k * gpsBlock
            out += u16le(1) + u16le(0x0002) + u16le(5) + u32le(3) + u32le(start + 2 + 12 + 4) + u32le(0)
            out += (text + "_RATIONAL_DATA_24").toByteArray().copyOf(24)
        }
        return out
    }

    private fun segment(marker: Int, body: ByteArray) = byteArrayOf(0xFF.toByte(), marker.toByte()) + be16(body.size + 2) + body
    private fun exifSegment(tiff: ByteArray) = segment(0xE1, "Exif\u0000\u0000".toByteArray() + tiff)

    /** A real JPEG (ImageIO, the same bytes every run) with [segments] put right after its SOI. */
    private fun jpeg(vararg segments: ByteArray, width: Int = 16, height: Int = 8): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, (x * 15 shl 16) or (y * 30 shl 8) or 0x40)
        val plain = ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
        return plain.copyOfRange(0, 2) + segments.fold(ByteArray(0)) { a, b -> a + b } + plain.copyOfRange(2, plain.size)
    }

    private fun pngChunk(type: String, data: ByteArray): ByteArray {
        val typed = type.toByteArray(Charsets.ISO_8859_1) + data
        val crc = java.util.zip.CRC32().apply { update(typed) }.value.toInt()
        return be32(data.size) + typed + be32(crc)
    }

    /** A real PNG (ImageIO) with [afterIhdr] chunks after IHDR and [beforeIend] chunks before IEND. */
    private fun png(width: Int, height: Int, afterIhdr: List<ByteArray> = emptyList(), beforeIend: List<ByteArray> = emptyList()): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, if ((x + y) % 2 == 0) 0xFFFFFF else 0x800000)
        val plain = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
        val ihdrEnd = 8 + 4 + 4 + 13 + 4
        val iendStart = plain.size - 12
        return plain.copyOfRange(0, ihdrEnd) + afterIhdr.fold(ByteArray(0)) { a, b -> a + b } +
            plain.copyOfRange(ihdrEnd, iendStart) + beforeIend.fold(ByteArray(0)) { a, b -> a + b } + plain.copyOfRange(iendStart, plain.size)
    }

    private fun box(type: String, body: ByteArray) = be32(8 + body.size) + type.toByteArray(Charsets.ISO_8859_1) + body
    private val place = "+35.6586+139.7454+040.000/"
    private val motionVideo = box("ftyp", "isom".toByteArray() + be32(0) + "isommp41".toByteArray()) +
        box("moov", box("mvhd", ByteArray(100)) + box("udta", box("©xyz", be32(place.length shl 16 or 0x15c7) + place.toByteArray()))) +
        box("mdat", ByteArray(64) { it.toByte() })
    /** After an `ftyp`, a box an MP4 does not have: [embeddedIsoBmffStart] does not take it for the video (design 7c). */
    private val looseVideo = box("ftyp", "isom".toByteArray() + be32(0) + "isommp41".toByteArray()) +
        box("zzzz", "place $place".toByteArray())

    /** An Ultra HDR-like file: the main JPEG with an MPF index (APP2) to a second JPEG appended after it, which has GPS. */
    private fun ultraHdr(secondHasGps: Boolean): ByteArray {
        val second = if (secondHasGps) jpeg(exifSegment(tiff("LATMPF")), width = 8, height = 4) else jpeg(width = 8, height = 4)
        // MPF: "MPF\0" + TIFF (II, 42, 8) + IFD of 3 entries + next 0, then two 16-byte MP entries.
        fun mpf(mainSize: Int): ByteArray {
            val ifdSize = 2 + 12 * 3 + 4
            val entriesAt = 8 + ifdSize
            var t = byteArrayOf('I'.code.toByte(), 'I'.code.toByte()) + u16le(42) + u32le(8) + u16le(3)
            t += u16le(0xB000) + u16le(7) + u32le(4) + "0100".toByteArray()
            t += u16le(0xB001) + u16le(4) + u32le(1) + u32le(2)
            t += u16le(0xB002) + u16le(7) + u32le(32) + u32le(entriesAt)
            t += u32le(0)
            // The second picture's offset counts from this TIFF header: SOI (2) + APP2 marker and length (4) + "MPF\0".
            t += u32le(0x030000) + u32le(mainSize) + u32le(0) + u16le(0) + u16le(0)
            t += u32le(0) + u32le(second.size) + u32le(mainSize - (2 + 4 + 4)) + u16le(0) + u16le(0)
            return segment(0xE2, "MPF\u0000".toByteArray() + t)
        }
        val mainSize = jpeg(mpf(0)).size
        return jpeg(mpf(mainSize)) + second
    }

    /** IPTC place names (APP13 Photoshop 3.0, 8BIM 0x0404): 2:90 city, 2:101 country. */
    private fun iptcSegment(): ByteArray {
        fun dataset(number: Int, value: String) = byteArrayOf(0x1C, 2, number.toByte()) + be16(value.length) + value.toByteArray()
        var iptc = dataset(90, "OSAKACITY") + dataset(101, "JAPANLAND")
        if (iptc.size % 2 == 1) iptc += 0
        val resource = "8BIM".toByteArray() + be16(0x0404) + byteArrayOf(0, 0) + be32(iptc.size) + iptc
        return segment(0xED, "Photoshop 3.0\u0000".toByteArray() + resource)
    }

    /** ImageMagick's "Raw profile type exif" text chunk: the EXIF (with GPS) as hex. */
    private fun rawProfileChunk(): ByteArray {
        val exif = "Exif\u0000\u0000".toByteArray() + tiff("LATRAW")
        val text = "\nexif\n" + "%8d".format(exif.size) + "\n" + exif.hex().chunked(72).joinToString("\n") + "\n"
        return pngChunk("tEXt", "Raw profile type exif\u0000".toByteArray() + text.toByteArray())
    }

    // --- the paths -----------------------------------------------------------------------------------------------

    private fun locationOnly(bytes: ByteArray, name: String, handwriting: Boolean = false) =
        stripCompatLocationOnly(ImageData(bytes, name, handwriting)).bytes
    private fun left(bytes: ByteArray, name: String, handwriting: Boolean = false) = compatLocationLeft(ImageData(bytes, name, handwriting))
    private fun picked(bytes: ByteArray, name: String, handwriting: Boolean = false) =
        runBlocking { stripCompatPickedPicture(ImageData(bytes, name, handwriting)).getOrThrow().bytes }
    private fun checked(bytes: ByteArray, name: String, handwriting: Boolean = false) =
        runBlocking { stripCompatLocationChecked(ImageData(bytes, name, handwriting)).getOrThrow() }

    /**
     * SHA-256 of the location-only path's outputs whose bytes changed (an unchanged output is checked against its input).
     * These rows stay after step 2.
     */
    private val pinned = mapOf(
        "jpegGps" to "5aff63da4cb39f31c85967ab46bb035a7cc64eae26b5b8e6073ec89653343217",
        "fiveGps" to "971bc492703b4c16cffb48d7c4c084686f0b8d5df4f7c8b74d6dbb485cb9d343",
        "gpsPastTheBlock" to "331c3db28e614413b7dfb205b24d84f41d921074cc3749eeef2ab58687685ff0",
        "motionStrict" to "b42fc21d7139c5b54630bda1df0f8664b80f6451e79becc43cc731edc1f11af1",
    )

    private fun assertPinned(row: String, bytes: ByteArray) = assertEquals(pinned.getValue(row), sha(bytes), "SHA-256 of $row")

    // --- rows ----------------------------------------------------------------------------------------------------

    /** today: one GPS directory goes in place (same size), nothing else. */
    @Test fun aJpegWithGps() {
        val source = jpeg(exifSegment(tiff("LATONE")))
        assertTrue(left(source, "a.jpg"))
        val out = locationOnly(source, "a.jpg")
        assertEquals(source.size, out.size)
        assertFalse(out.has("LATONE"))
        assertFalse(left(out, "a.jpg"))
        assertPinned("jpegGps", out)
        val drawn = picked(source, "a.jpg")
        assertFalse(drawn.has("LATONE"))
        assertFalse(left(drawn, "a.jpg"))
    }

    /** step 2 (N2): five GPSInfo entries - the strip stops after four, and the fifth is sent today. */
    @Test fun fiveGpsInfoEntries() {
        val source = jpeg(exifSegment(tiff("LATG1", "LATG2", "LATG3", "LATG4", "LATG5")))
        val out = locationOnly(source, "five.jpg")
        assertEquals(source.size, out.size)
        listOf("LATG1", "LATG2", "LATG3", "LATG4").forEach { assertFalse(out.has(it), it) }
        assertTrue(out.has("LATG5"), "step 2: the fifth is left today")
        assertTrue(left(out, "five.jpg"), "and the check sees it")
        assertPinned("fiveGps", out)
        // A second strip (what the futacha draft's reopen does) takes the fifth: the strip is not idempotent (design 2-2).
        assertFalse(locationOnly(out, "five.jpg").has("LATG5"))
        assertFalse(picked(source, "five.jpg").has("LATG5"), "the picked path redraws: nothing left")
        // step 2 (N2): the checked strip takes the fifth in place (its second strip), with no redraw.
        val fixed = checked(source, "five.jpg").bytes
        assertEquals(source.size, fixed.size)
        assertFalse(fixed.has("LATG5"))
        assertFalse(left(fixed, "five.jpg"))
    }

    /**
     * today: a GPSInfo entry pointing past the block loses the entry (the directory it pointed at is not read, and the
     * GPS data written elsewhere is left unreferenced).
     */
    @Test fun aGpsInfoPointingPastTheBlock() {
        val source = jpeg(exifSegment(tiff("LATOUT", gpsAt = 0x7FF0)))
        val out = locationOnly(source, "out.jpg")
        assertEquals(source.size, out.size)
        assertFalse(left(out, "out.jpg"))
        assertPinned("gpsPastTheBlock", out)
    }

    /**
     * today: a block whose IFD0 offset points past it is left as it is, and the check answers false - no reader reaches
     * the GPS directory through it (the design's 2-1 says an unreadable block counts as "left"; today that holds only
     * for a read that throws, which the bounds checks of Tiff no longer let happen - noted in the result).
     */
    @Test fun anUnreadableIfd0() {
        val source = jpeg(exifSegment(tiff("LATBAD", ifd0At = 0x7FF0)))
        assertFalse(left(source, "bad.jpg"))
        assertContentEquals(source, locationOnly(source, "bad.jpg"))
        assertFalse(picked(source, "bad.jpg").has("LATBAD"), "the picked path redraws")
    }

    /**
     * step 2 (7a): a JPEG named like a video went through the video strip only, its EXIF GPS sent and unseen by the
     * check. Now the kind is read from the content: the GPS goes in place (same size, same name).
     */
    @Test fun aJpegNamedLikeAVideo() {
        val located = jpeg(exifSegment(tiff("LATMP4")))
        assertTrue(left(located, "x.mp4"), "the check reads the content")
        listOf<(ByteArray) -> ByteArray>({ locationOnly(it, "x.mp4") }, { picked(it, "x.mp4") }, { checked(it, "x.mp4").bytes }).forEach { path ->
            val out = path(located)
            assertFalse(out.has("LATMP4"))
            assertEquals(located.size, out.size, "in place")
        }
        assertEquals("x.mp4", checked(located, "x.mp4").fileName)
        // Without a place: today's video strip leaves a JPEG without ISO 6709-looking text as it is.
        val plain = jpeg()
        assertContentEquals(plain, locationOnly(plain, "x.mp4"))
        assertContentEquals(plain, picked(plain, "x.mp4"))
    }

    /** today: a Motion Photo whose video has the strict form loses the video's place too; the photo stays a JPEG. */
    @Test fun aStrictMotionPhoto() {
        val source = jpeg(exifSegment(tiff("LATMOT"))) + motionVideo
        val out = locationOnly(source, "motion.jpg")
        assertEquals(source.size, out.size)
        assertFalse(out.has(place))
        assertFalse(out.has("LATMOT"))
        assertPinned("motionStrict", out)
        assertFalse(picked(source, "motion.jpg").has(place), "the picked path redraws: the tail goes")
    }

    /** step 2 (7c): a tail that is not the strict form is not found - its place is sent today by the location-only path. */
    @Test fun aLooseMotionPhotoTail() {
        val source = jpeg() + looseVideo
        assertEquals(-1, embeddedIsoBmffStart(source))
        assertContentEquals(source, locationOnly(source, "loose.jpg"))
        assertTrue(locationOnly(source, "loose.jpg").has(place), "step 2 decides by the strict form only: this stays")
        assertFalse(picked(source, "loose.jpg").has(place), "the picked path redraws")
    }

    /** step 2 (7g): the second picture of an MPF file keeps its GPS; the location-only path reads only the first. */
    @Test fun anUltraHdrSecondPicture() {
        val located = ultraHdr(secondHasGps = true)
        val out = locationOnly(located, "hdr.jpg")
        assertContentEquals(located, out, "the location-only strip itself reads the first picture only")
        assertTrue(out.has("LATMPF"))
        // step 2 (7g): the check reads the MPF index, and the checked strip removes the second picture's GPS in place.
        assertTrue(left(located, "hdr.jpg"))
        val fixed = checked(located, "hdr.jpg").bytes
        assertEquals(located.size, fixed.size)
        assertFalse(fixed.has("LATMPF"))
        assertFalse(left(fixed, "hdr.jpg"))
        assertFalse(picked(located, "hdr.jpg").has("LATMPF"), "the picked path redraws the first picture only")
        // Without GPS: nothing changes now or after step 2 (the gain map stays).
        val plain = ultraHdr(secondHasGps = false)
        assertContentEquals(plain, locationOnly(plain, "hdr.jpg"))
        assertContentEquals(plain, checked(plain, "hdr.jpg").bytes)
    }

    /** step 2 (7e): IPTC place names are not touched by the location-only path. */
    @Test fun iptcPlaceNames() {
        val source = jpeg(iptcSegment())
        val out = locationOnly(source, "iptc.jpg")
        assertContentEquals(source, out)
        assertTrue(out.has("OSAKACITY") && out.has("JAPANLAND"), "the location-only strip itself does not touch IPTC")
        // step 2 (7e): the check finds the place names, and the checked strip redraws the picture without them.
        assertTrue(left(source, "iptc.jpg"))
        val fixed = checked(source, "iptc.jpg").bytes
        assertFalse(fixed.has("OSAKACITY") || fixed.has("JAPANLAND"))
        assertFalse(left(fixed, "iptc.jpg"))
        val drawn = picked(source, "iptc.jpg")
        assertFalse(drawn.has("OSAKACITY") || drawn.has("JAPANLAND"), "the picked path redraws")
    }

    /** step 2 (7f): a PNG's "Raw profile type exif" text keeps its GPS (as hex). */
    @Test fun aPngRawExifProfile() {
        val source = png(8, 8, beforeIend = listOf(rawProfileChunk()))
        val gpsHex = "LATRAW".toByteArray().hex()
        val out = locationOnly(source, "raw.png")
        assertContentEquals(source, out)
        assertTrue(out.has(gpsHex), "the location-only strip itself does not read text chunks")
        // step 2 (7f): the check reads the profile, and the checked strip drops the PNG's text chunks (same pixels).
        assertTrue(left(source, "raw.png"))
        val fixed = checked(source, "raw.png").bytes
        assertFalse(fixed.has(gpsHex))
        assertEquals(CompatPostImageFormat.PNG, detectCompatPostImageFormat(fixed))
        assertFalse(picked(source, "raw.png").has(gpsHex), "the picked path drops the text chunks")
    }

    /**
     * step 2 (N3): a 344x135 PNG flagged as handwriting passed every strip, its eXIf GPS included. Now the flag is not
     * trusted: the GPS goes in place, and the flag and the size (futaba's handwriting check) stay.
     */
    @Test fun aFlaggedHandwritingPngWithExif() {
        val source = png(TOSHIAKI_DRAWING_OUTPUT_WIDTH_PX, TOSHIAKI_DRAWING_OUTPUT_HEIGHT_PX, afterIhdr = listOf(pngChunk("eXIf", tiff("LATHAND"))))
        assertTrue(isHttpBoardApiHandwritingPng(source), "futaba's handwriting check reads only the size")
        assertTrue(left(source, "drawing.png", handwriting = true))
        listOf<(ByteArray) -> ByteArray>(
            { locationOnly(it, "drawing.png", handwriting = true) }, { picked(it, "drawing.png", handwriting = true) },
        ).forEach { path ->
            val out = path(source)
            assertFalse(out.has("LATHAND"))
            assertEquals(source.size, out.size)
            assertTrue(isHttpBoardApiHandwritingPng(out))
        }
        assertTrue(checked(source, "drawing.png", handwriting = true).isHandwriting)
        assertFalse(locationOnly(source, "drawing.png").has("LATHAND"))
    }

    /** today: what the app draws carries no EXIF or text chunk, so no strip changes it (with or without the flag). */
    @Test fun theAppsOwnDrawing() = runBlocking<Unit> {
        val stroke = ToshiakiDrawingStroke(0xFF800000.toInt(), 6f, listOf(ToshiakiDrawingPoint(10f, 10f), ToshiakiDrawingPoint(200f, 100f)))
        val drawn = renderCompatDrawingPng(listOf(stroke), 0xFFF0E0D6.toInt(), TOSHIAKI_DRAWING_OUTPUT_WIDTH_PX, TOSHIAKI_DRAWING_OUTPUT_HEIGHT_PX).getOrThrow()
        listOf("eXIf", "tEXt", "iTXt", "zTXt").forEach { assertFalse(drawn.bytes.has(it), it) }
        assertContentEquals(drawn.bytes, locationOnly(drawn.bytes, drawn.fileName, handwriting = true))
        assertContentEquals(drawn.bytes, locationOnly(drawn.bytes, drawn.fileName, handwriting = false))
        assertFalse(left(drawn.bytes, drawn.fileName))
    }

    /** today (row G): a GIF kept without the GIF metadata switch keeps its XMP place; every caller today turns it on. */
    @Test fun aGifKeptWithoutTheMetadataSwitch() = runBlocking<Unit> {
        val gif = CompatPostGifMetadataStripTest().animatedGif(withMetadata = true)
        val kept = compressCompatPostImage(ImageData(gif, "a.gif"), 8 * 1024 * 1024, stripGifMetadata = false).getOrThrow()
        assertTrue(kept.bytes.has("GPSLatitude"))
        val stripped = compressCompatPostImage(ImageData(gif, "a.gif"), 8 * 1024 * 1024, stripGifMetadata = true).getOrThrow()
        assertFalse(stripped.bytes.has("GPSLatitude"))
        assertFalse(picked(gif, "a.gif").has("GPSLatitude"), "the picked path turns it on")
    }

    /** today (design 4-1): the futacha form's reopen strips what it holds again; for every picked output nothing changes. */
    @Test fun reopeningChangesNothingThePickedPathMade() {
        val samples = listOf(
            jpeg(exifSegment(tiff("LATONE"))) to "a.jpg",
            jpeg(exifSegment(tiff("LATG1", "LATG2", "LATG3", "LATG4", "LATG5"))) to "five.jpg",
            jpeg(iptcSegment()) + looseVideo to "iptc.jpg",
            png(8, 8, beforeIend = listOf(rawProfileChunk())) to "raw.png",
            CompatPostGifMetadataStripTest().animatedGif(withMetadata = true) to "a.gif",
            (box("ftyp", "isom".toByteArray() + be32(0) + "isommp41".toByteArray()) + box("moov", box("udta", box("©xyz", be32(place.length shl 16) + place.toByteArray())))) to "v.mp4",
        )
        samples.forEach { (bytes, name) ->
            val held = picked(bytes, name)
            assertContentEquals(held, locationOnly(held, name), name)
        }
    }
}
