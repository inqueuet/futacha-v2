package com.valoser.futacha.shared.ui.image

import com.valoser.futacha.shared.util.readBytesWithin
import okio.BufferedSource

private const val COMPAT_ANIMATED_IMAGE_MAX_BYTES = 32L * 1024L * 1024L

/**
 * Reads an animated image without allowing a hostile or corrupt response to
 * grow a single in-memory byte array without bound.
 */
internal fun BufferedSource.readBoundedCompatAnimatedImageBytes(
    maxBytes: Long = COMPAT_ANIMATED_IMAGE_MAX_BYTES,
): ByteArray {
    require(maxBytes in 1L..Int.MAX_VALUE.toLong()) { "Invalid animated image byte limit" }
    // Through the shared bounded read (pieces joined once, its memory checked first); the loop of its own gathered the
    // image in a buffer and copied it out without that check.
    return inputStream().readBytesWithin(maxBytes, "Animated image")
}
