package com.valoser.futacha.shared.ui.board

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals

class AttachmentZoomTest {
    private val box = IntSize(400, 800)

    @Test
    fun thePreviewZoomsUpToFiveTimesTheFittedPictureAndATapClosesOnlyUnzoomed() {
        // Telephoto zooms the preview (owner 2026-12-09); the limit counts against the picture's own pixels.
        assertEquals(ATTACHMENT_PREVIEW_MAX_SCALE * 0.5f, attachmentPreviewMaxZoomFactor(Size(800f, 400f), Size(400f, 200f)))
        assertEquals(ATTACHMENT_PREVIEW_MAX_SCALE, attachmentPreviewMaxZoomFactor(Size.Unspecified, Size(400f, 200f)))
        assertEquals(false, attachmentPreviewIsZoomed(null))
        assertEquals(false, attachmentPreviewIsZoomed(0f))
        assertEquals(true, attachmentPreviewIsZoomed(0.3f))
    }

    @Test
    fun theScaleStaysBetweenOneAndTheMaximumAndThePictureCannotBeMovedOff() {
        val big = AttachmentZoom().transformed(Offset(200f, 400f), Offset.Zero, 100f, box)
        assertEquals(ATTACHMENT_PREVIEW_MAX_SCALE, big.scale)
        val dragged = big.transformed(Offset(200f, 400f), Offset(99999f, -99999f), 1f, box)
        assertEquals(Offset(400f * 4f / 2f, -800f * 4f / 2f), dragged.offset)
        assertEquals(AttachmentZoom(), big.transformed(Offset(200f, 400f), Offset.Zero, 0.01f, box))
    }
}

class CompatVideoZoomStepsTest {
    @Test
    fun theZoomButtonStepsOneTwoThreeAndBack() {
        val box = IntSize(300, 600)
        val two = com.valoser.futacha.shared.ui.toshiaki.toshiakiNextVideoZoom(AttachmentZoom(), box)
        assertEquals(2f, two.scale)
        assertEquals("2倍", com.valoser.futacha.shared.ui.toshiaki.toshiakiVideoZoomLabel(two))
        val three = com.valoser.futacha.shared.ui.toshiaki.toshiakiNextVideoZoom(two, box)
        assertEquals(3f, three.scale)
        assertEquals(AttachmentZoom(), com.valoser.futacha.shared.ui.toshiaki.toshiakiNextVideoZoom(three, box))
    }
}
