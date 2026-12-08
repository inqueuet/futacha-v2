package com.valoser.futacha.shared.media.video

import com.valoser.futacha.shared.media.prompt.*
import com.valoser.futacha.testing.video.VideoEditFixtures
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.*

/** Audit MED-01: the mosaic export keeps generation tags only, never the source's location or device tags. */
class VideoMetadataPrivacyTest {
    private val location = "+35.6895+139.6917+040.000/"
    private val iphoneTags = listOf(
        "com.apple.quicktime.location.ISO6709" to location,
        "com.apple.quicktime.make" to "Apple",
        "com.apple.quicktime.model" to "iPhone 15 Pro",
        "com.apple.quicktime.software" to "18.1",
        "com.apple.quicktime.creationdate" to "2026-12-01T10:00:00+0900",
        "prompt" to "a cat, Steps: 20, Seed: 9007199254740993",
        "com.apple.quicktime.comment" to "family movie",
    )

    @Test fun exportDropsLocationAndDeviceTagsAndKeepsGenerationTags(): Unit = runBlocking {
        val directory = Files.createTempDirectory("video-metadata-privacy").toFile()
        try {
            val input = File(directory, "input.mp4").apply { writeBytes(sourceWith(iphoneTags, udtaLocation = location)) }
            val output = File(directory, "output.mp4").apply { writeBytes(VideoEditFixtures.bytes("rotated")) }
            val prechecked = requirePreservableVideoMetadata(input.absolutePath)
            assertEquals(listOf("prompt", "com.apple.quicktime.comment"), prechecked.fields.map { it.key })

            preserveEditedVideoMetadata(input.absolutePath, output.absolutePath, 2)
            val bytes = output.readBytes()
            val text = bytes.decodeToString()
            assertFalse(text.contains(location), "the GPS location must not reach the exported file")
            assertFalse(text.contains("ISO6709"))
            assertFalse(text.contains("iPhone 15 Pro"))
            assertFalse(text.contains("com.apple.quicktime.make"))
            assertFalse(text.contains("creationdate"))

            val scan = VideoMetadataReader(16 * 1024 * 1024).read(bytes.size.toLong()) { offset, count ->
                bytes.copyOfRange(offset.toInt(), offset.toInt() + count)
            }
            val saved = PreservedVideoMetadata.fromScan(scan)
            assertEquals(
                listOf(PreservedVideoMetadata.Field("prompt", iphoneTags[5].second),
                    PreservedVideoMetadata.Field("com.apple.quicktime.comment", "family movie")),
                saved.fields
            )
            assertEquals(2, saved.edits.single().regionCount)
        } finally { directory.deleteRecursively() }
    }

    @Test fun reeditingAnOlderExportScrubsTheLocationItStillCarries(): Unit = runBlocking {
        // An export written before the fix holds the location inside its preservation record.
        val older = PreservedVideoMetadata(
            fields = iphoneTags.map { PreservedVideoMetadata.Field(it.first, it.second) },
            edits = listOf(PreservedVideoMetadata.Edit(atUtc = "2026-12-01T00:00:00Z", regionCount = 1))
        )
        val scan = VideoMetadataScan(listOf(VideoMetadataField(PRESERVED_VIDEO_METADATA_KEY, older.encode(), "record")),
            MetadataCoverage.MP4_METADATA, emptySet())
        val restored = PreservedVideoMetadata.fromScan(scan)
        assertEquals(listOf("prompt", "com.apple.quicktime.comment"), restored.fields.map { it.key })
        assertEquals(older.edits, restored.edits)
    }

    /** F-7 / S-4: a source's XMP is rebuilt from its AI declaration alone; GPS, device, author and paths go. */
    @Test fun theSourcesXmpKeepsOnlyItsAiDeclaration() {
        val declaration = "http://cv.iptc.org/newscodes/digitalsourcetype/trainedAlgorithmicMedia"
        val xmp = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF><rdf:Description exif:GPSLatitude="35,41.3N" """ +
            """tiff:Model="ILCE-7M4" dc:creator="山田" Iptc4xmpExt:DigitalSourceType="$declaration">""" +
            """<xmpMM:History><rdf:Seq><rdf:li stRef:filePath="C:\\yamada\\clip.prproj"/></rdf:Seq></xmpMM:History>""" +
            """</rdf:Description></rdf:RDF></x:xmpmeta>"""
        val scan = VideoMetadataScan(listOf(VideoMetadataField("com.adobe.xmp", xmp, "xmp"), VideoMetadataField("prompt", "a cat", "udta")),
            MetadataCoverage.MP4_METADATA, emptySet())
        val saved = PreservedVideoMetadata.fromScan(scan)
        val kept = saved.fields.single { it.key == "com.adobe.xmp" }.value
        for (gone in listOf("GPSLatitude", "ILCE-7M4", "山田", "prproj", "History")) assertFalse(kept.contains(gone), gone)
        assertTrue(kept.contains("DigitalSourceType=\"$declaration\""))
        assertEquals("a cat", saved.fields.single { it.key == "prompt" }.value)
    }

    /** An XMP without a declaration goes; a manifest's declaration is kept in the rebuilt XMP, the manifest goes. */
    @Test fun anXmpWithoutADeclarationGoesAndAManifestsDeclarationIsKept() {
        val noDeclaration = VideoMetadataScan(listOf(VideoMetadataField("com.adobe.xmp", "<x:xmpmeta exif:GPSLatitude=\"1\"/>", "xmp")),
            MetadataCoverage.MP4_METADATA, emptySet())
        assertTrue(PreservedVideoMetadata.fromScan(noDeclaration).fields.isEmpty())
        val manifest = "c2pa.actions digitalSourceType https://cv.iptc.org/newscodes/digitalsourcetype/compositeWithTrainedAlgorithmicMedia stds.exif GPS".encodeToByteArray()
        val withManifest = VideoMetadataScan(emptyList(), MetadataCoverage.MP4_METADATA, setOf(MetadataLimitation.C2PA), listOf(manifest))
        val saved = PreservedVideoMetadata.fromScan(withManifest)
        assertTrue(saved.sourceC2pa.isEmpty())
        assertTrue(saved.fields.single().value.contains("compositeWithTrainedAlgorithmicMedia"))
    }

    private fun uint(value: Long) = ByteArray(4) { (value ushr ((3 - it) * 8)).toByte() }
    private fun box(type: String, payload: ByteArray) = uint(payload.size + 8L) + type.encodeToByteArray() + payload
    private fun sourceWith(tags: List<Pair<String, String>>, udtaLocation: String): ByteArray {
        var keys = uint(0) + uint(tags.size.toLong())
        var ilst = ByteArray(0)
        tags.forEachIndexed { index, (key, value) ->
            keys += box("mdta", key.encodeToByteArray())
            val data = box("data", uint(1) + uint(0) + value.encodeToByteArray())
            ilst += uint(data.size + 8L) + uint(index + 1L) + data
        }
        val handler = box("hdlr", uint(0) + uint(0) + "mdta".encodeToByteArray() + ByteArray(13))
        val meta = box("meta", uint(0) + handler + box("keys", keys) + box("ilst", ilst))
        // QuickTime's classic ©xyz user-data location string: 16-bit length, 16-bit language, text.
        val xyz = location.encodeToByteArray()
        val classic = uint(xyz.size + 12L) + byteArrayOf(0xa9.toByte(), 'x'.code.toByte(), 'y'.code.toByte(), 'z'.code.toByte()) +
            byteArrayOf((xyz.size shr 8).toByte(), xyz.size.toByte(), 0x15, 0xc7.toByte()) + udtaLocation.encodeToByteArray()
        return box("ftyp", "isom".encodeToByteArray() + uint(0) + "isom".encodeToByteArray()) +
            box("moov", box("udta", classic + meta))
    }
}
