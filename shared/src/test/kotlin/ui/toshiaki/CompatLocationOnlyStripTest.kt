package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.currentThreadName
import com.valoser.futacha.shared.util.ImageData
import kotlinx.coroutines.asCoroutineDispatcher
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import com.valoser.futacha.shared.util.embeddedIsoBmffStart
import com.valoser.futacha.shared.util.jpegEnd
import com.valoser.futacha.shared.util.stripCompatLocationOnly
import com.valoser.futacha.shared.util.compatLocationCheckThreadProbe
import com.valoser.futacha.shared.util.ensureNoCompatLocationReporting

/** S-1 for としあき(仮): the place goes, nothing else changes (size, pixels, orientation, kind). */
class CompatLocationOnlyStripTest {
    private val latitude = "LATVALUE"

    /** A little-endian TIFF: IFD0 with Orientation=6, GPSInfo -> GPS IFD with GPSLatitudeRef and a 24-byte latitude. */
    private fun tiff(bigEndian: Boolean = false): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun u16(v: Int) { if (bigEndian) { out.write(v shr 8); out.write(v) } else { out.write(v); out.write(v shr 8) } }
        fun u32(v: Long) { if (bigEndian) { out.write((v shr 24).toInt()); out.write((v shr 16).toInt()); out.write((v shr 8).toInt()); out.write(v.toInt()) } else { out.write(v.toInt()); out.write((v shr 8).toInt()); out.write((v shr 16).toInt()); out.write((v shr 24).toInt()) } }
        out.write(if (bigEndian) 'M'.code else 'I'.code); out.write(if (bigEndian) 'M'.code else 'I'.code); u16(42); u32(8)
        // IFD0 at 8: 3 entries (Orientation, Software, GPSInfo), next IFD 0 -> 8 + 2 + 36 + 4 = 50
        u16(3)
        u16(0x0112); u16(3); u32(1); u16(6); u16(0)          // Orientation = 6
        u16(0x0131); u16(2); u32(4); out.write("app\u0000".toByteArray())  // Software
        u16(0x8825); u16(4); u32(1); u32(50)                 // GPSInfo -> 50
        u32(0)
        // GPS IFD at 50: 2 entries, next 0 -> 50 + 2 + 24 + 4 = 80
        u16(2)
        u16(0x0001); u16(2); u32(2); out.write("N\u0000\u0000\u0000".toByteArray()) // GPSLatitudeRef
        u16(0x0002); u16(5); u32(3); u32(80)                 // GPSLatitude -> 80 (24 bytes)
        u32(0)
        out.write((latitude + "_RATIONAL_DATA_24").toByteArray().copyOf(24))
        return out.toByteArray()
    }

    private val scan = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 4, 1, 2) + ByteArray(40) { (it * 7).toByte() } + byteArrayOf(0xFF.toByte(), 0xD9.toByte())

    private fun jpeg(tiff: ByteArray = tiff(), xmp: String? = null): ByteArray {
        fun segment(marker: Int, body: ByteArray) = byteArrayOf(0xFF.toByte(), marker.toByte(), ((body.size + 2) shr 8).toByte(), (body.size + 2).toByte()) + body
        var out = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + segment(0xE1, "Exif\u0000\u0000".toByteArray() + tiff)
        if (xmp != null) out += segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000".toByteArray() + xmp.toByteArray())
        return out + scan
    }

    private fun ByteArray.has(text: String) = String(this, Charsets.ISO_8859_1).contains(text)
    private fun tiffOf(jpeg: ByteArray): Tiff2 = Tiff2(jpeg, 2 + 4 + 6)

    /** A tiny reader for the checks: IFD0's tags and the orientation. */
    private class Tiff2(val b: ByteArray, val start: Int) {
        val little = b[start] == 'I'.code.toByte()
        fun u16(o: Int) = if (little) (b[start + o].toInt() and 0xff) or ((b[start + o + 1].toInt() and 0xff) shl 8) else ((b[start + o].toInt() and 0xff) shl 8) or (b[start + o + 1].toInt() and 0xff)
        fun tags(): List<Int> = (0 until u16(8)).map { u16(10 + 12 * it) }
        fun orientation(): Int = (0 until u16(8)).first { u16(10 + 12 * it) == 0x0112 }.let { u16(10 + 12 * it + 8) }
    }

    // Gemini 12-07 M-06: fill bytes before a marker stopped the walk, and the GPS directory after them stayed.
    @Test fun fillBytesBeforeTheExifMarkerDoNotHideIt() {
        val plain = jpeg()
        val filled = plain.copyOfRange(0, 2) + byteArrayOf(0xFF.toByte(), 0xFF.toByte()) + plain.copyOfRange(2, plain.size)
        val stripped = stripCompatLocationOnly(ImageData(filled, "photo.jpg")).bytes
        assertEquals(filled.size, stripped.size)
        assertFalse(stripped.has(latitude))
    }

    // Gemini 12-07 M-06: a Motion Photo's video, after the JPEG, kept the place it was taken.
    @Test fun aMotionPhotosVideoLosesItsPlaceToo() {
        val place = "+35.6586+139.7454+040.000/"
        fun u32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        fun box(type: String, body: ByteArray) = u32(8 + body.size) + type.toByteArray(Charsets.ISO_8859_1) + body
        val ftyp = box("ftyp", "isom".toByteArray() + u32(0) + "isommp41".toByteArray())
        val xyz = box("\u00a9xyz", u32(place.length shl 16 or 0x15c7) + place.toByteArray())
        val video = ftyp + box("moov", box("mvhd", ByteArray(100)) + box("udta", xyz)) + box("mdat", ByteArray(64) { it.toByte() })
        listOf(ByteArray(0), "MotionPhoto_Data".toByteArray()).forEach { mark ->
            val image = jpeg() + mark + video
            val stripped = stripCompatLocationOnly(ImageData(image, "motion.jpg")).bytes
            assertEquals(image.size, stripped.size)
            assertFalse(stripped.has(place), "the video's place goes")
            assertFalse(stripped.has(latitude), "the photo's goes as before")
            val videoStart = image.size - video.size
            assertContentEquals(video.copyOfRange(0, ftyp.size), stripped.copyOfRange(videoStart, videoStart + ftyp.size), "the video stays a video")
        }
    }

    // Gemini 12-07 r2 R2-H3: an `ftyp` lookalike inside the image (here in a comment segment) was taken for the video,
    // and the video's text scrub ran over the image's own bytes.
    @Test fun anFtypInsideTheImageIsNotTakenForAVideo() {
        fun u32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        val fake = u32(24) + "ftypisom".toByteArray() + u32(0) + "isommp41".toByteArray() + "location=+35.6+139.7/".toByteArray()
        val comment = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), ((fake.size + 2) shr 8).toByte(), (fake.size + 2).toByte()) + fake
        val plain = jpeg()
        val image = plain.copyOfRange(0, 2) + comment + plain.copyOfRange(2, plain.size)
        assertEquals(-1, embeddedIsoBmffStart(image))
        val stripped = stripCompatLocationOnly(ImageData(image, "photo.jpg")).bytes
        assertContentEquals(comment, stripped.copyOfRange(2, 2 + comment.size), "the image's own bytes are left alone")
    }

    @Test fun theJpegEndIsFoundPastTheScan() {
        val plain = jpeg()
        assertEquals(plain.size, jpegEnd(plain))
        assertEquals(plain.size, jpegEnd(plain + byteArrayOf(1, 2, 3)))
    }

    // Gemini 12-07 r2 R2-M01: a GPS directory last in the TIFF without its next-IFD offset kept its coordinates.
    @Test fun aGpsDirectoryLastWithoutItsNextOffsetLosesItsValuesToo() {
        val out = java.io.ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v); out.write(v shr 8) }
        fun u32(v: Long) { out.write(v.toInt()); out.write((v shr 8).toInt()); out.write((v shr 16).toInt()); out.write((v shr 24).toInt()) }
        out.write('I'.code); out.write('I'.code); u16(42); u32(8)
        // IFD0 at 8: Orientation and GPSInfo -> 50; next 0 -> ends at 8 + 2 + 24 + 4 = 38
        u16(2)
        u16(0x0112); u16(3); u32(1); u16(6); u16(0)
        u16(0x8825); u16(4); u32(1); u32(62)
        u32(0)
        // the latitude's 24 bytes at 38, then the GPS directory at 62 with no next offset after it
        out.write((latitude + "_RATIONAL_DATA_24").toByteArray().copyOf(24))
        u16(1)
        u16(0x0002); u16(5); u32(3); u32(38)
        val image = jpeg(out.toByteArray())
        val stripped = stripCompatLocationOnly(ImageData(image, "photo.jpg")).bytes
        assertEquals(image.size, stripped.size)
        assertFalse(stripped.has(latitude), "the coordinates are zeroed")
        assertEquals(listOf(0x0112), tiffOf(stripped).tags())
    }

    // Gemini 12-07 r2 Low: a GPS value pointing at the TIFF header or into IFD1 zeroed them.
    @Test fun aGpsValuePointingAtTheHeaderOrTheThumbnailDirectoryLeavesThem() {
        val out = java.io.ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v); out.write(v shr 8) }
        fun u32(v: Long) { out.write(v.toInt()); out.write((v shr 8).toInt()); out.write((v shr 16).toInt()); out.write((v shr 24).toInt()) }
        out.write('I'.code); out.write('I'.code); u16(42); u32(8)
        // IFD0 at 8: GPSInfo -> 44; next -> IFD1 at 26
        u16(1); u16(0x8825); u16(4); u32(1); u32(44); u32(26)
        // IFD1 at 26: JPEGInterchangeFormat; next 0 -> ends at 44
        u16(1); u16(0x0201); u16(4); u32(1); u32(1234); u32(0)
        // GPS IFD at 44: latitude (8 bytes) at the header, longitude (8 bytes) inside IFD1
        u16(2); u16(0x0002); u16(5); u32(1); u32(0); u16(0x0004); u16(5); u32(1); u32(28); u32(0)
        val tiff = out.toByteArray()
        val image = jpeg(tiff)
        val stripped = stripCompatLocationOnly(ImageData(image, "photo.jpg")).bytes
        val at = image.size - stripped.size + indexOf(image, tiff)
        assertEquals(image.size, stripped.size)
        assertContentEquals(tiff.copyOfRange(0, 8), stripped.copyOfRange(at, at + 8), "the header stays")
        assertContentEquals(tiff.copyOfRange(26, 44), stripped.copyOfRange(at + 26, at + 44), "IFD1 stays")
        assertTrue(tiffOf(stripped).tags().isEmpty(), "the GPSInfo entry goes")
    }

    private fun indexOf(b: ByteArray, part: ByteArray): Int =
        (0..b.size - part.size).first { i -> part.indices.all { b[i + it] == part[it] } }

    @Test fun aJpegWithoutAVideoHasNoneFound() {
        assertEquals(-1, embeddedIsoBmffStart(jpeg()))
    }

    @Test fun aJpegLosesItsGpsDirectoryAndKeepsItsSizeOrientationAndPixels() {
        val original = jpeg()
        val stripped = stripCompatLocationOnly(ImageData(original, "photo.jpg")).bytes
        assertEquals(original.size, stripped.size)
        assertFalse(stripped.has(latitude), "the latitude's value is zeroed")
        val t = tiffOf(stripped)
        assertEquals(listOf(0x0112, 0x0131), t.tags(), "GPSInfo is gone from IFD0, the others stay in order")
        assertEquals(6, t.orientation(), "the photo still shows upright")
        assertTrue(stripped.has("app"), "the other values stay")
        assertContentEquals(scan, stripped.copyOfRange(stripped.size - scan.size, stripped.size), "the image data is untouched")
    }

    @Test fun aBigEndianExifIsHandledToo() {
        val stripped = stripCompatLocationOnly(ImageData(jpeg(tiff(bigEndian = true)), "photo.jpg")).bytes
        assertFalse(stripped.has(latitude))
        assertEquals(listOf(0x0112, 0x0131), tiffOf(stripped).tags())
    }

    @Test fun aJpegsXmpLosesItsPlaceAndKeepsTheRest() {
        val xmp = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF><rdf:Description exif:GPSLatitude="35,39N" Iptc4xmpExt:DigitalSourceType="trainedAlgorithmicMedia"><photoshop:City>港区</photoshop:City></rdf:Description></rdf:RDF></x:xmpmeta>"""
        val original = jpeg(xmp = xmp)
        val stripped = stripCompatLocationOnly(ImageData(original, "photo.jpg")).bytes
        assertEquals(original.size, stripped.size)
        assertFalse(stripped.has("GPSLatitude"))
        assertFalse(stripped.has("City"))
        assertTrue(stripped.has("trainedAlgorithmicMedia"))
    }

    @Test fun pngAndWebpExifLoseTheirGps() {
        val t = tiff()
        fun be32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
            be32(t.size) + "eXIf".toByteArray() + t + ByteArray(4) + be32(0) + "IEND".toByteArray() + ByteArray(4)
        assertFalse(stripCompatLocationOnly(ImageData(png, "a.png")).bytes.has(latitude))
        fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
        val chunk = "EXIF".toByteArray() + le32(t.size) + t + (if (t.size % 2 == 1) ByteArray(1) else ByteArray(0))
        val webp = "RIFF".toByteArray() + le32(4 + chunk.size) + "WEBP".toByteArray() + chunk
        val strippedWebp = stripCompatLocationOnly(ImageData(webp, "a.webp")).bytes
        assertFalse(strippedWebp.has(latitude))
        assertEquals(webp.size, strippedWebp.size)
    }

    private fun crcOf(b: ByteArray, from: Int, length: Int): ByteArray {
        val crc = java.util.zip.CRC32().apply { update(b, from, length) }.value
        return ByteArray(4) { (crc ushr (24 - 8 * it)).toByte() }
    }

    /** Gemini 12-07 H-01: every chunk of the stripped PNG has the CRC of its type and data (eXIf and an iTXt XMP). */
    @Test fun aStrippedPngsChunksKeepValidCrcs() {
        val t = tiff()
        fun be32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        fun chunk(type: String, data: ByteArray): ByteArray {
            val typed = type.toByteArray(Charsets.ISO_8859_1) + data
            return be32(data.size) + typed + crcOf(typed, 0, typed.size)
        }
        val xmp = "XML:com.adobe.xmp\u0000\u0000\u0000\u0000\u0000" +
            """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:Description exif:GPSLatitude="35,39N" dc:format="image/png"/></x:xmpmeta>"""
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
            chunk("IHDR", ByteArray(13) { 1 }) + chunk("eXIf", t) + chunk("iTXt", xmp.toByteArray(Charsets.ISO_8859_1)) +
            chunk("IDAT", ByteArray(20) { (it * 3).toByte() }) + chunk("IEND", ByteArray(0))
        val stripped = stripCompatLocationOnly(ImageData(png, "a.png")).bytes
        assertFalse(stripped.has(latitude))
        assertFalse(stripped.has("GPSLatitude"))
        assertEquals(png.size, stripped.size)
        var p = 8
        var chunks = 0
        while (p + 12 <= stripped.size) {
            val length = ((stripped[p].toInt() and 0xff) shl 24) or ((stripped[p + 1].toInt() and 0xff) shl 16) or
                ((stripped[p + 2].toInt() and 0xff) shl 8) or (stripped[p + 3].toInt() and 0xff)
            val type = String(stripped, p + 4, 4, Charsets.ISO_8859_1)
            assertContentEquals(crcOf(stripped, p + 4, 4 + length), stripped.copyOfRange(p + 8 + length, p + 12 + length), "$type CRC")
            chunks++
            p += 12 + length
        }
        assertEquals(5, chunks)
    }

    // Gemini 12-07 r2 §3-1: the PNG checks used dummy IHDR/IDAT chunks; a real PNG is decoded after the strip.
    @Test fun aRealPngStillDecodesToTheSamePixelsAfterTheStrip() {
        System.setProperty("java.awt.headless", "true")
        val picture = java.awt.image.BufferedImage(7, 5, java.awt.image.BufferedImage.TYPE_INT_RGB)
        for (x in 0 until 7) for (y in 0 until 5) picture.setRGB(x, y, (x * 36) shl 16 or (y * 50) shl 8 or 0x40)
        val encoded = java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(picture, "png", it) }.toByteArray()
        fun be32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        fun chunk(type: String, data: ByteArray): ByteArray {
            val typed = type.toByteArray(Charsets.ISO_8859_1) + data
            return be32(data.size) + typed + crcOf(typed, 0, typed.size)
        }
        val xmp = "XML:com.adobe.xmp\u0000\u0000\u0000\u0000\u0000" +
            """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:Description exif:GPSLatitude="35,39N"/></x:xmpmeta>"""
        val afterIhdr = 8 + 12 + 13
        val png = encoded.copyOfRange(0, afterIhdr) + chunk("eXIf", tiff()) +
            chunk("iTXt", xmp.toByteArray(Charsets.ISO_8859_1)) + encoded.copyOfRange(afterIhdr, encoded.size)
        val stripped = stripCompatLocationOnly(ImageData(png, "a.png")).bytes
        assertFalse(stripped.has(latitude))
        assertFalse(stripped.has("GPSLatitude"))
        val decoded = assertNotNull(javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(stripped)), "still a PNG")
        assertEquals(7, decoded.width)
        assertEquals(5, decoded.height)
        for (x in 0 until 7) for (y in 0 until 5) assertEquals(picture.getRGB(x, y), decoded.getRGB(x, y), "pixel $x,$y")
    }

    /** Gemini 12-07 H-02: a GPS directory that points into IFD0 neither fails nor damages IFD0. */
    @Test fun aGpsDirectoryPointingIntoIfd0DoesNotFail() {
        val t = tiff()
        // GPSInfo's value (offset 10 + 24 + 8 = 42 in the TIFF) -> 8, IFD0 itself.
        t[42] = 8; t[43] = 0; t[44] = 0; t[45] = 0
        val original = jpeg(t)
        val stripped = stripCompatLocationOnly(ImageData(original, "photo.jpg")).bytes
        assertEquals(original.size, stripped.size)
        assertEquals(listOf(0x0112, 0x0131), tiffOf(stripped).tags(), "GPSInfo goes; IFD0 is not zeroed")
        assertEquals(6, tiffOf(stripped).orientation())
    }

    /** Gemini 12-07 H-02: an IFD0 whose next-IFD offset is cut off at the end of the data still loses GPSInfo. */
    @Test fun anIfd0WithoutItsNextOffsetAtTheEndLosesGpsInfo() {
        val out = java.io.ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v); out.write(v shr 8) }
        fun u32(v: Long) { out.write(v.toInt()); out.write((v shr 8).toInt()); out.write((v shr 16).toInt()); out.write((v shr 24).toInt()) }
        out.write('I'.code); out.write('I'.code); u16(42); u32(8 + 2 + 24 + 30) // IFD0 at the end, after the GPS data
        // GPS IFD at 8: 1 entry (GPSLatitude -> 26, 24 bytes), next 0
        u16(1); u16(0x0002); u16(5); u32(3); u32(8 + 2 + 12 + 4L); u32(0)
        out.write((latitude + "_RATIONAL_DATA_24").toByteArray().copyOf(24))
        while (out.size() < 8 + 2 + 24 + 30) out.write(0)
        // IFD0: 2 entries (Orientation, GPSInfo -> 8), and no next-IFD offset: the data ends here.
        u16(2); u16(0x0112); u16(3); u32(1); u16(6); u16(0); u16(0x8825); u16(4); u32(1); u32(8)
        val tiffBytes = out.toByteArray()
        val original = jpeg(tiffBytes)
        val stripped = stripCompatLocationOnly(ImageData(original, "photo.jpg")).bytes
        assertFalse(stripped.has(latitude))
        assertEquals(original.size, stripped.size)
    }

    /** としあき(仮)'s attachment, its あぷ小 picture and its multiple pick (あいもげ pictures, あぷ小 ones) all go through it. */
    @Test fun toshiakisPostScreenRemovesThePlaceFromEveryPicture() {
        val screen = java.io.File("src/main/kotlin/ui/toshiaki/ToshiakiPostScreen.kt").readText()
        // SanitizedAttachment step 2: each goes through the strip that ends with the check; since step 5 that is the
        // type's factory (SanitizedAttachment.locationOnly). A tap's pick runs it as the form's counted work, which
        // the send waits for (attachmentWork.busy reads the form's work).
        val take = screen.substring(screen.indexOf("    suspend fun takeAttachment(picked: ImageData, pick: ToshiakiPick): Boolean {").also { check(it >= 0) })
        assertTrue(take.substring(0, 600).contains("SanitizedAttachment.locationOnly(picked)"))
        val accept = screen.substring(screen.indexOf("    fun acceptAttachment(picked: ImageData) {").also { check(it >= 0) })
        assertTrue(Regex("""formWork\.start\(scope, pick\) \{[^{}]*takeAttachment\(picked, pick\)""").containsMatchIn(accept.substring(0, 500)), "the send waits for it")
        assertTrue(screen.contains("val busy: Boolean get() = form.isWorking"))
        // Runs inside the pick's own read (suspend), so an older pick never opens the dialog last.
        val ups = screen.substring(screen.indexOf("    suspend fun acceptUpsAttachment(picked: ImageData, pick: ToshiakiPick) {").also { check(it >= 0) })
        assertTrue(ups.indexOf("SanitizedAttachment.locationOnly(picked)") in 0 until ups.indexOf("prepareCompatUpsUpload("))
        // Owner 2026-12-07 (external review 12-07): one at a time from the temp files, in locateCompatPickedPictures.
        assertTrue(screen.contains("val located = locateCompatPickedPictures(picked)"))
        assertTrue(screen.indexOf("locateCompatPickedPictures(picked)") < screen.indexOf("located, attachment, isBuild"))
        val multi = java.io.File("src/main/kotlin/ui/toshiaki/ToshiakiMultiPictures.kt").readText()
        val locate = multi.substring(multi.indexOf("internal suspend fun locateCompatPickedPictures("))
        assertTrue(locate.substring(0, 700).contains("SanitizedAttachment.locationOnly(picture.read()).getOrThrow()"), "every picture, and one that fails fails the pick")
    }

    /** A picture already stripped comes back as the same object, so the あいもげ pictures stay paired with it. */
    @Test fun aStrippedPictureIsReturnedAsItIs() {
        val once = stripCompatLocationOnly(ImageData(jpeg(), "photo.jpg"))
        assertSame(once, stripCompatLocationOnly(once))
    }

    @Test fun aPictureWithoutAPlaceIsReturnedAsItIs() {
        val plain = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + scan
        val image = ImageData(plain, "plain.jpg")
        assertSame(image, stripCompatLocationOnly(image))
    }

    // SanitizedAttachment step 2 (N3): the handwriting flag no longer passes the strip (it is set from a draft without
    // looking at the content); a flagged picture with GPS loses it and keeps the flag. Before, it came back as it was.
    @Test fun aFlaggedPictureLosesItsPlaceAndKeepsTheFlag() {
        val handwriting = ImageData(jpeg(), "oekaki.png", isHandwriting = true)
        val stripped = stripCompatLocationOnly(handwriting)
        assertFalse(stripped.bytes.has(latitude))
        assertTrue(stripped.isHandwriting)
    }

    /**
     * Audit 2026-12-08 G20 / S09-03: the checks after the strip and after the redraw ran on the caller's (the form's
     * Main) thread. The check is run here from a thread of the test's own and must not run on it.
     */
    @Test fun theWholeCheckRunsOffTheCallersThread() {
        val caller = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "caller-thread") }
        try {
            val seen = mutableListOf<String>()
            kotlinx.coroutines.runBlocking(caller.asCoroutineDispatcher()) {
                compatLocationCheckThreadProbe = { seen += currentThreadName() }
                try { assertTrue(ensureNoCompatLocationReporting(ImageData(jpeg(), "a.jpg")).isSuccess) } finally { compatLocationCheckThreadProbe = null }
            }
            assertTrue(seen.size >= 2, seen.toString())
            assertFalse(seen.any { it == "caller-thread" }, seen.toString())
        } finally { caller.shutdown() }
    }
}
