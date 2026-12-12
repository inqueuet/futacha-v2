package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import com.valoser.futacha.shared.util.CompatImageOrientation
import com.valoser.futacha.shared.util.CompatPostImageFormat
import com.valoser.futacha.shared.util.compatPostLosslessSanitizedImage
import com.valoser.futacha.shared.util.stripCompatGifMetadataBlocks

/** Audit MED-09: 「位置情報・EXIFを削除」 also drops a GIF's XMP and comment blocks, and the GIF stays animated. */
class CompatPostGifMetadataStripTest {
    private val upright = CompatImageOrientation(0, false)

    @Test
    fun stripDropsXmpCommentAndUnknownApplicationBlocksAndKeepsTheAnimation() {
        val source = animatedGif(withMetadata = true)
        val stripped = assertNotNull(
            compatPostLosslessSanitizedImage(source, CompatPostImageFormat.GIF, upright, Int.MAX_VALUE, stripGifMetadata = true)
        )
        val text = stripped.decodeToString()
        assertFalse(text.contains("XMP DataXMP"))
        assertFalse(text.contains("GPSLatitude"))
        assertFalse(text.contains("C:\\Users\\me"))
        assertFalse(text.contains("MGK8BIM0000"))
        assertContentEquals(animatedGif(withMetadata = false), stripped)
        assertTrue(text.contains("NETSCAPE2.0"), "the loop block keeps the GIF animated")
        assertEquals(2, stripped.count { it == 0x2C.toByte() })
        assertEquals(0x3B.toByte(), stripped.last())
    }

    @Test
    fun gifWithoutTheSettingAndMalformedGifAreUploadedAsBefore() {
        val source = animatedGif(withMetadata = true)
        assertSame(source, compatPostLosslessSanitizedImage(source, CompatPostImageFormat.GIF, upright, Int.MAX_VALUE))
        val malformed = "GIF89a-animated-frames".encodeToByteArray()
        assertSame(malformed, compatPostLosslessSanitizedImage(malformed, CompatPostImageFormat.GIF, upright, Int.MAX_VALUE, stripGifMetadata = true))
        assertNull(stripCompatGifMetadataBlocks(malformed))
        // C-3: a GIF cut short used to go as it was (null here), comment and XMP included. It is now read as far as it
        // goes; the expectation for this strip-ON case changed with the behaviour (strip-OFF above stays byte-identical).
        val cut = assertNotNull(stripCompatGifMetadataBlocks(source.copyOf(source.size - 20)))
        assertNoMetadata(cut)
        assertEquals(1, cut.count { it == 0x2C.toByte() }, "the frame that is whole is kept; the cut one goes")
        assertEquals(0x3B.toByte(), cut.last())
    }

    private fun assertNoMetadata(bytes: ByteArray) {
        val text = bytes.decodeToString()
        assertFalse(text.contains("XMP DataXMP"))
        assertFalse(text.contains("GPSLatitude"))
        assertFalse(text.contains("C:\\Users\\me"))
        assertFalse(text.contains("MGK8BIM0000"))
    }

    // C-3: the realistic cases: no trailer (some encoders, a cut download), a cut last frame, a stray byte.
    @Test
    fun aGifCutShortIsStrippedAsFarAsItGoesAndGetsATrailer() {
        val source = animatedGif(withMetadata = true)
        val clean = animatedGif(withMetadata = false)
        // No trailer: the same as the whole GIF stripped.
        assertContentEquals(clean, stripCompatGifMetadataBlocks(source.copyOf(source.size - 1)))
        // The last frame's data cut: its complete sub-blocks are kept and closed, so both frames remain.
        val cutFrame = assertNotNull(stripCompatGifMetadataBlocks(source.copyOf(source.size - 3)))
        assertNoMetadata(cutFrame)
        assertEquals(2, cutFrame.count { it == 0x2C.toByte() })
        assertEquals(listOf<Byte>(0, 0x3B), cutFrame.takeLast(2))
        // A byte that starts no block after the first frame: the rest is dropped.
        val frameLength = 23
        val firstFrameEnd = source.size - 1 - frameLength
        val stray = source.copyOf(firstFrameEnd) + byteArrayOf(0x55) + source.copyOfRange(firstFrameEnd, source.size)
        val readable = assertNotNull(stripCompatGifMetadataBlocks(stray))
        assertNoMetadata(readable)
        assertEquals(1, readable.count { it == 0x2C.toByte() })
        // A zero between blocks is padding: skipped, every frame kept.
        val padded = source.copyOf(firstFrameEnd) + byteArrayOf(0) + source.copyOfRange(firstFrameEnd, source.size)
        assertContentEquals(clean, stripCompatGifMetadataBlocks(padded))
        // With the setting on, the upload takes the readable part.
        assertContentEquals(clean, compatPostLosslessSanitizedImage(source.copyOf(source.size - 1), CompatPostImageFormat.GIF, upright, Int.MAX_VALUE, stripGifMetadata = true))
    }

    @Test
    fun cleanGifIsUnchangedAndBytesAfterTheTrailerAreDropped() {
        val clean = animatedGif(withMetadata = false)
        assertContentEquals(clean, stripCompatGifMetadataBlocks(clean))
        assertContentEquals(clean, stripCompatGifMetadataBlocks(clean + "trailing path C:\\Users\\me".encodeToByteArray()))
    }

    internal fun animatedGif(withMetadata: Boolean): ByteArray {
        val out = ArrayList<Byte>()
        fun add(vararg values: Int) { values.forEach { out += it.toByte() } }
        fun add(bytes: ByteArray) { bytes.forEach { out += it } }
        fun subBlocks(data: ByteArray) {
            data.toList().chunked(255).forEach { chunk -> add(chunk.size); add(chunk.toByteArray()) }
            add(0)
        }
        add("GIF89a".encodeToByteArray())
        add(2, 0, 2, 0, 0x80, 0, 0) // 2x2, global colour table of 2 entries
        add(0, 0, 0, 255, 255, 255)
        add(0x21, 0xFF, 11); add("NETSCAPE2.0".encodeToByteArray()); add(3, 1, 0, 0, 0)
        if (withMetadata) {
            add(0x21, 0xFE); subBlocks("saved from C:\\Users\\me\\secret.gif".encodeToByteArray())
            // XMP as Adobe writes it: raw packet followed by the 257-byte magic trailer.
            add(0x21, 0xFF, 11); add("XMP DataXMP".encodeToByteArray())
            add("<x:xmpmeta><exif:GPSLatitude>35,41N</exif:GPSLatitude></x:xmpmeta>".encodeToByteArray())
            add(1); for (value in 255 downTo 0) add(value); add(0)
            add(0x21, 0xFF, 11); add("MGK8BIM0000".encodeToByteArray()); subBlocks(ByteArray(300) { 7 })
        }
        repeat(2) { frame ->
            add(0x21, 0xF9, 4, 0x04, 10, 0, 0, 0) // graphic control: 0.1 s delay
            add(0x2C, 0, 0, 0, 0, 2, 0, 2, 0, 0)
            add(2); add(2, 0x44 + frame, 0x01); add(0)
        }
        add(0x3B)
        return out.toByteArray()
    }
}
