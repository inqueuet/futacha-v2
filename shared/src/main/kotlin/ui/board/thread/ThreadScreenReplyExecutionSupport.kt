package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.state.AppStateStore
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
)

/** What ふたちゃ shows for a reply that was not accepted (both of its reply paths). */
internal fun futachaReplyFailureMessage(error: Throwable): String =
    com.valoser.futacha.shared.ui.board.postFailureMessage(error) {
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
        // Said before the request can start (it may run at once), and taken back below if the launch was refused.
        deps.onSendingChanged(attempt)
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
                    coroutineScope = deps.coroutineScope,
                    threadId = deps.threadId,
                    boardId = deps.boardId,
                    replyDialogBinding = deps.replyDialogBinding,
                    completedState = submitOutcome.completedState,
                    sentDraft = dismissedState.draft,
                    refreshThread = deps.refreshThread
                )
            }
        ) {
            com.valoser.futacha.shared.repo.aimoge.withAimogeExtras(aimogeExtras) {
                performThreadReplyAction(
                    config = replyActionConfig,
                    callbacks = deps.threadReplyActionCallbacks
                )
            }
        } ?: run {
            // Another action in progress: the launch above was refused, so the dialog (and its draft) stays open.
            deps.onSendingChanged(null)
            return@launch
        }
        try {
            deps.replyDialogBinding.setState(dismissedState)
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
    return !store.hasShownPostingNotice.first()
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
    store.setHasShownPostingNotice(true)
    return true
}

private fun handleReplySuccess(
    thisNo: String?,
    stateStore: AppStateStore?,
    coroutineScope: CoroutineScope,
    threadId: String,
    boardId: String,
    replyDialogBinding: ThreadReplyDialogStateBinding,
    completedState: ThreadReplyDialogState?,
    sentDraft: ThreadReplyDraft,
    refreshThread: () -> Unit
) {
    if (!thisNo.isNullOrBlank()) {
        stateStore?.let { store ->
            coroutineScope.launch {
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
