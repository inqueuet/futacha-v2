package com.valoser.futacha.shared.ui.toshiaki
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.util.SanitizedAttachment

/** The draft being written: name, mail, subject, delete key, attachment, and the draft it started from. A new one for each post screen owner, like the `remember(ownerKey)` states it replaced. */
internal class ToshiakiPostDraftState(
    initialDraftInitial: ClassicReplyDraft,
) {
    val nameState = mutableStateOf("")
    var name by nameState
    val emailState = mutableStateOf("")
    var email by emailState
    val subjectState = mutableStateOf("")
    var subject by subjectState
    val deleteKeyState = mutableStateOf("")
    var deleteKey by deleteKeyState
    /** A refused edit of the masked delete key: told under the field, and the post is not sent until it is entered again. */
    val deleteKeyRefusedState = mutableStateOf(false)

    /** An edit of the masked delete key: taken within the limit, else refused whole and told ([deleteKeyRefusal]). */
    fun editDeleteKey(edited: String) {
        val answer = com.valoser.futacha.shared.ui.maskedEdit(deleteKey, edited, TOSHIAKI_POST_DELETE_KEY_MAX_LENGTH)
        deleteKey = answer.text
        deleteKeyRefusedState.value = answer.refused
    }

    /** What the delete key field shows: empty while its last edit is refused (see `MaskedInput.shown`). */
    val deleteKeyShown: String get() = com.valoser.futacha.shared.ui.maskedShown(deleteKey, deleteKeyRefusedState.value)

    /** What to show under the delete key while its last edit is refused; the post is not sent meanwhile. */
    val deleteKeyRefusal: String?
        get() = if (deleteKeyRefusedState.value) com.valoser.futacha.shared.ui.maskedInputRefusal(TOSHIAKI_POST_DELETE_KEY_MAX_LENGTH) else null

    /**
     * Why the post cannot be sent now: a refused delete key first (the field holds what was there before), then a picture
     * the form names but does not hold, then [other].
     *
     * A draft's picture that could not be read stays named in the form (its locator) with nothing to send. Sent as it was,
     * the post went as text only, and the accepted post's clean-up then deleted the draft with the picture's file.
     */
    fun whyNotSendable(other: () -> String?): String? = deleteKeyRefusal ?: namedPictureNotHeld ?: other()

    /** The refusal while the form names a picture it could not read ([attachmentLocator] without [attachment]). */
    val namedPictureNotHeld: String?
        get() = if (attachmentLocator != null && attachment == null) TOSHIAKI_DRAFT_ATTACHMENT_NOT_HELD_REFUSAL else null
    val attachmentState = mutableStateOf<SanitizedAttachment?>(null)
    var attachment by attachmentState
    val attachmentLocatorState = mutableStateOf<String?>(null)
    var attachmentLocator by attachmentLocatorState
    val initialDraftState = mutableStateOf(initialDraftInitial)
    var initialDraft by initialDraftState
    val initialAttachmentState = mutableStateOf<SanitizedAttachment?>(null)
    var initialAttachment by initialAttachmentState
    val initialAttachmentLocatorState = mutableStateOf<String?>(null)
    var initialAttachmentLocator by initialAttachmentLocatorState
    val draftLoadedState = mutableStateOf(false)
    var draftLoaded by draftLoadedState
    val draftLoadFailedState = mutableStateOf(false)
    var draftLoadFailed by draftLoadFailedState
}

/** Sending the post and the upload dialogs: progress, messages, pending compression and the ups upload. A new one for each post screen owner, like the `remember(ownerKey)` states it replaced. */
internal class ToshiakiPostSendState {
    val sendingState = mutableStateOf(false)
    var sending by sendingState
    val messageState = com.valoser.futacha.shared.ui.TimedShowState<String>()
    var message by messageState
    val postFailureMessageState = mutableStateOf<String?>(null)
    var postFailureMessage by postFailureMessageState
    val pendingCompressionState = mutableStateOf<SanitizedAttachment?>(null)
    var pendingCompression by pendingCompressionState
    val pendingVideoUpsState = mutableStateOf<Pair<SanitizedAttachment, String>?>(null)
    var pendingVideoUps by pendingVideoUpsState
    val attachmentPreviewOpenState = mutableStateOf(false)
    var attachmentPreviewOpen by attachmentPreviewOpenState
    val upsAttachmentState = mutableStateOf<SanitizedAttachment?>(null)
    var upsAttachment by upsAttachmentState
    val upsDialogOpenState = mutableStateOf(false)
    var upsDialogOpen by upsDialogOpenState
    val upsCommentState = mutableStateOf("")
    var upsComment by upsCommentState
    val upsDeleteKeyState = mutableStateOf("")
    var upsDeleteKey by upsDeleteKeyState
    val upsUploadInProgressState = mutableStateOf(false)
    var upsUploadInProgress by upsUploadInProgressState
    val openingHelpState = mutableStateOf(false)
    var openingHelp by openingHelpState
    val waitingForPreviousScreenState = mutableStateOf(false)
    var waitingForPreviousScreen by waitingForPreviousScreenState
}
