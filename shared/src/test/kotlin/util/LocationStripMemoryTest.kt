package com.valoser.futacha.shared.util

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A big picture or video whose location strip would not fit in the memory left is refused with a message before its
 * copies are made, instead of running the app out of memory; one that fits is stripped as before.
 */
class LocationStripMemoryTest {
    private val realHeadroom = HeapHeadroom.available

    @AfterTest fun restore() {
        HeapHeadroom.available = realHeadroom
    }

    private val big = ImageData(ByteArray(12 * 1024 * 1024), "big.mp4")

    @Test
    fun aStripThatWouldNotFitIsRefusedWithAMessage() = runBlocking {
        HeapHeadroom.available = { 20L * 1024 * 1024 }
        for (result in listOf(
            stripCompatLocationChecked(big),
            stripCompatVideoChecked(big),
            SanitizedAttachment.locationOnly(big),
            SanitizedAttachment.video(big),
        )) {
            assertIs<NotEnoughMemoryException>(result.exceptionOrNull())
        }
    }

    @Test
    fun aStripThatFitsIsMadeAsBefore() = runBlocking {
        HeapHeadroom.available = { Long.MAX_VALUE }
        assertTrue(stripCompatVideoChecked(big).isSuccess)
        assertTrue(SanitizedAttachment.video(big).isSuccess)
    }
}
