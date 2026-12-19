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
    lastingScope: CoroutineScope?,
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
    } else if (!sending && !attachmentWork.busy && !clipboardPaste.busy) {
        // Claim the guard before the coroutine is dispatched, so a second
        // tap in the same frame cannot send the post twice (E-13).
        sending = true
        // F-1/F-5: the あいもげ 2nd and 3rd pictures go with this post as the form shows them now (a pick still
        // preparing them is waited for).
        val aimogeExtras = com.valoser.futacha.shared.repo.aimoge.AimogePendingExtras.captureForPost(board.originalUrl, attachment)
        postSend[0] = (lastingScope ?: scope).launchCompatScreenAction("CompatPost", { failure ->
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
                }.onSuccess { responseId ->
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
                    finishLocalStep {
                        if (isBuild) store.deleteBuildDraft(board.key) else store.deleteDraft(tab.key)
                    }
                    finishLocalStep {
                        attachmentLocator?.let { locator ->
                            fileSystem?.let { deleteCompatPostAttachment(it, locator, deleteContainer = true) }
                        }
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
