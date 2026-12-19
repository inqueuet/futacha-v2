package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The image and video editors mark a review done only with what was drawn on the image on screen: the image editor
 * through `ImageEditHistory.review` (with the pixels of the shown image) and the video editor through
 * `MosaicDocument.reviewConfirmed` (with the regions drawn on the shown frame). Before, the confirm button marked the
 * newest edit while an older render was still on screen, so the person confirmed a picture they had not seen.
 *
 * A review set any other way (`reviewed = true`, `confirmed = true` on a review) fails here.
 */
class EditorReviewArchitectureTest {
    @Test fun aReviewIsMarkedOnlyWithWhatWasShown() {
        val breaking = ProductionCode.files.filter { it.name in EDITOR_FILES || it.text.contains("ImageEditDocument") ||
            it.text.contains("MosaicReview") }.flatMap { file ->
            breaches(file.text).filterNot { (file.name to it) in ALLOWED }.map { "${file.nameWithExtension}: $it" }
        }
        assertEquals("a review marked outside the functions that check what was shown", emptyList<String>(), breaking)
    }

    /** Both allowed places are still there: a moved one would leave the check passing with nothing to compare against. */
    @Test fun theAllowedPlacesAreStillThere() {
        val stale = ALLOWED.filter { (name, line) -> ProductionCode.files.none { it.name == name && line in breaches(it.text) } }
        assertEquals(emptyList<Pair<String, String>>(), stale)
    }

    @Test fun theCheckFindsTheEarlierForms() {
        val earlier = """
            onClick = { history.change { it.copy(reviewed = true) } }
            onConfirm = { commit(document.copy(review = document.review?.copy(confirmed = true))) }
        """
        assertEquals(2, breaches(earlier).size)
        val now = """
            onClick = { preview?.let { history.review(it.of) } }
            onConfirm = { preview?.of?.let { shown -> document.reviewConfirmed(shown.regions)?.let { confirmed -> commit(confirmed) } } }
            val confirmed = review.confirmed
        """
        assertEquals(emptyList<String>(), breaches(now))
    }

    private fun breaches(code: String): List<String> =
        code.lines().map { it.substringBefore("//") }.filter { MARK.containsMatchIn(it) }.map { it.trim() }

    private companion object {
        val MARK = Regex("""\b(reviewed|confirmed)\s*=\s*true\b""")
        val EDITOR_FILES = setOf("ImageEditorDialog", "VideoEditorDialog", "VideoAnalysisControls")
        val ALLOWED = setOf(
            "ImageEditDocument" to "current.value = now.copy(reviewed = true)",
            "MosaicDocument" to "return copy(review = current.copy(confirmed = true))",
        )
    }
}
