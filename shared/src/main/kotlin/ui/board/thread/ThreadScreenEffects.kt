package com.valoser.futacha.shared.ui.board.thread

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.input.pointer.*
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ui.isAiCommandForThread
import com.valoser.futacha.shared.ai.draftCommentParameter
import com.valoser.futacha.shared.ai.draftEmailParameter
import com.valoser.futacha.shared.ai.draftNameParameter
import com.valoser.futacha.shared.ai.draftPasswordParameter
import com.valoser.futacha.shared.ai.draftSubjectParameter
import com.valoser.futacha.shared.ai.searchQueryParameter
import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.repository.CookieRepository
import kotlinx.coroutines.*
import com.valoser.futacha.shared.ui.board.cookieRepository
import androidx.compose.material3.DrawerState
import androidx.compose.runtime.MutableState
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadMenuEntryId
import com.valoser.futacha.shared.ui.FutachaAppLockHolder
import com.valoser.futacha.shared.ui.board.ThreadReplyDialogStateBinding
import com.valoser.futacha.shared.util.StateRef
import com.valoser.futacha.shared.watch.WatchReadAloudStatusStore

@Composable
internal fun ThreadReadAloudRemoteControlEffect(
    board: BoardSummary,
    currentRemotePauseRef: StateRef<() -> Unit>,
    currentRemoteStopRef: StateRef<() -> Unit>,
    effectiveBoardUrl: String,
    threadId: String,
) {
    val currentRemotePause by currentRemotePauseRef
    val currentRemoteStop by currentRemoteStopRef
    DisposableEffect(board.id, effectiveBoardUrl, threadId) {
        val registration = com.valoser.futacha.shared.watch.ThreadReadAloudRemoteControl.register(
            boardId = board.id,
            boardUrl = effectiveBoardUrl,
            threadId = threadId
        ) { command ->
            when (command) {
                com.valoser.futacha.shared.watch.ThreadReadAloudRemoteControl.Command.Pause -> {
                    currentRemotePause()
                }
                com.valoser.futacha.shared.watch.ThreadReadAloudRemoteControl.Command.Stop -> {
                    currentRemoteStop()
                    // The status effect needs a recomposition, which may be paused.
                    WatchReadAloudStatusStore.clearIfMatches(
                        boardId = board.id,
                        boardUrl = effectiveBoardUrl,
                        threadId = threadId
                    )
                }
            }
        }
        onDispose { registration.unregister() }
    }
}

@Composable
internal fun FutachaThreadAiCommandEffect(
    aiCommandAppLock: FutachaAppLockHolder?,
    aiCommandLoadPhase: ThreadAiCommandLoadPhase,
    args: ThreadScreenContentArgs,
    board: BoardSummary,
    cookieRepository: CookieRepository?,
    currentReadAloudIndexRef: StateRef<Int>,
    currentSearchResultIndexRef: StateRef<Int>,
    derivedRuntimeState: ThreadScreenDerivedRuntimeState,
    drawerState: DrawerState,
    handleMenuEntry: (ThreadMenuEntryId) -> Unit,
    isSearchActiveRef: StateRef<Boolean>,
    lastUsedDeleteKey: String,
    modalOverlayStateRef: StateRef<ThreadModalOverlayState>,
    pauseReadAloud: () -> Unit,
    performRefresh: () -> Unit,
    readAloudSegments: List<ReadAloudSegment>,
    replyDialogBinding: ThreadReplyDialogStateBinding,
    searchNavigationCallbacks: ThreadSearchNavigationCallbacks,
    searchQueryState: MutableState<String>,
    seekReadAloudToIndex: (Int, Boolean) -> Unit,
    sheetOverlayStateRef: StateRef<ThreadSheetOverlayState>,
    showMessage: (String) -> Unit,
    startReadAloud: () -> Unit,
    stopReadAloud: () -> Unit,
    threadId: String,
    currentState: ThreadUiState,
) {
    var currentReadAloudIndex by currentReadAloudIndexRef
    var currentSearchResultIndex by currentSearchResultIndexRef
    var isSearchActive by isSearchActiveRef
    var modalOverlayState by modalOverlayStateRef
    var sheetOverlayState by sheetOverlayStateRef
    LaunchedEffect(com.valoser.futacha.shared.ui.AiCommandEffectKey(args.aiCommand), readAloudSegments.size, aiCommandLoadPhase, derivedRuntimeState.readAloudSegmentsReady) {
        val command = args.aiCommand ?: return@LaunchedEffect
        // Locked after the command was handed over (recomposition paused): the
        // parent withdraws it on the next composition and hands it back after
        // the unlock (C-1).
        if (aiCommandAppLock?.isUnlocked == false) return@LaunchedEffect
        // A command for another thread (e.g. from the watch) waits for that
        // thread instead of acting on the one on screen (H2).
        if (!isAiCommandForThread(command, boardId = board.id, threadId = threadId)) {
            return@LaunchedEffect
        }
        val requiresReadAloudSegments = when (command.action) {
            FutachaAiAction.StartThreadReadAloud,
            FutachaAiAction.NextThreadReadAloud,
            FutachaAiAction.PreviousThreadReadAloud -> true
            else -> false
        }
        if (requiresReadAloudSegments && readAloudSegments.isEmpty()) {
            // Waiting forever would block every later command and start the
            // read-aloud on whatever thread opens next (H1).
            when (aiCommandLoadPhase) {
                ThreadAiCommandLoadPhase.Loading -> return@LaunchedEffect
                ThreadAiCommandLoadPhase.Loaded -> if (!derivedRuntimeState.readAloudSegmentsReady) return@LaunchedEffect
                ThreadAiCommandLoadPhase.Failed -> Unit
            }
            args.onAiCommandConsumed(command)
            showMessage(buildReadAloudNoTargetMessage())
            return@LaunchedEffect
        }
        val shouldConsume = when (command.action) {
            FutachaAiAction.RefreshCurrentThread,
            FutachaAiAction.ScrollThreadToTop,
            FutachaAiAction.ScrollThreadToBottom,
            FutachaAiAction.StartThreadReadAloud,
            FutachaAiAction.PauseThreadReadAloud,
            FutachaAiAction.StopThreadReadAloud,
            FutachaAiAction.NextThreadReadAloud,
            FutachaAiAction.PreviousThreadReadAloud,
            FutachaAiAction.StartThreadSearch,
            FutachaAiAction.SearchThread,
            FutachaAiAction.NextSearchResult,
            FutachaAiAction.PreviousSearchResult,
            FutachaAiAction.OpenHistoryDrawer,
            FutachaAiAction.OpenGallery,
            FutachaAiAction.OpenThreadSettings,
            FutachaAiAction.OpenThreadExternally,
            FutachaAiAction.OpenCookieManagement,
            FutachaAiAction.SaveCurrentThread,
            FutachaAiAction.SaveThread,
            FutachaAiAction.DraftReply -> true
            else -> false
        }
        if (!shouldConsume) {
            return@LaunchedEffect
        }
        if (command.action != FutachaAiAction.OpenHistoryDrawer) {
            args.onAiCommandConsumed(command)
            when (command.action) {
                FutachaAiAction.RefreshCurrentThread -> {
                    performRefresh()
                }
                FutachaAiAction.ScrollThreadToTop -> {
                    handleMenuEntry(ThreadMenuEntryId.ScrollToTop)
                }
                FutachaAiAction.ScrollThreadToBottom -> {
                    handleMenuEntry(ThreadMenuEntryId.ScrollToBottom)
                }
                FutachaAiAction.StartThreadReadAloud -> {
                    sheetOverlayState = openThreadReadAloudOverlay(sheetOverlayState)
                    startReadAloud()
                }
                FutachaAiAction.PauseThreadReadAloud -> {
                    pauseReadAloud()
                }
                FutachaAiAction.StopThreadReadAloud -> {
                    stopReadAloud()
                    showMessage(buildReadAloudStoppedMessage())
                }
                FutachaAiAction.NextThreadReadAloud -> {
                    seekReadAloudToIndex(
                        (currentReadAloudIndex + 1).coerceAtMost(readAloudSegments.lastIndex),
                        true
                    )
                }
                FutachaAiAction.PreviousThreadReadAloud -> {
                    seekReadAloudToIndex(
                        (currentReadAloudIndex - 1).coerceAtLeast(0),
                        true
                    )
                }
                FutachaAiAction.StartThreadSearch -> {
                    isSearchActive = true
                }
                FutachaAiAction.SearchThread -> {
                    searchQueryState.value = command.searchQueryParameter().orEmpty()
                    currentSearchResultIndex = -1
                    isSearchActive = true
                }
                FutachaAiAction.NextSearchResult -> {
                    isSearchActive = true
                    searchNavigationCallbacks.onSearchNext()
                }
                FutachaAiAction.PreviousSearchResult -> {
                    isSearchActive = true
                    searchNavigationCallbacks.onSearchPrev()
                }
                FutachaAiAction.OpenGallery -> {
                    handleMenuEntry(ThreadMenuEntryId.Gallery)
                }
                FutachaAiAction.OpenThreadSettings -> {
                    handleMenuEntry(ThreadMenuEntryId.Settings)
                }
                FutachaAiAction.OpenThreadExternally -> {
                    handleMenuEntry(ThreadMenuEntryId.ExternalApp)
                }
                FutachaAiAction.OpenCookieManagement -> {
                    if (cookieRepository != null) {
                        modalOverlayState = openThreadCookieManagementOverlay(modalOverlayState)
                    }
                }
                FutachaAiAction.SaveCurrentThread,
                FutachaAiAction.SaveThread -> {
                    handleMenuEntry(ThreadMenuEntryId.Save)
                }
                FutachaAiAction.DraftReply -> {
                    val currentState = replyDialogBinding.currentState()
                    val currentDraft = currentState.draft
                    replyDialogBinding.setState(
                        openThreadReplyDialog(
                            state = currentState.copy(
                                draft = currentDraft.copy(
                                    name = command.draftNameParameter() ?: currentDraft.name,
                                    email = command.draftEmailParameter() ?: currentDraft.email,
                                    subject = command.draftSubjectParameter() ?: currentDraft.subject,
                                    comment = com.valoser.futacha.shared.ai.draftCommentKeepingTyped(currentDraft.comment, command.draftCommentParameter()),
                                    password = command.draftPasswordParameter() ?: currentDraft.password
                                )
                            ),
                            lastUsedDeleteKey = lastUsedDeleteKey
                        )
                    )
                }
                else -> Unit
            }
            return@LaunchedEffect
        }
        // Opened first: taking the command away ends this effect, and the drawer stopped before it had moved.
        com.valoser.futacha.shared.util.moveDrawerUnlessHeld { drawerState.open() }
        args.onAiCommandConsumed(command)
    }
}
