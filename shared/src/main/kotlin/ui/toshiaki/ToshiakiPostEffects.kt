@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlin.time.Clock
import com.valoser.futacha.shared.state.classicstore.restoreCompatDraftAttachment
import androidx.compose.ui.platform.SoftwareKeyboardController
@Composable
internal fun ToshiakiPostWorkRestoreEffect(
    postDraft: ToshiakiPostDraftState,
    board: ClassicBoard,
    editedDraftFields: MutableSet<ToshiakiPostDraftField>,
    fileSystem: FileSystem?,
    focusRequester: FocusRequester,
    isBuild: Boolean,
    keyboard: SoftwareKeyboardController?,
    postSending: ToshiakiPostSendState,
    ownerKey: String,
    replaceCommentFn: (String, TextRange, Boolean) -> Unit,
    store: ClassicStore,
    storedDeleteKey: String,
    tab: ClassicTab,
    comment: String,
) {
    var attachment by postDraft.attachmentState
    var attachmentLocator by postDraft.attachmentLocatorState
    var deleteKey by postDraft.deleteKeyState
    var draftLoadFailed by postDraft.draftLoadFailedState
    var draftLoaded by postDraft.draftLoadedState
    var email by postDraft.emailState
    var initialAttachment by postDraft.initialAttachmentState
    var initialAttachmentLocator by postDraft.initialAttachmentLocatorState
    var initialDraft by postDraft.initialDraftState
    var message by postSending.messageState
    var name by postDraft.nameState
    var subject by postDraft.subjectState
    var waitingForPreviousScreen by postSending.waitingForPreviousScreenState
    // Called after the draft's read: the newest composition's step.
    val latestReplaceCommentFn by rememberUpdatedState(replaceCommentFn)
    val latestComment by rememberUpdatedState(comment)
    fun replaceComment(text: String, selection: TextRange = TextRange(text.length), restoringDraft: Boolean = false) = latestReplaceCommentFn(text, selection, restoringDraft)
    LaunchedEffect(ownerKey) {
        try {
            ToshiakiPostWork.previous(ownerKey)?.let { previous ->
                waitingForPreviousScreen = true
                try { previous.join() } finally { waitingForPreviousScreen = false }
            }
            val draft = if (isBuild) {
                store.loadBuildDraft(board.key)?.let { build ->
                    ClassicReplyDraft(
                        tabKey = ownerKey,
                        name = build.name,
                        email = build.email,
                        subject = build.subject,
                        comment = build.comment,
                        attachmentUri = build.attachmentUri,
                        attachmentIsHandwriting = build.attachmentIsHandwriting,
                        deleteKey = build.deleteKey,
                        updatedAtEpochMillis = build.updatedAtEpochMillis
                    )
                }
            } else {
                store.loadDraft(tab.key)
            } ?: ClassicReplyDraft(tabKey = ownerKey, updatedAtEpochMillis = Clock.System.now().toEpochMilliseconds())
            val restoredAttachment = draft.attachmentUri?.let { locator ->
                fileSystem?.let { restoreCompatDraftAttachment(it, locator, draft.attachmentIsHandwriting) }
            }
            // A picture that cannot be read now (a read that failed for a moment, a step that could not run) stays in the
            // draft: the form names it, so the draft saved 300 ms later keeps it and the next opening tries again. Before,
            // the draft was saved without it and it could not come back.
            val effectiveDraft = draft
            val draftWithStoredDeleteKey = effectiveDraft.copy(
                deleteKey = effectiveDraft.deleteKey.ifBlank { storedDeleteKey }
            )
            initialDraft = draftWithStoredDeleteKey
            if (ToshiakiPostDraftField.NAME !in editedDraftFields) name = draft.name
            if (ToshiakiPostDraftField.EMAIL !in editedDraftFields) email = draft.email
            if (ToshiakiPostDraftField.SUBJECT !in editedDraftFields) subject = draft.subject
            if (ToshiakiPostDraftField.COMMENT !in editedDraftFields) {
                replaceComment(draft.comment, TextRange(draft.comment.length), restoringDraft = true)
            } else {
                // Typed while the draft was still read (it waits for an earlier screen's work): put after the stored
                // body, as after a failed read; the save that follows would else replace it.
                val joined = joinTypedAfterStored(draft.comment, latestComment)
                if (joined != latestComment) replaceComment(joined, TextRange(joined.length), restoringDraft = true)
            }
            // Quick replies are inserted before opening this form. Put the caret
            // after the generated quote, matching the legacy app's reply flow.
            if (ToshiakiPostDraftField.DELETE_KEY !in editedDraftFields) deleteKey = draftWithStoredDeleteKey.deleteKey
            if (ToshiakiPostDraftField.ATTACHMENT !in editedDraftFields) {
                attachment = restoredAttachment
                attachmentLocator = effectiveDraft.attachmentUri
            }
            initialAttachment = restoredAttachment
            initialAttachmentLocator = effectiveDraft.attachmentUri
            if (draft.attachmentUri != null && restoredAttachment == null) {
                message = TOSHIAKI_DRAFT_ATTACHMENT_UNREAD_NOTICE
            }
            draftLoaded = true
            // Wait until the form is attached before requesting focus. This matches
            // the reference reply screen, which opens directly on the comment field
            // with the IME already visible.
            delay(150)
            focusRequester.requestFocus()
            // On Android the first IME request can race the navigation transition.
            // Request it once more after the focused EditText has reached a frame;
            // the reference app opens the keyboard immediately on entering this form.
            delay(200)
            keyboard?.show()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Logger.e("CompatPost", "下書きを読み込めませんでした", failure)
            message = "下書きを読み込めませんでした"
            draftLoadFailed = true
        }
    }
}
