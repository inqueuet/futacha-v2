package com.valoser.futacha.shared.media.video

import com.valoser.futacha.shared.media.video.model.MosaicDocument
import com.valoser.futacha.shared.media.video.model.MosaicMask
import com.valoser.futacha.shared.media.video.model.MosaicMaskEdit
import com.valoser.futacha.shared.media.video.model.MosaicMaskKeyframe
import com.valoser.futacha.shared.media.video.model.MosaicRegion
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A mask edit at a frame with no record adds one, a reset to the whole box too. With the limit reached (one region
 * holding all of it, or two sharing it) the models' checks threw, and nothing above caught it. Every edit now checks the
 * region's and the document's counts first and answers [MosaicMaskEdit.Full], the document left as it was; a frame
 * already recorded is replaced without a new record.
 */
class MosaicMaskLimitTest {
    private val step = 1_000L
    private val contour = MosaicMask.from { x, y -> x < 64 && y < 64 }

    /** A region recording [count] frames, every [step] from [from], each with a contour. */
    private fun region(id: String, count: Int, from: Long = 0) = MosaicRegion(
        id = id, endUs = from + (count + 10) * step,
        masks = List(count) { MosaicMaskKeyframe(from + it * step, contour) },
    )

    private fun splits(total: Int) = listOf(
        "one region" to MosaicDocument(listOf(region("a", total))),
        "two regions" to MosaicDocument(listOf(region("a", total / 2), region("b", total - total / 2, from = 0))),
    )

    private fun paint(document: MosaicDocument, at: Long, erase: Boolean) =
        document.paintRegionMask("a", at, 100, 100, .1f, .1f, .2f, .2f, .05f, erase)

    @Test fun belowTheLimitANewFrameIsRecorded() {
        for ((name, document) in splits(MosaicMask.MAX_SAMPLES - 1)) {
            val newFrame = document.regions.first().masks.last().timeUs + step / 2
            for (erase in listOf(false, true)) {
                val edit = paint(document, newFrame, erase)
                assertTrue(edit is MosaicMaskEdit.Done, "$name erase=$erase")
                assertEquals(MosaicMask.MAX_SAMPLES, edit.document.regions.sumOf { it.masks.size }, name)
            }
            val reset = document.resetRegionMask("a", newFrame)
            assertTrue(reset is MosaicMaskEdit.Done, "$name: a reset of a frame carrying a contour")
            assertEquals(MosaicMask.MAX_SAMPLES, reset.document.regions.sumOf { it.masks.size }, name)
        }
    }

    @Test fun atTheLimitANewFrameIsRefusedAndTheDocumentStays() {
        for ((name, document) in splits(MosaicMask.MAX_SAMPLES)) {
            val newFrame = document.regions.first().masks.last().timeUs + step / 2
            for (erase in listOf(false, true)) {
                val edit = paint(document, newFrame, erase)
                assertTrue(edit is MosaicMaskEdit.Full, "$name erase=$erase")
                assertSame(document, edit.document, "$name: the document before")
            }
            val reset = document.resetRegionMask("a", newFrame)
            assertTrue(reset is MosaicMaskEdit.Full, "$name: a reset that needs a record")
            assertSame(document, reset.document)
        }
    }

    @Test fun atTheLimitARecordedFrameIsStillReplaced() {
        for ((name, document) in splits(MosaicMask.MAX_SAMPLES)) {
            val recorded = document.regions.first().masks.first().timeUs
            for (erase in listOf(false, true)) {
                val edit = paint(document, recorded, erase)
                assertTrue(edit is MosaicMaskEdit.Done, "$name erase=$erase")
                assertEquals(MosaicMask.MAX_SAMPLES, edit.document.regions.sumOf { it.masks.size })
            }
            val reset = document.resetRegionMask("a", recorded)
            assertTrue(reset is MosaicMaskEdit.Done, name)
            assertEquals(null, reset.document.regions.first().maskAt(recorded))
        }
    }

    /** A frame already showing the whole box needs no record: a reset there changes nothing, at the limit too. */
    @Test fun aResetOfAFrameWithoutAContourAddsNothing() {
        val document = MosaicDocument(listOf(MosaicRegion(id = "a", endUs = 10_000)))
        val reset = document.resetRegionMask("a", 5_000)
        assertTrue(reset is MosaicMaskEdit.Done)
        assertSame(document, reset.document)
    }

    /** Masks are recorded only through the document's checked edits: the region's unchecked step is the model's own. */
    @Test fun nothingOutsideTheModelRecordsAMaskWithoutTheCheck() {
        val found = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.name != "MosaicDocument.kt" && Regex("""\.withMask\s*\(""").containsMatchIn(it.readText()) }
            .map { it.name }.toList()
        assertEquals(emptyList(), found)
    }

    /** Both editors export (or confirm) only what is on screen: drawn from the current edits, and drawn. */
    @Test fun bothEditorsExportOnlyWhatIsShown() {
        for (name in listOf("ImageEditorDialog.kt", "VideoEditorDialog.kt")) {
            val text = File("src/main/kotlin/ui/media/$name").readText()
            assertTrue(Regex("""val shownIsCurrent = .*isOf\(""").containsMatchIn(text), "$name: what is shown is compared")
        }
        val video = File("src/main/kotlin/ui/media/VideoEditorDialog.kt").readText()
        val export = video.substring(video.indexOf("if (output == null) TextButton(enabled ="), video.indexOf("video-editor-export"))
        assertTrue("shownIsCurrent" in export && "!previewFailed" in video.substringAfter("val shownIsCurrent ="), export)
    }
}
