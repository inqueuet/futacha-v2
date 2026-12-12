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
    val messageState = mutableStateOf<String?>(null)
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
