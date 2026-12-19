package com.valoser.futacha.shared.media.edit

import com.valoser.futacha.shared.media.analysis.Detection
import com.valoser.futacha.shared.media.video.model.MosaicBounds
import kotlin.test.*

/**
 * "Reviewed" goes only with the pixels of the image the person saw. The editor renders each edit on a worker; while edit B
 * renders (slowly, or fails) the screen still shows A, and the confirm used to mark the newest document, B, reviewed.
 */
class ImageEditReviewShownTest {
    private val candidate = Detection(MosaicBounds(.5f, .5f, .25f, .25f), "女性器候補", .8f)

    private fun analysed(): ImageEditHistory = ImageEditHistory().apply { change { it.withDetections(listOf(candidate)) } }

    @Test fun aMoveWhoseImageIsNotShownYetCannotBeConfirmed() {
        val history = analysed()
        val shownA = history.document.value.pixels
        // B moves the box; its render is slow or failed, so A stays on screen.
        history.change { doc -> doc.copy(regions = doc.regions.map { it.copy(bounds = it.bounds.copy(left = 0f)) }) }
        assertFalse(history.review(shownA))
        assertTrue(history.document.value.needsReview)
        assertFalse(history.canRedo)
        // Once B's image is on screen, B can be confirmed.
        assertTrue(history.review(history.document.value.pixels))
        assertFalse(history.document.value.needsReview)
    }

    @Test fun anEditCannotMarkItselfReviewed() {
        val history = analysed()
        history.change { it.copy(reviewed = true) }
        assertTrue(history.document.value.needsReview)
        history.preview { it.copy(reviewed = true) }; history.commit()
        assertTrue(history.document.value.needsReview)
    }

    @Test fun nothingAnalysedIsNotMarked() {
        val history = ImageEditHistory()
        assertFalse(history.review(history.document.value.pixels))
        assertFalse(history.document.value.reviewed)
    }

    @Test fun aReviewDropsAnUnfinishedGestureAndIsOneUndo() {
        val history = analysed()
        val shown = history.document.value.pixels
        history.preview { doc -> doc.copy(regions = doc.regions.map { it.copy(bounds = it.bounds.copy(left = 0f)) }) }
        assertTrue(history.review(shown))
        assertEquals(shown, history.document.value.pixels)
        history.undo()
        assertTrue(history.document.value.needsReview)
    }
}
