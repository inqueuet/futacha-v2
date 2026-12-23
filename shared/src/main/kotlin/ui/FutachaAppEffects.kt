package com.valoser.futacha.shared.ui

import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.FutachaAiCommandArrivals
import com.valoser.futacha.shared.ai.FutachaAiCommandBridge
import com.valoser.futacha.shared.ai.isWatchRelayLink
import com.valoser.futacha.shared.ai.parseFutachaAiDeepLink
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateStore
import kotlinx.coroutines.launch
import kotlin.time.TimeSource
import com.valoser.futacha.shared.util.StateRef
import kotlinx.coroutines.CoroutineScope
import com.valoser.futacha.shared.ui.board.thread.ThreadSearchJumpState
import com.valoser.futacha.shared.util.launchAlwaysCleaning

@Composable
internal fun FutachaThreadDeepLinkEffect(
    appLock: FutachaAppLockHolder,
    arePersistedListsLoaded: Boolean,
    isAppUnlocked: Boolean,
    navigationStateRef: StateRef<FutachaNavigationState>,
    screenMoves: ScreenMoves,
    onPlatformThreadDeepLinkConsumed: (String) -> Unit,
    pendingCompatThreadDeepLinkRef: StateRef<String?>,
    persistedBoards: List<BoardSummary>,
    persistedHistory: List<ThreadHistoryEntry>,
    platformThreadDeepLink: String?,
    platformThreadDeepLinkFromHost: String?,
    platformThreadDeepLinkReadAloudPostId: String?,
    postingInFlight: PostingInFlight?,
    searchJumpState: ThreadSearchJumpState?,
    threadDeepLinkErrorRef: StateRef<String?>,
) {
    var navigationState by navigationStateRef
    var pendingCompatThreadDeepLink by pendingCompatThreadDeepLinkRef
    var threadDeepLinkError by threadDeepLinkErrorRef
    val latestOnPlatformThreadDeepLinkConsumed by rememberUpdatedState(onPlatformThreadDeepLinkConsumed)
    LaunchedEffect(platformThreadDeepLink, persistedBoards, persistedHistory, arePersistedListsLoaded, isAppUnlocked) {
        if (!isAppUnlocked || !appLock.isUnlocked) return@LaunchedEffect
        if (!arePersistedListsLoaded) return@LaunchedEffect
        if (platformThreadDeepLink.isNullOrBlank()) return@LaunchedEffect
        // A link from outside opens only while the person made no move since (ScreenMoves); it is used up either way.
        val move = screenMoves.sinceNow()
        postingInFlight?.awaitIdle()
        val raw = platformThreadDeepLink.takeIf(String::isNotBlank) ?: return@LaunchedEffect
        when (val resolution = resolveFutachaThreadDeepLink(raw, persistedBoards, persistedHistory)) {
            is FutachaThreadDeepLinkResolution.Open -> {
                pendingCompatThreadDeepLink = null
                // 12-8: opened from the continue-reading shortcut: on to the post being read.
                val readAloudPostId = platformThreadDeepLinkReadAloudPostId
                    ?.takeIf { platformThreadDeepLinkFromHost == raw }
                val threadUrl = resolution.selection.threadUrl
                screenMoves.showIfLatest(move) {
                    if (readAloudPostId != null && threadUrl != null) {
                        searchJumpState?.select(threadUrl, readAloudPostId, continueReadAloud = true)
                    }
                    navigationState = applyFutachaThreadSelection(navigationState, resolution.selection)
                }
                latestOnPlatformThreadDeepLinkConsumed(raw)
            }
            is FutachaThreadDeepLinkResolution.UnregisteredBoard -> {
                pendingCompatThreadDeepLink = raw
            }
            FutachaThreadDeepLinkResolution.Invalid -> {
                threadDeepLinkError = "スレッドURLを解釈できませんでした"
                latestOnPlatformThreadDeepLinkConsumed(raw)
            }
        }
    }
}

@Composable
internal fun FutachaBoardDeepLinkEffect(
    appLock: FutachaAppLockHolder,
    arePersistedListsLoaded: Boolean,
    isAppUnlocked: Boolean,
    navigationStateRef: StateRef<FutachaNavigationState>,
    screenMoves: ScreenMoves,
    onPlatformBoardDeepLinkConsumed: (String) -> Unit,
    persistedBoards: List<BoardSummary>,
    platformBoardDeepLink: String?,
    postingInFlight: PostingInFlight?,
    threadDeepLinkErrorRef: StateRef<String?>,
) {
    var navigationState by navigationStateRef
    var threadDeepLinkError by threadDeepLinkErrorRef
    val latestOnPlatformBoardDeepLinkConsumed by rememberUpdatedState(onPlatformBoardDeepLinkConsumed)
    LaunchedEffect(platformBoardDeepLink, persistedBoards, arePersistedListsLoaded, isAppUnlocked) {
        if (!isAppUnlocked || !appLock.isUnlocked) return@LaunchedEffect
        if (!arePersistedListsLoaded) return@LaunchedEffect
        if (platformBoardDeepLink.isNullOrBlank()) return@LaunchedEffect
        // As a thread's link: opened only while no move was made since, used up either way.
        val move = screenMoves.sinceNow()
        postingInFlight?.awaitIdle()
        val raw = platformBoardDeepLink.takeIf(String::isNotBlank) ?: return@LaunchedEffect
        val board = persistedBoards.firstOrNull { candidate ->
            candidate.url.trimEnd('/').equals(raw.trimEnd('/'), ignoreCase = true)
        }
        if (board != null) {
            screenMoves.showIfLatest(move) { navigationState = selectFutachaBoard(navigationState, board.id) }
        } else {
            threadDeepLinkError = "板URLを解釈できませんでした"
        }
        latestOnPlatformBoardDeepLinkConsumed(raw)
    }
}

@Composable
internal fun FutachaAiDeepLinkEffect(
    aiResultMessageRef: StateRef<String?>,
    appLock: FutachaAppLockHolder,
    awaitAiCommandInputsLoaded: suspend () -> Unit,
    coroutineScope: CoroutineScope,
    currentAiRouterInputsRef: StateRef<FutachaAiRouterInputs>,
    currentHandleAiCommandRef: StateRef<suspend (FutachaAiCommand, TimeSource.Monotonic.ValueTimeMark, Long?) -> Unit>,
    onPlatformAiDeepLinkConsumed: (String) -> Unit,
    platformAiDeepLink: String?,
    stateStore: AppStateStore,
) {
    var aiResultMessage by aiResultMessageRef
    val currentAiRouterInputs by currentAiRouterInputsRef
    val currentHandleAiCommand by currentHandleAiCommandRef
    val latestAwaitAiCommandInputsLoaded by rememberUpdatedState(awaitAiCommandInputsLoaded)
    val latestOnPlatformAiDeepLinkConsumed by rememberUpdatedState(onPlatformAiDeepLinkConsumed)
    LaunchedEffect(platformAiDeepLink) {
        val rawDeepLink = platformAiDeepLink?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val arrivedAt = TimeSource.Monotonic.markNow()
        appLock.awaitUnlocked()
        // Kept unconsumed until the stored lists are loaded (C4-2).
        latestAwaitAiCommandInputsLoaded()
        val command = parseFutachaAiDeepLink(rawDeepLink, source = "platform")
        latestOnPlatformAiDeepLinkConsumed(rawDeepLink)
        if (command == null) {
            aiResultMessage = "AI操作のURLを解釈できませんでした"
            return@LaunchedEffect
        }
        // Consuming the link restarts this effect; run the command
        // outside it so the restart cannot cancel it half-way.
        coroutineScope.launch {
            // C4-3: a Wear OS link only opened the app. While links are
            // not allowed, the same command from the watch's Data Layer
            // (same commandId, allowed while OFF) does the work; its id
            // must not be recorded here as handled.
            if (command.isWatchRelayLink() &&
                !readPersistedAiCommandEnabled(stateStore, currentAiRouterInputs.isAiCommandEnabled)
            ) {
                return@launch
            }
            currentHandleAiCommand(command, arrivedAt, null)
        }
    }
}

@Composable
internal fun FutachaPlatformAiCommandEffect(
    appLock: FutachaAppLockHolder,
    coroutineScope: CoroutineScope,
    currentHandleAiCommandRef: StateRef<suspend (FutachaAiCommand, TimeSource.Monotonic.ValueTimeMark, Long?) -> Unit>,
    isAiHistoryRefreshCommandRunningRef: StateRef<Boolean>,
    onPlatformAiCommandConsumed: (FutachaAiCommand) -> Unit,
    platformAiCommand: FutachaAiCommand?,
) {
    val currentHandleAiCommand by currentHandleAiCommandRef
    var isAiHistoryRefreshCommandRunning by isAiHistoryRefreshCommandRunningRef
    val latestOnPlatformAiCommandConsumed by rememberUpdatedState(onPlatformAiCommandConsumed)
    LaunchedEffect(AiCommandEffectKey(platformAiCommand)) {
        val command = platformAiCommand ?: return@LaunchedEffect
        val arrivedAt = FutachaAiCommandArrivals.arrivalOf(command) ?: TimeSource.Monotonic.markNow()
        appLock.awaitUnlocked()
        // Mirror the bridge collector below: a long history refresh
        // runs outside this effect so the next queued platform
        // command (which restarts the effect) cannot cancel it.
        if (shouldLaunchAiCommandFromBridge(command)) {
            if (shouldStartAiBridgeCommand(command, isAiHistoryRefreshCommandRunning)) {
                isAiHistoryRefreshCommandRunning = true
                coroutineScope.launchAlwaysCleaning(cleanUp = { isAiHistoryRefreshCommandRunning = false }) {
                    currentHandleAiCommand(command, arrivedAt, null)
                }
            }
        } else {
            currentHandleAiCommand(command, arrivedAt, null)
        }
        latestOnPlatformAiCommandConsumed(command)
    }
}

@Composable
internal fun FutachaAiCommandBridgeEffect(
    appLock: FutachaAppLockHolder,
    consumeAiCommandBridge: Boolean,
    currentHandleAiCommandRef: StateRef<suspend (FutachaAiCommand, TimeSource.Monotonic.ValueTimeMark, Long?) -> Unit>,
    isAiHistoryRefreshCommandRunningRef: StateRef<Boolean>,
) {
    val currentHandleAiCommand by currentHandleAiCommandRef
    var isAiHistoryRefreshCommandRunning by isAiHistoryRefreshCommandRunningRef
    if (consumeAiCommandBridge) {
        // Stays collecting across a relock (removing it cancelled a
        // command it was holding) but receives only while unlocked,
        // so commands sent meanwhile wait in the bridge (C-1).
        LaunchedEffect(Unit) {
            while (true) {
                appLock.awaitUnlocked()
                val queued = FutachaAiCommandBridge.receiveQueued()
                val command = queued.command
                if (shouldLaunchAiCommandFromBridge(command)) {
                    if (!shouldStartAiBridgeCommand(command, isAiHistoryRefreshCommandRunning)) {
                        continue
                    }
                    isAiHistoryRefreshCommandRunning = true
                    launchAlwaysCleaning(cleanUp = { isAiHistoryRefreshCommandRunning = false }) {
                        currentHandleAiCommand(command, queued.enqueuedAt, queued.maxAgeMillis)
                    }
                } else {
                    currentHandleAiCommand(command, queued.enqueuedAt, queued.maxAgeMillis)
                }
            }
        }
    }
}
