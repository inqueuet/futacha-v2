package com.valoser.futacha.shared.ui.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * An edit that draws on or confirms a frame waits until that frame is the one on screen, and stays off after a failed
 * preview until a retry shows it. Before, a new time drew its masks over the previous frame while the new one was
 * decoded, and an editor whose preview failed took edits on an empty screen.
 */
class VideoFrameEditableTest {
    @Test fun anEditWaitsForTheFrameItIsMadeOn() {
        // Shown at 0, moved to 40: the frame of 40 is being decoded.
        assertTrue(videoFrameEditable(editable = true, shownAtUs = 0L, timeUs = 0L, previewFailed = false))
        assertFalse(videoFrameEditable(editable = true, shownAtUs = 0L, timeUs = 40L, previewFailed = false))
        assertTrue(videoFrameEditable(editable = true, shownAtUs = 40L, timeUs = 40L, previewFailed = false))
        // Nothing shown yet, a failed preview, an editor busy with something else.
        assertFalse(videoFrameEditable(editable = true, shownAtUs = null, timeUs = 0L, previewFailed = false))
        assertFalse(videoFrameEditable(editable = true, shownAtUs = 40L, timeUs = 40L, previewFailed = true))
        assertFalse(videoFrameEditable(editable = false, shownAtUs = 40L, timeUs = 40L, previewFailed = false))
    }

    /** Every frame edit of the screen is given the frame's answer, the moves between frames the editor's. */
    @Test fun theScreensFrameEditsAskTheFrame() {
        val screen = java.io.File("src/main/kotlin/ui/media/VideoEditorDialog.kt").readText()
        for (call in listOf("VideoEditCanvas(video, preview?.image, document, selectedId, time, frameEditable,",
            "VideoRegionControls(region, time, video, frameEditable,", "VideoContourControls(region, time, frameEditable,",
            // The confirm also needs the frame on screen drawn with the masks as they are now.
            "VideoReviewControls(document, video, selectedId, time, editable, reviewConfirmable,",
            "val reviewConfirmable = frameEditable && preview?.isOf(VideoFrameDrawn(time, document.regions)) == true",
            "TextButton(enabled = frameEditable && document.regions.size < MosaicDocument.MAX_REGIONS")) {
            assertEquals(1, screen.split(call).size - 1, call)
        }
    }
}
