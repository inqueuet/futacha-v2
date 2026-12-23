package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.model.Post

internal data class ThreadScreenOverlayActionCallbacks(
    val onDismissPostActionSheet: () -> Unit,
    val isSaidaneEnabled: (Post) -> Boolean,
    val onDeleteDialogPasswordChange: (String) -> Unit,
    val onDeleteDialogImageOnlyChange: (Boolean) -> Unit,
    val onDeleteDialogDismiss: () -> Unit,
    val onDeleteDialogConfirm: (Post) -> Unit,
    val onQuoteSelectionDismiss: () -> Unit,
)

internal data class ThreadScreenOverlayActionInputs(
    val currentPostOverlayState: () -> ThreadPostOverlayState,
    val setPostOverlayState: (ThreadPostOverlayState) -> Unit,
    val isSelfPost: (Post) -> Boolean,
    val effectiveBoardUrl: String,
    val threadId: String,
    val updateLastUsedDeleteKey: (String) -> Unit,
    val showMessage: (String) -> Unit,
    val refreshThread: () -> Unit,
    val actionBindings: ThreadScreenActionBindings,
    val threadDeleteByUserActionCallbacks: ThreadDeleteByUserActionCallbacks,
)

// A reply is sent only by the thread screen's own submit (handleThreadScreenReplySubmit), which the host requires. A
// second way here skipped the sending flag, the posting notice and the あいもげ extras, and put a dialog state computed
// before the send over what was typed meanwhile.

internal fun buildThreadScreenOverlayActionCallbacks(
    inputs: ThreadScreenOverlayActionInputs
): ThreadScreenOverlayActionCallbacks {
    return ThreadScreenOverlayActionCallbacks(
        onDismissPostActionSheet = {
            inputs.setPostOverlayState(
                dismissThreadPostActionOverlay(inputs.currentPostOverlayState())
            )
        },
        isSaidaneEnabled = { post ->
            resolveThreadPostActionSheetState(
                isSelfPost = inputs.isSelfPost(post)
            ).isSaidaneEnabled
        },
        onDeleteDialogPasswordChange = { value ->
            inputs.setPostOverlayState(
                updateThreadDeleteOverlayInput(
                    currentState = inputs.currentPostOverlayState(),
                    password = value
                )
            )
        },
        onDeleteDialogImageOnlyChange = { value ->
            inputs.setPostOverlayState(
                updateThreadDeleteOverlayInput(
                    currentState = inputs.currentPostOverlayState(),
                    imageOnly = value
                )
            )
        },
        onDeleteDialogDismiss = {
            inputs.setPostOverlayState(
                dismissThreadDeleteOverlay(inputs.currentPostOverlayState())
            )
        },
        onDeleteDialogConfirm = { deleteTarget ->
            val submitOutcome = resolveThreadScreenDeleteSubmitOutcome(
                overlayState = inputs.currentPostOverlayState(),
                targetPost = deleteTarget,
                boardUrl = inputs.effectiveBoardUrl,
                threadId = inputs.threadId
            )
            if (submitOutcome.validationMessage != null) {
                inputs.showMessage(submitOutcome.validationMessage)
            } else {
                val deleteActionConfig = submitOutcome.actionConfig
                if (deleteActionConfig != null) {
                    val deleteJob = inputs.actionBindings.launch(
                        successMessage = "本人削除を実行しました",
                        failurePrefix = "本人削除に失敗しました",
                        onSuccess = { _: Unit -> inputs.refreshThread() }
                    ) {
                        performThreadDeleteByUserAction(
                            config = deleteActionConfig,
                            callbacks = inputs.threadDeleteByUserActionCallbacks
                        )
                    }
                    // Another action in progress: keep the dialog (and its input) open instead of dropping it.
                    if (deleteJob != null) {
                        inputs.setPostOverlayState(
                            submitOutcome.nextOverlayState ?: inputs.currentPostOverlayState()
                        )
                        submitOutcome.normalizedPassword?.let(inputs.updateLastUsedDeleteKey)
                    }
                }
            }
        },
        onQuoteSelectionDismiss = {
            inputs.setPostOverlayState(
                dismissThreadQuoteOverlay(inputs.currentPostOverlayState())
            )
        }
    )
}
