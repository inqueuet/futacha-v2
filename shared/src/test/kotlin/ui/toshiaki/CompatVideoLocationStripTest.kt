package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.staged
import com.valoser.futacha.shared.util.ImageData
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import com.valoser.futacha.shared.util.stripCompatVideoChecked
import com.valoser.futacha.shared.util.blankXmpLocation
import com.valoser.futacha.shared.util.scrubVideoLocationText
import com.valoser.futacha.shared.util.stripCompatVideoLocation
import com.valoser.futacha.shared.util.stripIsoBmffLocation
import com.valoser.futacha.shared.util.stripCompatPickedPicture

/**
 * Final audit S-2: videos filmed on a phone carry where they were filmed (`©xyz`, `loci`, QuickTime's
 * `com.apple.quicktime.location.ISO6709`); with location removal on they were sent as picked. The location boxes are
 * now turned into zeroed `free` boxes of the same size, without re-encoding; a file whose boxes do not read is left as
 * it is. Small synthetic MP4/MOV files.
 */
class CompatVideoLocationStripTest {
    private val place = "+35.6586+139.7454+040.000/"

    private fun u32(v: Long) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    private fun box(type: String, vararg body: ByteArray): ByteArray {
        val content = body.fold(ByteArray(0)) { acc, b -> acc + b }
        val typeBytes = ByteArray(4) { (type[it].code and 0xff).toByte() }
        return u32(8L + content.size) + typeBytes + content
    }
    private fun fullBox(type: String, vararg body: ByteArray) = box(type, ByteArray(4), *body)
    private val ftyp = box("ftyp", "isom".encodeToByteArray(), u32(0), "isommp41".encodeToByteArray())
    private val mvhd = fullBox("mvhd", ByteArray(96))
    private val mdat = box("mdat", ByteArray(64) { it.toByte() })

    /** What an Android phone writes: moov/udta/©xyz. */
    private fun androidMp4(): ByteArray {
        val xyz = box("©xyz", u32(place.length.toLong() shl 16 or 0x15c7), place.encodeToByteArray())
        return ftyp + box("moov", mvhd, box("udta", xyz)) + mdat
    }

    /** What an iPhone writes: moov/meta (QuickTime) with keys and ilst. */
    private fun iphoneMov(): ByteArray {
        fun key(name: String) = u32(8L + name.length) + "mdta".encodeToByteArray() + name.encodeToByteArray()
        val keys = fullBox("keys", u32(2), key("com.apple.quicktime.make"), key("com.apple.quicktime.location.ISO6709"))
        fun data(text: String) = box("data", u32(1), u32(0), text.encodeToByteArray())
        val item1 = u32(8L + data("Apple").size) + u32(1) + data("Apple")
        val item2 = u32(8L + data(place).size) + u32(2) + data(place)
        val meta = box("meta", box("hdlr", ByteArray(4), u32(0), "mdta".encodeToByteArray(), ByteArray(13)), keys, box("ilst", item1, item2))
        return box("ftyp", "qt  ".encodeToByteArray(), u32(0), "qt  ".encodeToByteArray()) + box("moov", mvhd, meta) + mdat
    }

    private fun ByteArray.has(text: String) = decodeToString(throwOnInvalidSequence = false).contains(text)

    @Test fun anAndroidVideosPlaceIsRemovedInPlace() {
        val original = androidMp4()
        val stripped = stripIsoBmffLocation(original)!!
        assertEquals(original.size, stripped.size, "same size: no offset moves")
        assertFalse(stripped.has(place))
        assertEquals(-1, stripped.indexOfSequenceOrMinus(byteArrayOf(0xa9.toByte(), 'x'.code.toByte(), 'y'.code.toByte(), 'z'.code.toByte())))
        assertTrue(stripped.has("free"))
        assertTrue(original.has(place), "the picked bytes are not changed")
        // Everything else is byte for byte the same (the media data, the movie header).
        val xyzAt = original.indexOfSequence(byteArrayOf(0xa9.toByte(), 'x'.code.toByte(), 'y'.code.toByte(), 'z'.code.toByte()))
        assertContentEquals(original.copyOfRange(0, xyzAt), stripped.copyOfRange(0, xyzAt))
        assertContentEquals(original.copyOfRange(original.size - mdat.size, original.size), stripped.copyOfRange(stripped.size - mdat.size, stripped.size))
    }

    @Test fun anIphoneVideosLocationItemIsRemovedAndTheOthersKept() {
        val original = iphoneMov()
        val stripped = stripIsoBmffLocation(original)!!
        assertEquals(original.size, stripped.size)
        assertFalse(stripped.has(place))
        assertTrue(stripped.has("Apple"), "the other items stay")
    }

    @Test fun lociInATracksUserDataAndAnIsoMetaAreRemovedToo() {
        val loci = fullBox("loci", u32(0x55c4), "Tokyo Tower".encodeToByteArray(), ByteArray(1), ByteArray(12))
        val isoMeta = fullBox("meta", fullBox("hdlr", u32(0), "mdir".encodeToByteArray(), ByteArray(13)),
            box("ilst", box("©xyz", box("data", u32(1), u32(0), place.encodeToByteArray()))))
        val file = ftyp + box("moov", mvhd, box("trak", box("udta", loci)), box("udta", isoMeta, ByteArray(4))) + mdat
        val stripped = stripIsoBmffLocation(file)!!
        assertEquals(file.size, stripped.size)
        assertFalse(stripped.has("Tokyo Tower"))
        assertFalse(stripped.has(place))
    }

    @Test fun aFileWithoutALocationIsReturnedAsItIs() {
        val file = ftyp + box("moov", mvhd) + mdat
        assertSame(file, stripIsoBmffLocation(file))
    }

    @Test fun aLargeSizeBoxAndAnOpenEndedMdatAreRead() {
        val big = u32(1) + "free".encodeToByteArray() + u32(0) + u32(16L + 32) + ByteArray(32)
        val openEnded = u32(0) + "mdat".encodeToByteArray() + ByteArray(20)
        val file = ftyp + box("moov", mvhd, box("udta", box("©xyz", u32(0), place.encodeToByteArray()))) + big + openEnded
        val stripped = stripIsoBmffLocation(file)!!
        assertFalse(stripped.has(place))
    }

    @Test fun aBoxTreeThatDoesNotReadLeavesTheFileAsItIs() {
        val original = androidMp4()
        // The moov claims more bytes than the file has.
        val broken = original.copyOf().also { u32(100_000).copyInto(it, ftyp.size) }
        assertNull(stripIsoBmffLocation(broken))
        val video = ImageData(broken, "clip.mp4")
        // S-2 (Phase 13): a tree that does not read is not sent with its place any more - the coordinates are zeroed.
        val scrubbed = stripCompatVideoLocation(video)
        assertFalse(scrubbed.bytes.has(place), "the place is gone although the box cannot be found")
        assertEquals(broken.size, scrubbed.bytes.size)
        // A box smaller than its own header.
        val tiny = original.copyOf().also { u32(4).copyInto(it, ftyp.size) }
        assertNull(stripIsoBmffLocation(tiny))
        // A deep nest of udta boxes does not recurse without end.
        var nested = box("udta")
        repeat(40) { nested = box("udta", nested) }
        assertNull(stripIsoBmffLocation(ftyp + box("moov", nested)))
    }

    /** S-2 (Phase 13): the file's first box decides, not its name; handwriting stays as it is. */
    // SanitizedAttachment step 2 (N3): the handwriting flag no longer passes the strip (before, a flagged video came back
    // as it was, place included).
    @Test fun everyNameIsHandledByWhatTheFileIsAndTheHandwritingFlagToo() {
        for (name in listOf("a.mp4", "a.MOV", "a.m4v", "a.3gp", "a.webm", "a.bin", "noextension")) {
            val stripped = stripCompatVideoLocation(ImageData(androidMp4(), name)).bytes
            assertFalse(stripped.has(place), name)
            assertTrue(stripped.has("free"), "$name: stripped as ISO media (the box turned free)")
        }
        val handwriting = stripCompatVideoLocation(ImageData(androidMp4(), "a.mp4", isHandwriting = true))
        assertFalse(handwriting.bytes.has(place))
        assertTrue(handwriting.isHandwriting)
    }

    /** A WebM (EBML) with a coordinate tag loses the coordinate; one without any is returned as it is. */
    @Test fun aWebmLosesItsCoordinatesInPlace() {
        val ebml = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())
        val withPlace = ebml + ByteArray(32) { 7 } + "LOCATION".encodeToByteArray() + place.encodeToByteArray() + ByteArray(16)
        val stripped = stripCompatVideoLocation(ImageData(withPlace, "a.webm")).bytes
        assertFalse(stripped.has(place))
        assertEquals(withPlace.size, stripped.size)
        val plain = ImageData(ebml + ByteArray(64) { 3 }, "a.webm")
        assertSame(plain, stripCompatVideoLocation(plain))
    }

    // Owner's check (2026-12-07): a WebM with LOCATION=35.5, 139.5 (not ISO 6709) came back byte for byte the same,
    // and ffprobe read the place from it.
    private fun ebmlElement(id: Int, body: ByteArray): ByteArray {
        val idBytes = if (id > 0xFFFFFF) byteArrayOf((id shr 24).toByte(), (id shr 16).toByte(), (id shr 8).toByte(), id.toByte())
        else if (id > 0xFFFF) byteArrayOf((id shr 16).toByte(), (id shr 8).toByte(), id.toByte())
        else if (id > 0xFF) byteArrayOf((id shr 8).toByte(), id.toByte()) else byteArrayOf(id.toByte())
        require(body.size < 0x3FFF)
        return idBytes + byteArrayOf((0x40 or (body.size shr 8)).toByte(), body.size.toByte()) + body
    }
    private fun simpleTag(name: String, value: String) =
        ebmlElement(0x67C8, ebmlElement(0x45A3, name.encodeToByteArray()) + ebmlElement(0x447A, "und".encodeToByteArray()) +
            ebmlElement(0x4487, value.encodeToByteArray()))
    private fun webmWithTags(vararg tags: ByteArray): ByteArray {
        val header = ebmlElement(0x1A45DFA3, ebmlElement(0x4282, "webm".encodeToByteArray()))
        val tagsElement = ebmlElement(0x1254C367, ebmlElement(0x7373, tags.fold(ByteArray(0)) { a, b -> a + b }))
        return header + ebmlElement(0x18538067, ByteArray(40) { (it * 7).toByte() } + tagsElement)
    }

    @Test fun aWebmLocationTagInAnyFormLosesItsValue() {
        val file = webmWithTags(simpleTag("TITLE", "my video"), simpleTag("LOCATION", "35.5, 139.5"),
            simpleTag("RECORDING_LOCATION", "Tokyo"), simpleTag("com.apple.quicktime.GPS", "35.5 139.5"))
        val stripped = stripCompatVideoLocation(ImageData(file, "a.webm")).bytes
        assertEquals(file.size, stripped.size)
        assertFalse(stripped.has("35.5, 139.5"))
        assertFalse(stripped.has("Tokyo"))
        assertFalse(stripped.has("35.5 139.5"))
        assertTrue(stripped.has("my video"), "other tags stay")
        assertTrue(stripped.has("LOCATION"), "the tag's name stays, only its value goes")
        assertContentEquals(file.copyOfRange(0, 30), stripped.copyOfRange(0, 30), "the header is untouched")
    }

    /** A real WebM from ffmpeg (`-metadata LOCATION="35.5, 139.5" -metadata title="keep me"`, VP9, 686 bytes). */
    @Test fun aRealWebmFromFfmpegLosesItsLocationTag() {
        val file = checkNotNull(javaClass.classLoader!!.getResourceAsStream("compat-video/location-tag.webm")).readBytes()
        assertTrue(file.has("35.5, 139.5"))
        val stripped = stripCompatVideoLocation(ImageData(file, "location-tag.webm")).bytes
        assertEquals(file.size, stripped.size)
        assertFalse(stripped.has("35.5, 139.5"))
        assertTrue(stripped.has("keep me"))
        // Read back with ffprobe by hand: build/tmp/location-tag-stripped.webm.
        java.io.File("build/tmp").mkdirs()
        java.io.File("build/tmp/location-tag-stripped.webm").writeBytes(stripped)
    }

    /** Audit 2026-12-08 S09-01: the strip and then the check after it; a stripped WebM was always taken for one with a place left. */
    @Test fun aRealWebmPassesTheCheckAfterItsStrip() = runBlocking {
        val file = checkNotNull(javaClass.classLoader!!.getResourceAsStream("compat-video/location-tag.webm")).readBytes()
        val once = stripCompatVideoLocation(ImageData(file, "location-tag.webm"))
        assertSame(once, stripCompatVideoLocation(once), "a second strip changes nothing")
        val checked = stripCompatVideoChecked(ImageData(file, "location-tag.webm")).getOrThrow()
        assertFalse(checked.bytes.has("35.5, 139.5"))
        assertTrue(checked.bytes.has("keep me"))
    }

    // The owner's check (2026-12-07): the same LOCATION=35.5, 139.5 in an MP4 (ffmpeg -movflags use_metadata_tags, a
    // QuickTime `keys` name LOCATION, not com.apple.quicktime.location.*) came back byte for byte the same.
    @Test fun aRealMp4FromFfmpegLosesItsLocationKey() {
        val file = checkNotNull(javaClass.classLoader!!.getResourceAsStream("compat-video/location-key.mp4")).readBytes()
        assertTrue(file.has("35.5, 139.5"))
        val stripped = stripCompatVideoLocation(ImageData(file, "location-key.mp4")).bytes
        assertEquals(file.size, stripped.size)
        assertFalse(stripped.has("35.5, 139.5"))
        assertTrue(stripped.has("my video"), "other items stay")
        // Read back with ffprobe by hand: build/tmp/location-key-stripped.mp4.
        java.io.File("build/tmp").mkdirs()
        java.io.File("build/tmp/location-key-stripped.mp4").writeBytes(stripped)
    }

    @Test fun aWebmWithoutPlaceTagsIsReturnedAsItIs() {
        val plain = ImageData(webmWithTags(simpleTag("TITLE", "LOCATION is not a name here")), "a.webm")
        assertSame(plain, stripCompatVideoLocation(plain))
    }

    /** The XMP `uuid` box of an MP4: the GPS and place fields go, the AI-edit declaration and the rest stay. */
    @Test fun anXmpPacketLosesItsPlaceAndKeepsTheRest() {
        val xmp = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF><rdf:Description exif:GPSLatitude="35,39.5N" """ +
            """exif:GPSLongitude='139,44.7E' Iptc4xmpExt:DigitalSourceType="http://cv.iptc.org/newscodes/digitalsourcetype/compositeWithTrainedAlgorithmicMedia">""" +
            """<photoshop:City>港区</photoshop:City><Iptc4xmpExt:LocationCreated><rdf:Bag><rdf:li>東京</rdf:li></rdf:Bag></Iptc4xmpExt:LocationCreated>""" +
            """<exif:GPSAltitude/><dc:title>clip</dc:title></rdf:Description></rdf:RDF></x:xmpmeta>"""
        val uuid = box("uuid", ByteArray(16) { 0x42 }, xmp.encodeToByteArray())
        val file = ftyp + box("moov", mvhd) + uuid + mdat
        val stripped = stripCompatVideoLocation(ImageData(file, "a.mp4")).bytes
        assertEquals(file.size, stripped.size)
        for (gone in listOf("GPSLatitude", "GPSLongitude", "港区", "東京", "LocationCreated", "GPSAltitude")) {
            assertFalse(stripped.has(gone), gone)
        }
        for (kept in listOf("compositeWithTrainedAlgorithmicMedia", "<dc:title>clip</dc:title>", "</x:xmpmeta>")) {
            assertTrue(stripped.has(kept), kept)
        }
    }

    /**
     * Gemini 12-07 H-03: a coordinate inside an XMP packet beside a field the XMP rules blank stays removed (it was
     * written back from the original bytes), and inside the packet it becomes spaces, not NULs.
     */
    @Test fun aCoordinateInsideAnXmpPacketStaysRemovedAsSpaces() {
        val xmp = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:Description exif:GPSLatitude="35,39N">""" +
            """<dc:description>filmed at $place</dc:description></rdf:Description></x:xmpmeta>"""
        val file = ByteArray(8) { 1 } + xmp.encodeToByteArray() + ByteArray(8) { 2 }
        val stripped = scrubVideoLocationText(file)
        assertFalse(stripped.has(place), "the coordinate stays removed")
        assertFalse(stripped.has("GPSLatitude"))
        val packet = stripped.copyOfRange(8, 8 + xmp.encodeToByteArray().size)
        assertFalse(packet.any { it == 0.toByte() }, "no NUL inside the XML")
        assertTrue(stripped.has("<dc:description>filmed at "))
    }

    /**
     * Gemini 12-07 H-04: an empty location element followed by a full one of the same name blanks only those two, not
     * what lies between them; GPS names in another case and geo:lat / xmpDM:shotLocation go too.
     */
    @Test fun anEmptyElementBeforeAFullOneBlanksOnlyThoseTwo() {
        val packet = """<x:xmpmeta><rdf:Description><exif:GPSAltitude/>""" +
            """<Iptc4xmpExt:DigitalSourceType>trainedAlgorithmicMedia</Iptc4xmpExt:DigitalSourceType>""" +
            """<exif:GPSAltitude>40/1</exif:GPSAltitude><drone-dji:GpsLatitude>35.6</drone-dji:GpsLatitude>""" +
            """<geo:lat>35.6</geo:lat><geo:long>139.7</geo:long><xmpDM:shotLocation>渋谷</xmpDM:shotLocation></rdf:Description></x:xmpmeta>"""
        val blanked = blankXmpLocation(packet)
        assertEquals(packet.length, blanked.length)
        assertTrue(blanked.contains("<Iptc4xmpExt:DigitalSourceType>trainedAlgorithmicMedia</Iptc4xmpExt:DigitalSourceType>"))
        assertTrue(blanked.contains("</rdf:Description></x:xmpmeta>"))
        for (gone in listOf("GPSAltitude", "GpsLatitude", "geo:lat", "geo:long", "渋谷")) assertFalse(blanked.contains(gone), gone)
    }

    // Gemini 12-07 r2 R2-M03: `\b` ended a name at `-` or `.`, so an unrelated `<ns:State-Changed/>` was blanked, and
    // a namespace declaration named like a place went too.
    @Test fun onlyWholeLocationNamesGo() {
        val packet = """<rdf:Description xmlns:City="http://example.com/city/" photoshop:City="渋谷">""" +
            """<ns:State-Changed/><ns:Country.Code>JP</ns:Country.Code><photoshop:State>東京</photoshop:State></rdf:Description>"""
        val blanked = blankXmpLocation(packet)
        assertEquals(packet.length, blanked.length)
        assertTrue(blanked.contains("""xmlns:City="http://example.com/city/""""), "a namespace declaration stays")
        assertTrue(blanked.contains("<ns:State-Changed/>"))
        assertTrue(blanked.contains("<ns:Country.Code>JP</ns:Country.Code>"))
        for (gone in listOf("渋谷", "東京")) assertFalse(blanked.contains(gone), gone)
    }

    // The modes' strip (futacha with its toggle on, ふたばー風, ふたったー風) now removes a video's location too:
    // the あいもげ extras and the あぷ小 pictures go through it.
    @Test fun theModesStripRemovesAVideosLocation() = runBlocking {
        val video = ImageData(iphoneMov(), "IMG_0001.MOV")
        val stripped = stripCompatPickedPicture(video).getOrThrow()
        assertFalse(stripped.bytes.has(place))
        assertEquals("IMG_0001.MOV", stripped.fileName)
        val uploaded = mutableListOf<com.valoser.futacha.shared.util.SanitizedAttachment>()
        applyCompatPickedPictures(
            listOf(ImageData(androidMp4(), "1.mp4"), ImageData(androidMp4(), "2.mp4")).staged(), current = null, attachmentAllowed = true,
            isAimoge = false, boardUrl = "https://may.2chan.net/b/futaba.php",
            setAttachment = { true }, upload = { uploaded += it; it.fileName }, appendName = { true },
            prepareExtra = com.valoser.futacha.shared.ui.futaber.FUTABER_UPS_STRIP,
            prepareUpload = com.valoser.futacha.shared.ui.futaber.FUTABER_UPS_STRIP, isLatest = { true }
        )
        assertFalse(uploaded.single().bytes.has(place))
    }

    // ふたばー風・ふたったー風 attach a video as it is (no processing step): its location boxes now go on the way.
    @Test fun theFrozenModesAttachmentTakesAVideoWithoutItsLocation() {
        val attachment = com.valoser.futacha.shared.ui.futaber.FutaberAttachment(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), com.valoser.futacha.shared.ui.picker.PostFormWork("test") { "test" })
        val capabilities = com.valoser.futacha.shared.network.BoardPostingCapabilities(maxFileSizeBytes = 100_000, supportedExtensions = setOf("jpg", "mp4", "webm"))
        attachment.offer(ImageData(androidMp4(), "clip.mp4"), capabilities, isReply = false, attachment.work.ask())
        // SanitizedAttachment step 2: the video's strip ends with the location check, off the main thread (it was set
        // at once before).
        val attached = kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.withTimeout(10_000) { while (attachment.image == null) kotlinx.coroutines.delay(10); attachment.image!! }
        }
        assertEquals("clip.mp4", attached.fileName)
        assertFalse(attached.bytes.has(place))
        assertEquals(androidMp4().size, attached.bytes.size)
    }

    private fun ByteArray.indexOfSequenceOrMinus(needle: ByteArray): Int =
        (0..size - needle.size).firstOrNull { i -> needle.indices.all { this[i + it] == needle[it] } } ?: -1

    private fun ByteArray.indexOfSequence(needle: ByteArray): Int =
        (0..size - needle.size).first { i -> needle.indices.all { this[i + it] == needle[it] } }
}
