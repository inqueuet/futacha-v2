package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.ImageData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import com.valoser.futacha.shared.util.CompatLocationCheck
import com.valoser.futacha.shared.util.compatLocationCheck
import com.valoser.futacha.shared.util.iptcHasPlace

/**
 * Audit 2026-12-08 S09-02: an 8BIM block whose size is near Int.MAX_VALUE overflowed `data + size` past the bounds
 * check, and the next read threw StringIndexOutOfBoundsException out of the location check (ふたちゃ's attachment
 * coroutine has no catch).
 */
class CompatLocationCheckIptcTest {
    private fun be16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
    private fun be32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

    private fun jpegWithOverflowing8Bim(): ByteArray {
        val block = "8BIM".toByteArray(Charsets.ISO_8859_1) + be16(0x0405) + byteArrayOf(0, 0) + be32(0x7FFFFFFF) + ByteArray(24)
        val body = "Photoshop 3.0\u0000".toByteArray(Charsets.ISO_8859_1) + block
        val app13 = byteArrayOf(0xFF.toByte(), 0xED.toByte()) + be16(body.size + 2) + body
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app13 + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
    }

    @Test fun anOverflowingBlockSizeIsReadAsNoPlaceInsteadOfThrowing() {
        assertFalse(iptcHasPlace(jpegWithOverflowing8Bim()))
    }

    @Test fun theLocationCheckOfSuchAFileDoesNotThrow() {
        val check = compatLocationCheck(ImageData(jpegWithOverflowing8Bim(), "a.jpg"))
        assertEquals(CompatLocationCheck.NONE, check)
    }
}
