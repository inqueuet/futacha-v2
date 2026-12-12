package com.valoser.futacha.shared.util

/** A still-picture format told from its first bytes. */
internal enum class ImageSignature { JPEG, PNG, GIF, WEBP }

/**
 * The picture format by its exact signature, or null (Phase 14 stage 4, 11-S6: the copies in the post attachment path,
 * the あいもげ upload and the APNG check). JPEG: FF D8 FF; PNG: all 8 signature bytes; GIF: GIF87a or GIF89a;
 * WebP: RIFF, then WEBP at 8.
 */
internal fun imageSignatureOf(bytes: ByteArray): ImageSignature? {
    fun at(index: Int): Int = if (index < bytes.size) bytes[index].toInt() and 0xFF else -1
    fun ascii(offset: Int, text: String): Boolean = text.indices.all { at(offset + it) == text[it].code }
    return when {
        at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF -> ImageSignature.JPEG
        PNG_SIGNATURE.indices.all { at(it) == PNG_SIGNATURE[it] } -> ImageSignature.PNG
        ascii(0, "GIF87a") || ascii(0, "GIF89a") -> ImageSignature.GIF
        ascii(0, "RIFF") && ascii(8, "WEBP") -> ImageSignature.WEBP
        else -> null
    }
}

private val PNG_SIGNATURE = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
