package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicReplyDraft
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A draft's picture that could not be read stays named in the form with nothing to send. The send is refused then:
 * before, it went as text only and the accepted post's clean-up deleted the draft with the picture's file.
 */
class ToshiakiNamedPictureNotHeldTest {
    private fun draft() = ToshiakiPostDraftState(ClassicReplyDraft(tabKey = "t", updatedAtEpochMillis = 0L))
    private val picture = com.valoser.futacha.shared.util.SanitizedAttachment.forTest(
        com.valoser.futacha.shared.util.ImageData(byteArrayOf(1, 2, 3), "a.jpg")
    )

    @Test fun aNamedPictureNotReadStopsTheSend() {
        val state = draft()
        state.attachmentLocator = "post-attachments/t/a.jpg"
        assertEquals(TOSHIAKI_DRAFT_ATTACHMENT_NOT_HELD_REFUSAL, state.whyNotSendable { null })
    }

    @Test fun aPictureHeldOrNoneSends() {
        val held = draft()
        held.attachmentLocator = "post-attachments/t/a.jpg"
        held.attachment = picture
        assertNull(held.whyNotSendable { null })
        assertNull(draft().whyNotSendable { null })
        assertEquals("other", draft().whyNotSendable { "other" })
    }
}
