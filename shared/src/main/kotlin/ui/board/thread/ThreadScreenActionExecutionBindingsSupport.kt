package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.util.launchAlwaysCleaning
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.service.HistoryRefresher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.time.Clock
import com.valoser.futacha.shared.ui.board.onHistoryRefresh

internal data class ThreadScreenActionStateBindings(
    val currentActionInProgress: () -> Boolean,
    val setActionInProgress: (Boolean) -> Unit,
    val currentLastBusyNoticeAtMillis: () -> Long,
    val setLastBusyNoticeAtMillis: (Long) -> Unit
)

internal data class ThreadScreenActionDependencies(
    val currentTimeMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    val busyNoticeIntervalMillis: Long,
    val showMessage: (String) -> Unit,
    val onDebugLog: (String) -> Unit,
    val onInfoLog: (String) -> Unit,
    val onErrorLog: (String, Throwable) -> Unit
)

/**
 * Runs the thread's sends and deletes (a reply, a deletion, そうだね, del) on [lastingWork]: they go on to their end when the
 * screen goes, and what they tell after it has gone is dropped with it.
 */
internal class ThreadScreenActionBindings(
    private val lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    private val stateBindings: ThreadScreenActionStateBindings,
    private val dependencies: ThreadScreenActionDependencies
) {
    fun <T> launch(
        successMessage: String,
        failurePrefix: String,
        onSuccess: (T) -> Unit = {},
        onFailure: (suspend (Throwable) -> Unit)? = null,
        successMessageOf: (T) -> String = { successMessage },
        @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> ThreadActionRunResult<T>
    ): Job? {
        val launchResult = lastingWork.asScope.launchManagedThreadAction(
            actionInProgress = stateBindings.currentActionInProgress(),
            lastBusyActionNoticeAtMillis = stateBindings.currentLastBusyNoticeAtMillis(),
            nowMillis = dependencies.currentTimeMillis(),
            busyNoticeIntervalMillis = dependencies.busyNoticeIntervalMillis,
            successMessage = successMessage,
            failurePrefix = failurePrefix,
            callbacks = ThreadActionRuntimeCallbacks(
                onActionInProgressChanged = stateBindings.setActionInProgress,
                onSuccess = onSuccess,
                onShowMessage = dependencies.showMessage,
                onFailure = onFailure,
                onDebugLog = dependencies.onDebugLog,
                onInfoLog = dependencies.onInfoLog,
                onErrorLog = dependencies.onErrorLog
            ),
            successMessageOf = successMessageOf,
            block = block
        )
        stateBindings.setLastBusyNoticeAtMillis(launchResult.nextLastBusyNoticeAtMillis)
        return launchResult.launchedJob
    }
}

internal fun buildThreadScreenActionBindings(
    lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    stateBindings: ThreadScreenActionStateBindings,
    dependencies: ThreadScreenActionDependencies
): ThreadScreenActionBindings {
    return ThreadScreenActionBindings(
        lastingWork = lastingWork,
        stateBindings = stateBindings,
        dependencies = dependencies
    )
}

internal data class ThreadScreenHistoryRefreshStateBindings(
    val currentIsHistoryRefreshing: () -> Boolean,
    val setIsHistoryRefreshing: (Boolean) -> Unit
)

internal data class ThreadScreenHistoryRefreshBindings(
    val handleHistoryRefresh: () -> Unit
)

internal data class ThreadScreenActionExecutionBindingsBundle(
    val actionBindings: ThreadScreenActionBindings,
    val historyRefreshBindings: ThreadScreenHistoryRefreshBindings,
    val readAloudBindings: ThreadScreenReadAloudBindings
)

internal data class ThreadScreenDeleteSubmitOutcome(
    val validationMessage: String? = null,
    val nextOverlayState: ThreadPostOverlayState? = null,
    val normalizedPassword: String? = null,
    val actionConfig: ThreadDeleteByUserActionConfig? = null
)

internal fun resolveThreadScreenDeleteSubmitOutcome(
    overlayState: ThreadPostOverlayState,
    targetPost: Post?,
    boardUrl: String,
    threadId: String
): ThreadScreenDeleteSubmitOutcome {
    val submitState = resolveThreadDeleteDialogSubmitState(
        password = overlayState.deleteDialogState.password,
        imageOnly = overlayState.deleteDialogState.imageOnly
    )
    if (submitState.validationMessage != null) {
        return ThreadScreenDeleteSubmitOutcome(
            validationMessage = submitState.validationMessage
        )
    }
    val confirmState = submitState.confirmState ?: return ThreadScreenDeleteSubmitOutcome()
    val post = targetPost ?: return ThreadScreenDeleteSubmitOutcome()
    return ThreadScreenDeleteSubmitOutcome(
        nextOverlayState = applyThreadDeleteConfirmState(
            currentState = overlayState,
            confirmState = confirmState
        ),
        normalizedPassword = confirmState.normalizedPassword,
        actionConfig = buildThreadDeleteByUserActionConfig(
            boardUrl = boardUrl,
            threadId = threadId,
            postId = post.id,
            password = confirmState.normalizedPassword,
            imageOnly = confirmState.imageOnly
        )
    )
}

internal data class ThreadScreenReplySubmitOutcome(
    val validationMessage: String? = null,
    val normalizedPassword: String? = null,
    val dismissedState: ThreadReplyDialogState? = null,
    val completedState: ThreadReplyDialogState? = null,
    val actionConfig: ThreadReplyActionConfig? = null
)

internal fun resolveThreadScreenReplySubmitOutcome(
    state: ThreadReplyDialogState,
    boardUrl: String,
    threadId: String
): ThreadScreenReplySubmitOutcome {
    val submitResolution = resolveThreadReplyDialogSubmitState(state)
    if (submitResolution.validationMessage != null) {
        return ThreadScreenReplySubmitOutcome(
            validationMessage = submitResolution.validationMessage
        )
    }
    val normalizedPassword = submitResolution.normalizedPassword ?: return ThreadScreenReplySubmitOutcome()
    // Design 4-2: a restored picture the form has not taken yet is not sent (the open form takes it first).
    if (state.draft.pendingInput != null) return ThreadScreenReplySubmitOutcome()
    return ThreadScreenReplySubmitOutcome(
        normalizedPassword = normalizedPassword,
        dismissedState = submitResolution.dismissedState,
        completedState = submitResolution.completedState,
        actionConfig = buildThreadReplyActionConfig(
            boardUrl = boardUrl,
            threadId = threadId,
            draft = state.draft,
            normalizedPassword = normalizedPassword
        )
    )
}

internal fun buildThreadScreenHistoryRefreshBindings(
    coroutineScope: CoroutineScope,
    stateBindings: ThreadScreenHistoryRefreshStateBindings,
    onHistoryRefresh: suspend () -> Unit,
    showMessage: suspend (String) -> Unit
): ThreadScreenHistoryRefreshBindings {
    return ThreadScreenHistoryRefreshBindings(
        handleHistoryRefresh = handleHistoryRefresh@{
            when (resolveThreadHistoryRefreshAvailability(stateBindings.currentIsHistoryRefreshing())) {
                ThreadHistoryRefreshAvailability.Busy -> {
                    return@handleHistoryRefresh
                }
                ThreadHistoryRefreshAvailability.Ready -> Unit
            }
            stateBindings.setIsHistoryRefreshing(true)
            // Cleared early below (before the snackbar, which waits until dismissed), and here however the job ends.
            coroutineScope.launchAlwaysCleaning(cleanUp = { stateBindings.setIsHistoryRefreshing(false) }) {
                // Cleared before showing: the snackbar suspends until dismissed.
                val message = try {
                    run {
                        onHistoryRefresh()
                    }
                    buildThreadHistoryRefreshSuccessMessage()
                } catch (e: HistoryRefresher.RefreshAlreadyRunningException) {
                    buildThreadHistoryRefreshAlreadyRunningMessage()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    buildThreadHistoryRefreshFailureMessage(e)
                } finally {
                    stateBindings.setIsHistoryRefreshing(false)
                }
                showMessage(message)
            }
        }
    )
}

internal fun buildThreadScreenActionExecutionBindingsBundle(
    coroutineScope: CoroutineScope,
    actionStateBindings: ThreadScreenActionStateBindings,
    actionDependencies: ThreadScreenActionDependencies,
    historyRefreshStateBindings: ThreadScreenHistoryRefreshStateBindings,
    onHistoryRefresh: suspend () -> Unit,
    showHistoryRefreshMessage: suspend (String) -> Unit,
    readAloudStateBindings: ThreadScreenReadAloudStateBindings,
    readAloudCallbacks: ThreadScreenReadAloudCallbacks,
    readAloudDependencies: ThreadScreenReadAloudDependencies,
    lastingWork: com.valoser.futacha.shared.ui.LastingWork,
): ThreadScreenActionExecutionBindingsBundle {
    return ThreadScreenActionExecutionBindingsBundle(
        actionBindings = buildThreadScreenActionBindings(
            lastingWork = lastingWork,
            stateBindings = actionStateBindings,
            dependencies = actionDependencies
        ),
        historyRefreshBindings = buildThreadScreenHistoryRefreshBindings(
            coroutineScope = coroutineScope,
            stateBindings = historyRefreshStateBindings,
            onHistoryRefresh = onHistoryRefresh,
            showMessage = showHistoryRefreshMessage
        ),
        readAloudBindings = buildThreadScreenReadAloudBindings(
            coroutineScope = coroutineScope,
            stateBindings = readAloudStateBindings,
            callbacks = readAloudCallbacks,
            dependencies = readAloudDependencies,
        )
    )
}
