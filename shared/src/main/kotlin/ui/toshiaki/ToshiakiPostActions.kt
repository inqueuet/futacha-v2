@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.classicOwnPostMarkerSave
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.Job
import com.valoser.futacha.shared.state.classicstore.deleteCompatPostAttachment
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.PostingInFlight
import com.valoser.futacha.shared.ui.picker.ClipboardImagePasteState
import kotlinx.coroutines.CoroutineScope
internal fun sendToshiakiPost(
    postDraft: ToshiakiPostDraftState,
    attachmentWork: ToshiakiAttachmentWork,
    board: ClassicBoard,
    clipboardPaste: ClipboardImagePasteState,
    comment: String,
    fileSystem: FileSystem?,
    isBuild: Boolean,
    lastingScope: com.valoser.futacha.shared.ui.LastingWork,
    leave: () -> Unit,
    postSending: ToshiakiPostSendState,
    onBuildCreated: (String?) -> Unit,
    onLastingNotice: ((String) -> Unit)?,
    onPostSent: () -> Unit,
    postSend: Array<Job?>,
    postValidationError: () -> String?,
    postingInFlight: PostingInFlight?,
    preferences: Map<String, String>,
    repository: BoardRepository?,
    scope: CoroutineScope,
    screenPresent: BooleanArray,
    stateStore: AppStateStore?,
    store: ClassicStore,
    tab: ClassicTab,
) {
    var attachment by postDraft.attachmentState
    var attachmentLocator by postDraft.attachmentLocatorState
    var deleteKey by postDraft.deleteKeyState
    var draftLoadFailed by postDraft.draftLoadFailedState
    var draftLoaded by postDraft.draftLoadedState
    var email by postDraft.emailState
    var message by postSending.messageState
    var name by postDraft.nameState
    var postFailureMessage by postSending.postFailureMessageState
    var sending by postSending.sendingState
    var subject by postDraft.subjectState
    var waitingForPreviousScreen by postSending.waitingForPreviousScreenState

    // A refused edit of the masked delete key comes first: the key in the field is not the one the person typed.
    val validationError = postDraft.whyNotSendable(postValidationError)
    if (validationError != null) {
        message = validationError
    } else if (waitingForPreviousScreen) {
        message = "前の書き込みの送信が終わるまでお待ちください"
    } else if (!sending && (attachmentWork.busy || clipboardPaste.busy)) {
        // A send pressed while a picture is still read or prepared would go with the one before, or none.
        message = com.valoser.futacha.shared.ui.picker.POST_FORM_STILL_WORKING
    } else if (!sending) {
        // Claim the guard before the coroutine is dispatched, so a second
        // tap in the same frame cannot send the post twice (E-13).
        sending = true
        // F-1/F-5: the あいもげ 2nd and 3rd pictures go with this post as the form shows them now (a pick still
        // preparing them is waited for).
        val aimogeExtras = com.valoser.futacha.shared.repo.aimoge.AimogePendingExtras.captureForPost(board.originalUrl, attachment)
        // What goes: the draft is cleared after the send unless it was written since.
        val sent = com.valoser.futacha.shared.ui.picker.SentText(subject, comment, kotlin.time.Clock.System.now().toEpochMilliseconds())
        postSend[0] = lastingScope.asScope.launchCompatScreenAction("CompatPost", { failure ->
            message = failure.toCompatUserMessage("操作に失敗しました")
        }) {
            // After a created thread the guard is kept until the screen is left, so a second
            // tap cannot create the same thread again while the new tab is being opened.
            var keepSendingGuard = false
            // Counted for the whole send, also once the screen has gone (L157): links and notifications wait.
            postingInFlight?.begin()
            try {
                val currentLocator = attachmentLocator
                if (currentLocator != null && fileSystem != null && !fileSystem.exists(currentLocator)) {
                    message = "添付ファイルが見つかりません"
                    attachment = null
                    attachmentLocator = null
                    sending = false
                    return@launchCompatScreenAction
                }
                runSuspendCatchingPreservingCancellation {
                    // Recorded while it goes: a form opened after the app ended says what may have happened to the post.
                    // A failure that throws is sorted by the record itself (an unknown result keeps it).
                    com.valoser.futacha.shared.ui.picker.PostSendMarks(store).whileSending(
                        toshiakiPostSendKey(board.originalUrl, isBuild, tab), endOf = { com.valoser.futacha.shared.ui.picker.PostSendEnd.Accepted },
                    ) {
                    com.valoser.futacha.shared.repo.aimoge.withAimogeExtras(aimogeExtras) {
                    if (isBuild) {
                        checkNotNull(repository).createThread(
                            board = board.originalUrl,
                            name = name,
                            email = email,
                            subject = subject,
                            comment = comment,
                            password = deleteKey,
                            attachment = attachment,
                            textOnly = attachment == null
                        )
                    } else {
                        checkNotNull(repository).replyToThread(
                            board = board.originalUrl,
                            threadId = tab.threadNo,
                            name = name,
                            email = email,
                            subject = subject,
                            comment = comment,
                            password = deleteKey,
                            attachment = attachment,
                            textOnly = attachment == null
                        )
                    }
                    }
                    }
                }.onSuccess { run ->
                    val responseId = when (run) {
                        is com.valoser.futacha.shared.ui.picker.PostSendRun.Sent -> run.value
                        // Nothing was sent: the form keeps its text and says why.
                        is com.valoser.futacha.shared.ui.picker.PostSendRun.NotSent -> {
                            if (screenPresent[0]) postFailureMessage = run.why.shown else onLastingNotice?.invoke(run.why.shown)
                            return@onSuccess
                        }
                    }
                    draftLoaded = false
                    draftLoadFailed = false
                    suspend fun finishLocalStep(operation: suspend () -> Unit) {
                        runSuspendCatchingPreservingCancellation { operation() }.onFailure { failure ->
                            Logger.e("CompatPost", "Post accepted, but local cleanup failed", failure)
                        }
                    }
                    finishLocalStep {
                        store.saveCompatPostDeleteKey(stateStore, board.originalUrl, deleteKey)
                    }
                    if (!isBuild) {
                        responseId?.let { raw ->
                            toshiakiSecondaryPostNumberRegex.find(raw)?.value?.let { postNo ->
                                finishLocalStep {
                                    store.savePreferences(classicOwnPostMarkerSave(preferences, tab.key, postNo))
                                }
                            }
                        }
                    }
                    val draft = removeAcceptedToshiakiPostDraft(
                        removeDraft = { removeSentToshiakiDraft(store, if (isBuild) board.key else null, tab.key, sent) },
                        removeDraftFile = {
                            val locator = attachmentLocator
                            val files = fileSystem
                            if (locator != null && files != null) {
                                // Ignorable: a file nothing names any more is swept with the drafts.
                                val _ = deleteCompatPostAttachment(files, locator, deleteContainer = true)
                            }
                        }
                    )
                    when (draft) {
                        // The draft of the sent post is gone: so is the record that it was sent.
                        // A newer draft written since stays as it is, and it is not the sent text either.
                        ToshiakiAcceptedPostDraft.Removed, ToshiakiAcceptedPostDraft.Newer ->
                            com.valoser.futacha.shared.ui.picker.PostSendMarks(store).sentDraftCleared(toshiakiPostSendKey(board.originalUrl, isBuild, tab))
                        // Said where it outlives the form: the post was accepted, and the draft that comes back is sent.
                        ToshiakiAcceptedPostDraft.Kept -> onLastingNotice?.invoke(TOSHIAKI_POSTED_DRAFT_KEPT_NOTICE)
                            ?: run { if (screenPresent[0]) postFailureMessage = TOSHIAKI_POSTED_DRAFT_KEPT_NOTICE }
                    }
                    if (isBuild) {
                        keepSendingGuard = true
                        if (screenPresent[0]) onBuildCreated(responseId)
                    } else {
                        onPostSent()
                        if (screenPresent[0]) leave()
                    }
                }.onFailure { failure ->
                    val failureMessage = toshiakiPostFailureMessage(failure, isBuild)
                    if (screenPresent[0]) postFailureMessage = failureMessage
                    else onLastingNotice?.invoke(failureMessage)
                }
            } finally {
                if (!keepSendingGuard) sending = false
                postingInFlight?.end()
            }
        }
    }

}

/** A toshiaki post's draft once the board accepted the post. */
internal enum class ToshiakiAcceptedPostDraft {
    Removed,
    /** A draft written since the send (newer than the post) stays, with its file. */
    Newer,
    /** The draft could not be removed: it comes back when the form opens again, with the text already posted. */
    Kept,
}

internal const val TOSHIAKI_POSTED_DRAFT_KEPT_NOTICE =
    "投稿しました。下書きを消せなかったため、次に開くフォームには送信済みの内容が残っています"

/**
 * Removes the draft of an accepted post, then its attachment file. The file goes only with the draft: a draft left
 * behind names a whole file, so it comes back as it was (the file was removed anyway, and the draft came back without
 * its picture, silently). [ToshiakiAcceptedPostDraft.Kept] is told to the person, who would otherwise send it again.
 */
@com.valoser.futacha.shared.util.OutcomeOfARequest
internal suspend fun removeAcceptedToshiakiPostDraft(
    removeDraft: suspend () -> Boolean,
    removeDraftFile: suspend () -> Unit,
): ToshiakiAcceptedPostDraft {
    val removed = runSuspendCatchingPreservingCancellation { removeDraft() }
        .onFailure { Logger.e("CompatPost", "Post accepted, but its draft could not be removed", it) }
        .getOrNull() ?: return ToshiakiAcceptedPostDraft.Kept
    if (!removed) return ToshiakiAcceptedPostDraft.Newer
    runSuspendCatchingPreservingCancellation { removeDraftFile() }
        .onFailure { Logger.e("CompatPost", "Post accepted, but its draft's file could not be removed", it) }
    return ToshiakiAcceptedPostDraft.Removed
}

/**
 * Removes the draft of a post that went with [sent] (the new-thread draft of [buildBoardKey], else the reply draft of
 * [tabKey]), in one change with its read, unless it was written since [sent]. Answers whether it went: false when a
 * draft written since stays. Before, the draft went whatever it held by then.
 */
@com.valoser.futacha.shared.util.OutcomeOfARequest
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun removeSentToshiakiDraft(
    store: ClassicStore,
    buildBoardKey: String?,
    tabKey: String,
    sent: com.valoser.futacha.shared.ui.picker.SentText,
): Boolean {
    // None stored: the sent text is in no draft, which is what the clear is for.
    fun decide(older: Boolean?) = if (older != false) com.valoser.futacha.shared.classic.DraftChange.Remove
        else com.valoser.futacha.shared.classic.DraftChange.Leave
    val done = if (buildBoardKey != null) {
        store.changeBuildDraft(buildBoardKey) { row -> decide(row?.let { sent.covers(it.subject, it.comment, it.updatedAtEpochMillis) }) }
    } else store.changeDraft(tabKey) { row -> decide(row?.let { sent.covers(it.subject, it.comment, it.updatedAtEpochMillis) }) }
    return done == com.valoser.futacha.shared.classic.DraftChange.Remove
}

/** The form a としあき send belongs to, for its mark ([com.valoser.futacha.shared.ui.picker.PostSendMarks]). */
internal fun toshiakiPostSendKey(boardUrl: String, isBuild: Boolean, tab: ClassicTab): com.valoser.futacha.shared.ui.picker.PostSendKey =
    com.valoser.futacha.shared.ui.picker.PostSendKey("toshiaki", boardUrl, if (isBuild) null else tab.threadNo)
