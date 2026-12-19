package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.ui.board.catalog.createThreadSentContent
import com.valoser.futacha.shared.ui.board.thread.ThreadReplyDraft
import com.valoser.futacha.shared.ui.board.thread.sentContent
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A form is cleared after its post went through only while it still shows the post that was sent, and a name, mail or
 * delete key only while it is still what was sent. Before, a picture was the same when its name and size were, the
 * picture not taken yet was not looked at, and a name, mail or delete key changed while the post was on its way was
 * cleared with the rest.
 */
class SentPostContentTest {
    private val picture = ImageData(byteArrayOf(1, 2, 3, 4), "a.jpg")
    private val sameNameAndSize = ImageData(byteArrayOf(9, 9, 9, 9), "a.jpg")
    private val sent = ThreadReplyDraft("名前", "sage", "題", "本文", "key", SanitizedAttachment.forTest(picture), null)

    /** Each part of the post changed on its own, and the pictures by content. */
    private val changes: List<Pair<String, ThreadReplyDraft>> = listOf(
        "subject" to sent.copy(subject = "別"),
        "comment" to sent.copy(comment = "本文。"),
        "a picture of the same name and size" to sent.copy(imageData = SanitizedAttachment.forTest(sameNameAndSize)),
        "no picture" to sent.copy(imageData = null),
        "a picture not taken yet" to sent.copy(pendingInput = picture),
    )

    @Test
    fun aReplyIsStillShownOnlyWhenThePostIsTheSameAndEachOtherFieldIsTold() {
        val copyOfPicture = ImageData(picture.bytes.copyOf(), "a.jpg")
        assertTrue(sent.sentContent().isStillShownBy(sent.copy(imageData = SanitizedAttachment.forTest(copyOfPicture)).sentContent()),
            "the same picture read again is the same")
        changes.forEach { (what, changed) ->
            assertFalse(sent.sentContent().isStillShownBy(changed.sentContent()), "a change of the $what alone")
        }
        val renamed = sent.copy(name = "別", email = "", password = "other").sentContent()
        assertTrue(sent.sentContent().isStillShownBy(renamed))
        assertEquals(StillSentFields(name = false, email = false, password = false), sent.sentContent().stillSent(renamed))
        assertEquals(StillSentFields(name = true, email = true, password = true), sent.sentContent().stillSent(sent.sentContent()))
    }

    @Test
    fun aNewThreadIsStillShownOnlyWhenThePostIsTheSame() {
        val draft = CreateThreadDraft("名前", "sage", "題", "本文", "key")
        val image = SanitizedAttachment.forTest(picture)
        val sentThread = createThreadSentContent(draft, image, null)
        assertTrue(sentThread.isStillShownBy(createThreadSentContent(draft.copy(name = "x", email = "x", password = "x"), image, null)))
        listOf(
            createThreadSentContent(draft.copy(title = "x"), image, null),
            createThreadSentContent(draft.copy(comment = "x"), image, null),
            createThreadSentContent(draft, SanitizedAttachment.forTest(sameNameAndSize), null),
            createThreadSentContent(draft, image, picture),
        ).forEach { assertFalse(sentThread.isStillShownBy(it)) }
    }

    @Test
    fun aSendInFlightKeepsADraftWhoseNameOrMailChanged() {
        val attempt = FutachaSendAttempt(FutachaDraftFields("名前", "sage", "題", "本文", picture))
        assertTrue(attempt.isStillShownBy(FutachaDraftFields("名前", "sage", "題", "本文", ImageData(picture.bytes.copyOf(), "a.jpg"))))
        assertFalse(attempt.isStillShownBy(FutachaDraftFields("別", "sage", "題", "本文", picture)))
        assertFalse(attempt.isStillShownBy(FutachaDraftFields("名前", "", "題", "本文", picture)))
        assertFalse(attempt.isStillShownBy(FutachaDraftFields("名前", "sage", "題", "本文", sameNameAndSize)))
    }
}
