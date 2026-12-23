package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A post that failed after its screen went gives its picture back once, to its own target, within bounds. */
class FutaberFailedPicturesTest {
    private fun picture(name: String, bytes: Int = 1) = SanitizedAttachment.forTest(ImageData(ByteArray(bytes), name))

    @Test fun theNewestPictureOfATargetComesBackOnceToThatTarget() {
        val held = FutaberFailedPictures()
        held.failed("a", picture("first"))
        held.failed("a", picture("second"))
        assertNull(held.take("b"))
        assertEquals("second", held.take("a")?.fileName)
        assertNull(held.take("a"))
    }

    @Test fun theOldestGoFirstAndTheNewestAlwaysStays() {
        val held = FutaberFailedPictures(maxCount = 2, maxBytes = 10)
        for (key in listOf("a", "b", "c")) held.failed(key, picture(key, 2))
        assertNull(held.take("a"))
        held.failed("large", picture("large", 50))
        assertNull(held.take("b"))
        assertNull(held.take("c"))
        assertEquals("large", held.take("large")?.fileName)
    }
}
