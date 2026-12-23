package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.ui.board.orNotSent
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import androidx.compose.material3.SnackbarHostState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.ui.board.showPostingFailureSnackbar
import com.valoser.futacha.shared.ui.board.stateStore
import com.valoser.futacha.shared.ui.board.ThreadReplyDialogStateBinding
import com.valoser.futacha.shared.ui.board.toDraftFields

internal data class ThreadScreenReplySubmitDependencies(
    val replyDialogBinding: ThreadReplyDialogStateBinding,
    val effectiveBoardUrl: String,
    val threadId: String,
    val boardId: String,
    val coroutineScope: CoroutineScope,
    /** The mark of a sent reply is stored here: the send goes on when the screen goes, and its mark was lost then. */
    val lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    val stateStore: AppStateStore?,
    val updateLastUsedDeleteKey: suspend (String) -> Unit,
    val actionBindings: ThreadScreenActionBindings,
    val threadReplyActionCallbacks: ThreadReplyActionCallbacks,
    val refreshThread: () -> Unit,
    val snackbarHostState: SnackbarHostState,
    val onOpenCookieManager: (() -> Unit)?,
    val showMessage: suspend (String) -> Unit,
    /**
     * The send in flight (what it took from the form) from just before the request starts, null once it ended; the screen
     * holds navigation meanwhile and the draft store keeps what it took apart from later edits. No default.
     */
    val onSendingChanged: (com.valoser.futacha.shared.ui.board.FutachaSendAttempt?) -> Unit,
    /** Where the send is recorded while it goes (filled by the form's draft persistence). No default. */
    val sendRecord: com.valoser.futacha.shared.ui.board.FutachaSendRecord,
)

/** What ふたちゃ shows for a reply that was not accepted (both of its reply paths). */
internal fun futachaReplyFailureMessage(error: Throwable): String =
    if (error is com.valoser.futacha.shared.ui.board.FutachaPostNotSentException) error.message.orEmpty()
    else com.valoser.futacha.shared.ui.board.postFailureMessage(error) {
        buildThreadActionFailureMessage(failurePrefix = "返信の送信に失敗しました", error = it)
    }

internal fun handleThreadScreenReplySubmit(deps: ThreadScreenReplySubmitDependencies) {
    val submitState = deps.replyDialogBinding.currentState()
    val submitOutcome = resolveThreadScreenReplySubmitOutcome(
        state = submitState,
        boardUrl = deps.effectiveBoardUrl,
        threadId = deps.threadId
    )
    if (submitOutcome.validationMessage != null) {
        deps.coroutineScope.launch { deps.showMessage(submitOutcome.validationMessage) }
        return
    }
    val replyActionConfig = submitOutcome.actionConfig ?: return
    val dismissedState = submitOutcome.dismissedState ?: return
    // F-1: the あいもげ 2nd and 3rd pictures are taken now, while the reply form still shows them; the form closes
    // before the post runs.
    val aimogeExtras = com.valoser.futacha.shared.repo.aimoge.AimogePendingExtras.captureForPost(deps.effectiveBoardUrl, dismissedState.draft.imageData)
    // What this send takes, fixed now: a later edit of the form (opened again while it is in flight) is a draft of its own.
    val attempt = com.valoser.futacha.shared.ui.board.FutachaSendAttempt(dismissedState.draft.toDraftFields())
    deps.coroutineScope.launch {
        if (!checkPostingNoticeIfNeeded(deps.stateStore)) return@launch
        val sendJob = deps.actionBindings.launch(
            successMessage = "返信を送信しました",
            failurePrefix = "返信の送信に失敗しました",
            onFailure = { error ->
                showPostingFailureSnackbar(
                    snackbarHostState = deps.snackbarHostState,
                    message = futachaReplyFailureMessage(error),
                    error = error,
                    onOpenCookieManager = deps.onOpenCookieManager
                )
            },
            onSuccess = { thisNo ->
                handleReplySuccess(
                    thisNo = thisNo,
                    stateStore = deps.stateStore,
                    lastingWork = deps.lastingWork,
                    threadId = deps.threadId,
                    boardId = deps.boardId,
                    replyDialogBinding = deps.replyDialogBinding,
                    completedState = submitOutcome.completedState,
                    sentDraft = dismissedState.draft,
                    refreshThread = deps.refreshThread
                )
            }
        ) {
            // Said as the action starts, before its request: only a send that was launched says it. A second send refused
            // while the first ran said it before the launch and then took it back, clearing the first send's mark (its
            // navigation hold, its draft store's in-flight mark) while it was still in flight.
            deps.onSendingChanged(attempt)
            // Recorded before the request goes: a form opened after the app ended says what may have happened to it.
            deps.sendRecord.whileSending(attempt, ::futachaReplyFailureMessage) {
                com.valoser.futacha.shared.repo.aimoge.withAimogeExtras(aimogeExtras) {
                    performThreadReplyAction(
                        config = replyActionConfig,
                        callbacks = deps.threadReplyActionCallbacks
                    )
                }
            }.orNotSent()
        } ?: run {
            // Another action in progress: the launch above was refused, so the dialog (and its draft) stays open; the send
            // in flight keeps its mark.
            return@launch
        }
        try {
            // Closed as it is now: the form stayed open while the notice setting was read, and what was typed then is a
            // draft of its own. The state of the press put the earlier text back over it.
            deps.replyDialogBinding.setState(dismissThreadReplyDialog(deps.replyDialogBinding.currentState()))
            submitOutcome.normalizedPassword?.let { deps.updateLastUsedDeleteKey(it) }
            sendJob.join()
        } finally {
            deps.onSendingChanged(null)
        }
    }
}

internal suspend fun shouldConfirmThreadPostingNotice(
    stateStore: AppStateStore?
): Boolean {
    val store = stateStore ?: return false
    // Settings that cannot be read now do not end the app, nor hold the reply: the notice comes the next time.
    return runSuspendCatchingPreservingCancellation { !store.hasShownPostingNotice.first() }
        .onFailure { Logger.e("ThreadScreenReply", "Failed to read whether the posting notice was shown", it) }
        .getOrDefault(false)
}

internal suspend fun checkPostingNoticeIfNeeded(
    stateStore: AppStateStore?,
    confirmNotice: suspend () -> Boolean = { true }
): Boolean {
    val store = stateStore ?: return true
    if (!shouldConfirmThreadPostingNotice(store)) {
        return true
    }
    if (!confirmNotice()) {
        return false
    }
    // Not stored (logged there): the notice is only shown once more the next time.
    val _ = store.setHasShownPostingNotice(true)
    return true
}

private fun handleReplySuccess(
    thisNo: String?,
    stateStore: AppStateStore?,
    lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    threadId: String,
    boardId: String,
    replyDialogBinding: ThreadReplyDialogStateBinding,
    completedState: ThreadReplyDialogState?,
    sentDraft: ThreadReplyDraft,
    refreshThread: () -> Unit
) {
    if (!thisNo.isNullOrBlank()) {
        stateStore?.let { store ->
            lastingWork.launch {
                store.addSelfPostIdentifier(
                    threadId = threadId,
                    identifier = thisNo,
                    boardId = boardId.ifBlank { null }
                )
            }
        }
    }
    if (completedState != null) {
        // The draft as it is now, not as it was when sent (re-audit M29: a reply opened again and added to while sending
        // was wiped by the state made at the press).
        threadReplyStateAfterSuccess(replyDialogBinding.currentState(), sentDraft)?.let(replyDialogBinding.setState)
        refreshThread()
    }
}
