package com.valoser.futacha.shared.media.video

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** An export is given up on only when it stops moving, never for taking long. */
class VideoExportStallWatchTest {
    @Test
    fun onlyAnExportThatStopsMovingIsGivenUpOn() {
        var clock = 0L
        val watch = VideoExportStallWatch(limitMillis = 1_000, now = { clock })
        // Slow but moving: an hour, one percent at a time.
        for (percent in 0..60) {
            clock += 900
            assertFalse(watch.stalled(percent, 0))
        }
        // Stopped: not yet at the limit, then past it.
        clock += 1_000
        assertFalse(watch.stalled(60, 0))
        clock += 1
        assertTrue(watch.stalled(60, 0))
    }

    @Test
    fun anEncoderThatDoesNotTellItsProgressMovesByWriting() {
        var clock = 0L
        val watch = VideoExportStallWatch(limitMillis = 1_000, now = { clock })
        // Never a percent, but the file grows: a long healthy export.
        for (step in 1..100) {
            clock += 900
            assertFalse(watch.stalled(null, step * 1_000L))
        }
        // The file stops growing.
        clock += 1_001
        assertTrue(watch.stalled(null, 100_000L))
    }

    @Test
    fun aProgressThatComesAndGoesIsNotMovement() {
        var clock = 0L
        val watch = VideoExportStallWatch(limitMillis = 1_000, now = { clock })
        assertFalse(watch.stalled(10, 500))
        // 10, unknown, 10, a fall back to 9: none of it is new.
        for (seen in listOf<Int?>(null, 10, null, 9, 10)) {
            clock += 300
            watch.stalled(seen, 500)
        }
        clock += 1
        assertTrue(watch.stalled(null, 500))
    }
}
