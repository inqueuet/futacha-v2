package com.valoser.futacha.shared.util

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertIs

/**
 * Every way an attachment is made safe holds whole-size copies: each asks first whether they fit, and refuses with the
 * memory message where they do not. The picked picture and the redraw did not ask, and a small heap ran out in them.
 */
class AttachmentHeadroomTest {
    private val before = HeapHeadroom.available

    @AfterTest fun restore() { HeapHeadroom.available = before }

    @Test fun everyStripOfABigFileAsksWhetherItsCopiesFit() = runBlocking {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(3 * 1024 * 1024)
        fun picture(handwriting: Boolean = false) = ImageData(png, "a.png", isHandwriting = handwriting)
        val video = ImageData(ByteArray(3 * 1024 * 1024), "a.mp4", isHandwriting = false)
        HeapHeadroom.available = { video.bytes.size.toLong() * 4 - 1 } // the smaller of the two does not fit
        val ways: Map<String, suspend () -> Result<*>> = mapOf(
            "location only" to { SanitizedAttachment.locationOnly(picture()) },
            "picked" to { SanitizedAttachment.picked(picture()) },
            "picked handwriting" to { SanitizedAttachment.picked(picture(handwriting = true)) },
            "picked video" to { SanitizedAttachment.picked(video) },
            "video" to { SanitizedAttachment.video(video) },
            "metadata dropped" to { SanitizedAttachment.metadataDropped(picture(), 8 * 1024 * 1024) },
            "compressed" to { compressCompatPostImage(picture(), 8 * 1024 * 1024) },
            "location checked" to { stripCompatLocationChecked(picture()) },
            "video checked" to { stripCompatVideoChecked(video) },
        )
        for ((way, strip) in ways) assertIs<NotEnoughMemoryException>(strip().exceptionOrNull(), way)
    }
}
