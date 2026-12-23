package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import com.valoser.futacha.shared.ui.board.catalog.buildCatalogCreateThreadBindings
import com.valoser.futacha.shared.ui.board.catalog.emptyCreateThreadDraft
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The futacha new-thread form closes as it sends and can be opened again while the post is on its way. What is written
 * meanwhile stays after the post went through; only a form that still shows what was sent is cleared, as a reply's is.
 * Each kind of edit made while sending is tried.
 */
class CreateThreadSentDraftTest {
    private val board = BoardSummary(id = "b", name = "Board", category = "cat", url = "https://may.2chan.net/b/futaba.php", description = "")
    private val sentDraft = CreateThreadDraft(name = "name", email = "sage", title = "title", comment = "comment", password = "key")
    private val sentImage = SanitizedAttachment.forTest(ImageData(byteArrayOf(1, 2, 3), "sample.jpg"))
    private val otherImage = SanitizedAttachment.forTest(ImageData(byteArrayOf(4, 5, 6, 7), "other.jpg"))

    /** An edit made while sending, and the form after the post went through ([after]: null keeps the edited form). */
    private class Edit(
        val name: String,
        val after: CreateThreadDraft?,
        val apply: (CreateThreadDraft, SanitizedAttachment?) -> Pair<CreateThreadDraft, SanitizedAttachment?>,
    )

    private val edits = listOf(
        Edit("nothing", emptyCreateThreadDraft()) { d, i -> d to i },
        // The post is cleared; a name, a mail or a delete key changed while sending keeps its new value.
        Edit("the name only", emptyCreateThreadDraft().copy(name = "another")) { d, i -> d.copy(name = "another") to i },
        Edit("the mail only", emptyCreateThreadDraft().copy(email = "")) { d, i -> d.copy(email = "") to i },
        Edit("the mail changed", emptyCreateThreadDraft().copy(email = "age")) { d, i -> d.copy(email = "age") to i },
        Edit("the delete key only", emptyCreateThreadDraft().copy(password = "new key")) { d, i -> d.copy(password = "new key") to i },
        Edit("the title", null) { d, i -> d.copy(title = "title 2") to i },
        Edit("the body", null) { d, i -> d.copy(comment = "comment and more") to i },
        Edit("the body emptied", null) { d, i -> d.copy(comment = "") to i },
        Edit("another picture", null) { d, _ -> d to otherImage },
        Edit("a picture of the same name and size", null) { d, _ -> d to sameNameAndSize },
        Edit("the picture taken off", null) { d, _ -> d to null },
    )
    private val sameNameAndSize = SanitizedAttachment.forTest(ImageData(byteArrayOf(9, 9, 9), "sample.jpg"))

    @Test fun whatIsWrittenWhileSendingStaysAfterThePostWentThrough() = runBlocking {
        for (edit in edits) {
            var draft = sentDraft
            var image: SanitizedAttachment? = sentImage
            val posting = CompletableDeferred<Unit>()
            var submitting = false
            var attempt: FutachaSendAttempt? = null
            val bindings = buildCatalogCreateThreadBindings(
                sendRecord = com.valoser.futacha.shared.ui.board.FutachaSendRecord(),
                coroutineScope = this,
                lastingWork = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(this),
                activeRepository = FakeBoardRepository(onAccess = { posting.await() }),
                stateStore = null,
                currentBoard = { board },
                currentDraft = { draft },
                currentImage = { image },
                currentIsSubmitting = { submitting },
                setIsSubmitting = { submitting = it },
                setSendAttempt = { attempt = it },
                setCreateThreadDraft = { draft = it },
                setCreateThreadImage = { image = it },
                setShowCreateThreadDialog = {},
                updateLastUsedDeleteKey = {},
                showSnackbar = {},
                performRefresh = {},
            )
            bindings.submitCreateThread()
            repeat(3) { yield() }
            // In flight: the attempt holds what was sent, so the draft store tells an edit from the sent text.
            val sentFields = FutachaDraftFields(sentDraft.name, sentDraft.email, sentDraft.title, sentDraft.comment, sentImage?.image)
            assertTrue(attempt!!.isStillShownBy(sentFields), edit.name)
            val (edited, editedImage) = edit.apply(draft, image)
            draft = edited
            image = editedImage
            posting.complete(Unit)
            repeat(5) { yield() }
            assertNull(attempt, "${edit.name}: no send in flight once it ended")
            val after = edit.after
            if (after == null) {
                assertEquals(edited, draft, edit.name)
                assertEquals(editedImage, image, edit.name)
            } else {
                assertEquals(after, draft, edit.name)
                assertNull(image, edit.name)
            }
        }
    }
}
