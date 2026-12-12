package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.valoser.futacha.shared.util.pngRawProfileHasGps

/**
 * Audit 2026-12-08 G21: a raw EXIF profile stored uncompressed (tEXt, or iTXt without compression) was copied whole and
 * then split into one string per byte, however long it was; only the compressed ones stopped at 1 MB. Past 1 MB it now
 * counts as left, as a compressed one past 1 MB does (the picture is redrawn rather than read further).
 */
class CompatRawProfileCapTest {
    private fun be32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

    private fun chunk(type: String, data: ByteArray): ByteArray =
        be32(data.size) + type.toByteArray(Charsets.ISO_8859_1) + data + ByteArray(4)

    private fun png(vararg chunks: ByteArray): ByteArray {
        val signature = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10)
        return chunks.fold(signature) { acc, c -> acc + c } + chunk("IEND", ByteArray(0))
    }

    private val keyword = "Raw profile type exif".toByteArray(Charsets.ISO_8859_1)

    /** Hex text with no EXIF in it, [size] bytes long. */
    private fun profileText(size: Int) = ByteArray(size) { '0'.code.toByte() }

    private fun textChunk(text: ByteArray) = chunk("tEXt", keyword + byteArrayOf(0) + text)

    /** iTXt: keyword, 0, compression flag 0, method 0, language "", 0, translated keyword "", 0, text. */
    private fun uncompressedITxtChunk(text: ByteArray) =
        chunk("iTXt", keyword + byteArrayOf(0, 0, 0) + byteArrayOf(0) + byteArrayOf(0) + text)

    @Test fun anUncompressedTextProfilePastTheCapCountsAsLeft() {
        assertTrue(pngRawProfileHasGps(png(textChunk(profileText(1024 * 1024 + 1)))))
    }

    @Test fun anUncompressedITxtProfilePastTheCapCountsAsLeft() {
        assertTrue(pngRawProfileHasGps(png(uncompressedITxtChunk(profileText(1024 * 1024 + 1)))))
    }

    @Test fun aShortProfileWithoutGpsIsStillReadAsNone() {
        assertFalse(pngRawProfileHasGps(png(textChunk(profileText(64)))))
        assertFalse(pngRawProfileHasGps(png(uncompressedITxtChunk(profileText(64)))))
    }
}
