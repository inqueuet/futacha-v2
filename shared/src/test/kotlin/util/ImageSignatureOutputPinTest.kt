package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.network.aimoge.aimogeAttachmentMime
import com.valoser.futacha.shared.ui.toshiaki.isCompatApngHeader
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Phase 14 stage 4 (11-S6, image format): what the hand-written signature checks answer, pinned before they share one
 * detector. Near misses (a short PNG signature, "GIF8" without the version, RIFF without WEBP) must stay unknown.
 */
class ImageSignatureOutputPinTest {
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun a(text: String) = text.toByteArray(Charsets.ISO_8859_1)
    private val png = b(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private fun chunk(type: String) = b(0, 0, 0, 0) + a(type) + b(0, 0, 0, 0)

    private val table: List<Triple<String, ByteArray, Pair<CompatPostImageFormat, String?>>> = listOf(
        Triple("jpeg", b(0xFF, 0xD8, 0xFF, 0xE0), CompatPostImageFormat.JPEG to "image/jpeg"),
        Triple("jpeg 3 bytes", b(0xFF, 0xD8, 0xFF), CompatPostImageFormat.JPEG to "image/jpeg"),
        Triple("jpeg 2 bytes", b(0xFF, 0xD8), CompatPostImageFormat.OTHER to null),
        Triple("png", png, CompatPostImageFormat.PNG to "image/png"),
        Triple("png 7 bytes", png.copyOf(7), CompatPostImageFormat.OTHER to null),
        Triple("png wrong last byte", png.copyOf().also { it[7] = 0 }, CompatPostImageFormat.OTHER to null),
        Triple("gif87a", a("GIF87a") + b(1, 0), CompatPostImageFormat.GIF to "image/gif"),
        Triple("gif89a", a("GIF89a"), CompatPostImageFormat.GIF to "image/gif"),
        Triple("gif8 only", a("GIF8xa"), CompatPostImageFormat.OTHER to null),
        Triple("webp", a("RIFF") + b(1, 2, 3, 4) + a("WEBPVP8 "), CompatPostImageFormat.WEBP to "image/webp"),
        Triple("riff wave", a("RIFF") + b(1, 2, 3, 4) + a("WAVE"), CompatPostImageFormat.OTHER to null),
        Triple("webp cut", a("RIFF") + b(1, 2, 3, 4) + a("WEB"), CompatPostImageFormat.OTHER to null),
        Triple("webm", b(0x1A, 0x45, 0xDF, 0xA3), CompatPostImageFormat.OTHER to "video/webm"),
        Triple("mp4", b(0, 0, 0, 0x18) + a("ftypisom"), CompatPostImageFormat.OTHER to "video/mp4"),
        Triple("heic", b(0, 0, 0, 0x18) + a("ftypheic"), CompatPostImageFormat.OTHER to null),
        Triple("empty", ByteArray(0), CompatPostImageFormat.OTHER to null),
    )

    @Test fun everyRowAnswersAsBefore() {
        table.forEach { (name, bytes, expected) ->
            assertEquals(expected.first, detectCompatPostImageFormat(bytes), name)
            assertEquals(expected.second, aimogeAttachmentMime(bytes), name)
        }
    }

    @Test fun apngNeedsTheWholeSignatureAndAnAnimationChunk() {
        assertEquals(true, isCompatApngHeader(png + chunk("IHDR") + chunk("acTL")))
        assertEquals(false, isCompatApngHeader(png + chunk("IHDR") + chunk("IDAT") + chunk("acTL")))
        assertEquals(false, isCompatApngHeader(png.copyOf().also { it[7] = 0 } + chunk("acTL")))
        assertEquals(false, isCompatApngHeader(png.copyOf(7)))
    }
}
