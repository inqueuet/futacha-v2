package com.valoser.futacha.shared.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.FutachaAiCommandOutcome
import com.valoser.futacha.shared.ai.FutachaAiConfirmationRequest
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.service.HistoryRefresher
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.board.settings.GlobalSettingsScreen
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException
import com.valoser.futacha.shared.util.StateRef
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.CoroutineScope
import com.valoser.futacha.shared.mode.ExperienceProfileUiController

/** Same log tag as FutachaApp.kt: these pieces were part of FutachaAppContent. */
private const val TAG = "FutachaApp"

@Composable
internal fun FutachaCompatThreadDeepLinkHost(
    isAppUnlocked: Boolean,
    onPlatformThreadDeepLinkConsumed: (String) -> Unit,
    pendingCompatThreadDeepLinkRef: StateRef<String?>,
    profileController: ExperienceProfileUiController,
) {
    var pendingCompatThreadDeepLink by pendingCompatThreadDeepLinkRef
    pendingCompatThreadDeepLink?.takeIf { isAppUnlocked }?.let { raw ->
        AlertDialog(
            onDismissRequest = {
                pendingCompatThreadDeepLink = null
                onPlatformThreadDeepLinkConsumed(raw)
            },
            title = { Text("としあき(仮)モードで開く") },
            text = { Text("この板はふたちゃに登録されていません。としあき(仮)モードへ切り替えて開きますか？") },
            confirmButton = {
                TextButton(
                    enabled = !profileController.switchInProgress,
                    onClick = { profileController.requestSwitch(ExperienceProfile.TOSHIAKI_COMPAT) }
                ) { Text("切り替えて開く") }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingCompatThreadDeepLink = null
                    onPlatformThreadDeepLinkConsumed(raw)
                }) { Text("キャンセル") }
            }
        )
    }
}

@Composable
internal fun FutachaUnregisteredBoardHost(
    coroutineScope: CoroutineScope,
    isAppUnlocked: Boolean,
    pendingOpenAfterBoardAddRef: StateRef<Pair<ThreadHistoryEntry, ScreenMove>?>,
    screenMoves: ScreenMoves,
    stateStore: AppStateStore,
    threadDeepLinkErrorRef: StateRef<String?>,
    unregisteredBoardRequestRef: StateRef<FutachaUnregisteredBoardRequest?>,
) {
    var pendingOpenAfterBoardAdd by pendingOpenAfterBoardAddRef
    var threadDeepLinkError by threadDeepLinkErrorRef
    var unregisteredBoardRequest by unregisteredBoardRequestRef
    unregisteredBoardRequest?.takeIf { isAppUnlocked }?.let { request ->
        FutachaUnregisteredBoardDialog(request, onDismiss = { unregisteredBoardRequest = null }) { name, url, entry ->
            unregisteredBoardRequest = null
            // The open is asked for by this press: what the person goes to while the board is saved is not left.
            val move = screenMoves.sinceNow()
            coroutineScope.launch {
                val added = try {
                    // Whether it was added is read from the saved list below (a board already there counts too).
                    val _ = stateStore.updateBoards { boards -> addFutachaBoardIfMissing(boards, name, url) }
                    resolveHistoryEntrySelection(entry, stateStore.readBoards()) != null
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    false
                }
                if (added) pendingOpenAfterBoardAdd = entry to move
                else threadDeepLinkError = "板を追加できませんでした"
            }
        }
    }
}

@Composable
internal fun FutachaAiConfirmationHost(
    aiImportedHistoryRepository: SavedThreadRepository?,
    aiResultMessageRef: StateRef<String?>,
    appLock: FutachaAppLockHolder,
    compatibilityStore: ClassicStore?,
    cookieRepository: CookieRepository?,
    coroutineScope: CoroutineScope,
    effectiveAutoSavedThreadRepository: SavedThreadRepository?,
    enqueueAiScreenCommand: (FutachaAiCommand) -> Unit,
    handleAiOutcomeFn: suspend (FutachaAiCommandOutcome, Boolean) -> Unit,
    historyRefresher: HistoryRefresher,
    isAppUnlocked: Boolean,
    navigationStateRef: StateRef<FutachaNavigationState>,
    screenMoves: ScreenMoves,
    observedRuntimeState: FutachaObservedRuntimeState,
    pendingAiConfirmationRef: StateRef<FutachaAiConfirmationRequest?>,
    persistedBoards: List<BoardSummary>,
    persistedHistory: List<ThreadHistoryEntry>,
    stateStore: AppStateStore,
    updateNavigationState: (FutachaNavigationState) -> Unit,
) {
    // A confirmed command is the person's: it runs on lasting work, so closing the dialog never stops it half way.
    val aiLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    var aiResultMessage by aiResultMessageRef
    var navigationState by navigationStateRef
    var pendingAiConfirmation by pendingAiConfirmationRef
    suspend fun handleAiOutcome(outcome: FutachaAiCommandOutcome, suppressResultDialog: Boolean = false): Unit = handleAiOutcomeFn(outcome, suppressResultDialog)
    pendingAiConfirmation?.takeIf { isAppUnlocked }?.let { request ->
        fun dismissAiConfirmation() {
            pendingAiConfirmation = null
            aiResultMessage = "AI操作をキャンセルしました"
        }
        AlertDialog(
            onDismissRequest = { dismissAiConfirmation() },
            title = { Text(request.title) },
            text = { Text(request.message) },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (!appLock.isUnlocked) return@TextButton
                        val confirmedRequest = request
                        pendingAiConfirmation = null
                        // The person's confirmation is a move: the command moves the screen only while no later move
                        // was made (ScreenMoves).
                        val move = screenMoves.ask()
                        aiLastingWork.launch {
                            val outcome = runAiCommandTold(
                                TAG,
                                confirmedRequest.command,
                                failed = { message -> FutachaAiCommandOutcome.Failed(message) }
                            ) {
                                executeFutachaAiCommand(
                                    command = confirmedRequest.command,
                                    inputs = FutachaAiRouterInputs(
                                        stateStore = stateStore,
                                        boards = persistedBoards,
                                        history = persistedHistory,
                                        navigationState = navigationState,
                                        updateNavigationState = screenMoves.aiMover(move, updateNavigationState),
                                        historyRefresher = historyRefresher,
                                        savedThreadRepository = observedRuntimeState.activeSavedThreadsRepository,
                                        autoSavedThreadRepository = effectiveAutoSavedThreadRepository,
                                        isCookieManagementAvailable = cookieRepository != null,
                                        appVersion = observedRuntimeState.appVersion,
                                        isAiCommandEnabled = observedRuntimeState.isAiCommandEnabled,
                                        appLock = appLock,
                                        compatibilityStore = compatibilityStore,
                                        importedHistoryRepository = aiImportedHistoryRepository
                                    ),
                                    confirmedBy = confirmedRequest
                                )
                            }
                            val shouldForward = shouldForwardAiCommandToScreen(
                                confirmedRequest.command,
                                outcome
                            )
                            if (shouldForward) {
                                enqueueAiScreenCommand(confirmedRequest.command)
                            }
                            handleAiOutcome(outcome, suppressResultDialog = shouldForward)
                        }
                    }
                ) {
                    Text(request.confirmLabel)
                }
            },
            dismissButton = {
                TextButton(onClick = { dismissAiConfirmation() }) {
                    Text(request.dismissLabel)
                }
            }
        )
    }
}

@Composable
internal fun FutachaAiResultHost(
    aiResultMessageRef: StateRef<String?>,
    isAppUnlocked: Boolean,
) {
    var aiResultMessage by aiResultMessageRef
    aiResultMessage?.takeIf { isAppUnlocked }?.let { message ->
        AlertDialog(
            onDismissRequest = {
                aiResultMessage = null
            },
            title = { Text("AI操作") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = {
                    aiResultMessage = null
                }) {
                    Text("OK")
                }
            }
        )
    }
}

@Composable
internal fun FutachaAiGlobalSettingsHost(
    aiFileManagerPickerRequestRef: StateRef<Int>,
    effectiveAutoSavedThreadRepository: SavedThreadRepository?,
    fileSystem: FileSystem?,
    isAiGlobalSettingsVisibleRef: StateRef<Boolean>,
    isAppUnlocked: Boolean,
    persistedHistory: List<ThreadHistoryEntry>,
    screenBindings: FutachaScreenBindingsBundle,
) {
    var aiFileManagerPickerRequest by aiFileManagerPickerRequestRef
    var isAiGlobalSettingsVisible by isAiGlobalSettingsVisibleRef
    if (isAiGlobalSettingsVisible && isAppUnlocked) {
        GlobalSettingsScreen(
            onBack = {
                isAiGlobalSettingsVisible = false
                aiFileManagerPickerRequest = 0
            },
            preferencesState = screenBindings.screenPreferencesState,
            preferencesCallbacks = screenBindings.screenPreferencesCallbacks,
            historyEntries = persistedHistory,
            fileSystem = fileSystem,
            autoSavedThreadRepository = effectiveAutoSavedThreadRepository,
            openFileManagerPickerRequest = aiFileManagerPickerRequest,
            onFileManagerPickerRequestTaken = { aiFileManagerPickerRequest = 0 }
        )
    }
}
