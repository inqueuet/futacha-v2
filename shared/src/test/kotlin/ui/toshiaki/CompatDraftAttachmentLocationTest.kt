package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.state.classicstore.persistCompatPostAttachment
import com.valoser.futacha.shared.state.classicstore.restoreCompatDraftAttachment

// Gemini 12-07 M-06: a draft's kept attachment (one kept before S-1) was put back and sent with its place.
class CompatDraftAttachmentLocationTest {
    private val latitude = "LATVALUE"

    /** A JPEG whose EXIF has IFD0 -> GPSInfo -> GPSLatitude (24 bytes holding [latitude]). */
    private fun gpsJpeg(): ByteArray {
        val t = java.io.ByteArrayOutputStream()
        fun u16(v: Int) { t.write(v); t.write(v shr 8) }
        fun u32(v: Long) { t.write(v.toInt()); t.write((v shr 8).toInt()); t.write((v shr 16).toInt()); t.write((v shr 24).toInt()) }
        t.write('I'.code); t.write('I'.code); u16(42); u32(8)
        u16(1); u16(0x8825); u16(4); u32(1); u32(26); u32(0)
        u16(1); u16(0x0002); u16(5); u32(3); u32(44); u32(0)
        t.write((latitude + "_RATIONAL_DATA_24").toByteArray().copyOf(24))
        val body = "Exif\u0000\u0000".toByteArray() + t.toByteArray()
        val app1 = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((body.size + 2) shr 8).toByte(), (body.size + 2).toByte()) + body
        val scan = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 4, 1, 2) + ByteArray(16) { it.toByte() } + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app1 + scan
    }

    @Test fun aKeptAttachmentComesBackWithoutItsPlace() = runBlocking {
        val fs = InMemoryFileSystem()
        val original = gpsJpeg()
        assertTrue(String(original, Charsets.ISO_8859_1).contains(latitude))
        val locator = persistCompatPostAttachment(fs, com.valoser.futacha.shared.site.compatTabKey("https://may.2chan.net/b/res/1.htm"), ImageData(original, "kept.jpg")).getOrThrow()
        val restored = assertNotNull(restoreCompatDraftAttachment(fs, locator, isHandwriting = false))
        assertEquals(original.size, restored.bytes.size)
        assertFalse(String(restored.bytes, Charsets.ISO_8859_1).contains(latitude))
    }
}
