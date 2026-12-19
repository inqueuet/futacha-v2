package com.valoser.futacha.shared.media.video

import com.valoser.futacha.shared.media.video.model.MosaicDocument
import com.valoser.futacha.shared.ui.board.VideoStart
import com.valoser.futacha.shared.ui.board.videoStartOf
import com.valoser.futacha.shared.ui.media.VideoOutputCheck
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An edit preview stops on the frame the player last showed; a player rebuilt after a decoder failure starts where the
 * one it replaces was and plays only when that one did and the screen is shown; an exported video that cannot be played
 * here is told apart from a failed save, and can still be saved.
 */
class VideoPreviewStopTest {
    private val info = VideoEditInfo(100, 100, buildVideoFrameIndex((0L until 10L).map { it * 33_000L }, 330_000L), false, false, 0)

    @Test fun stoppingKeepsTheFrameThePlayerReportsAsItPauses() {
        val told = mutableListOf<Long>()
        val preview = VideoEditPlayback(info, MosaicDocument(), startUs = 0, onPosition = { told += it }, onEnded = {})
        var playerAt = 66_000L
        preview.pausePlayer = { playerAt = 165_000L; preview.position(playerAt) }
        preview.position(playerAt)
        // The player went on between two polls: it tells its last frame only as it pauses.
        assertEquals(165_000L, preview.stop())
        assertFalse(preview.isActive)
        preview.position(264_000L)
        assertEquals(listOf(66_000L, 165_000L), told, "nothing is told once the preview stopped")
    }

    @Test fun stoppingBeforeAnyReportKeepsTheStart() {
        val preview = VideoEditPlayback(info, MosaicDocument(), startUs = 99_000L, onPosition = {}, onEnded = {})
        assertEquals(99_000L, preview.stop())
    }

    /** Every case of a (re)built player: editing or not, no retry or a retry that was paused or playing, shown or not. */
    @Test fun aRebuiltPlayerStartsWhereTheOneItReplacesWas() {
        var cases = 0
        for (editingStartMs in listOf<Long?>(null, 0L, 2_000L)) for (retry in listOf<Pair<Long, Boolean>?>(null, 0L to false, 5_000L to false, 5_000L to true))
            for (autoPlay in listOf(false, true)) for (shown in listOf(false, true)) {
                val start = videoStartOf(editingStartMs, retry?.first, retry?.second, autoPlay, shown)
                val label = "editing=$editingStartMs retry=$retry autoPlay=$autoPlay shown=$shown"
                val expectedSeek = retry?.first ?: editingStartMs
                val wished = retry?.second ?: (editingStartMs != null || autoPlay)
                assertEquals(VideoStart(expectedSeek, wished && shown), start, label)
                cases++
            }
        assertEquals(48, cases)
        // The cases the earlier code got wrong: an edit preview's retry went back to where the preview began and played.
        assertEquals(VideoStart(5_000L, false), videoStartOf(2_000L, 5_000L, false, autoPlay = false, screenShown = true))
        assertEquals(VideoStart(5_000L, false), videoStartOf(2_000L, 5_000L, true, autoPlay = true, screenShown = false))
    }

    @Test fun anUnplayableExportIsToldApartAndANewOneIsCheckedAgain() {
        val check = VideoOutputCheck()
        assertNull(check.unplayable)
        check.failedToPlay()
        assertTrue(check.unplayable.orEmpty().contains("保存はできます"), check.unplayable.orEmpty())
        check.newOutput()
        assertNull(check.unplayable, "a new export is checked again")
    }
}
