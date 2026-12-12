@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.site.CanonicalThreadUrl
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicHost
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadOrigin
import com.valoser.futacha.shared.classic.ClassicEvent
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicWorkspaceState
import com.valoser.futacha.shared.classic.ClassicDrawerPage
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.classic.classicNgRuleId
import com.valoser.futacha.shared.classic.toModernThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.clearHistory
import com.valoser.futacha.shared.ui.dismissHistoryEntries
import com.valoser.futacha.shared.ui.findModernHistoryEntriesFor
import com.valoser.futacha.shared.classic.ClassicWatcherRepository
import com.valoser.futacha.shared.classic.message
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.requiresConfirmation
import com.valoser.futacha.shared.ai.boardUrlParameter
import com.valoser.futacha.shared.ai.threadIdParameter
import com.valoser.futacha.shared.ai.wordParameter
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlin.time.Clock
import com.valoser.futacha.shared.ui.FutachaAppLockHolder
import com.valoser.futacha.shared.util.StateRef

internal fun runToshiakiPlatformAiCommand(
    command: FutachaAiCommand, confirmed: Boolean,
    appLock: FutachaAppLockHolder,
    boardsRef: StateRef<List<ClassicBoard>>,
    catalogAiSlot: ToshiakiAiScreenCommandSlot,
    compatibilityHistoryRefresh: (suspend () -> Result<String>)?,
    currentPlatformAiTab: () -> ClassicTab?,
    appDialogs: ToshiakiAppDialogState,
    deliverPlatformAiThreadCommand: (FutachaAiCommand, FutachaAiAction) -> Unit,
    dispatchFn: (ClassicEvent, Boolean) -> Unit,
    historiesRef: StateRef<List<ClassicHistoryEntry>>,
    historyAutoSavedThreadRepository: SavedThreadRepository?,
    importedHistoryRepository: SavedThreadRepository?,
    launchStoreSafelyFn: (String, String?, suspend () -> Unit) -> Job,
    mixOverlayIdRef: StateRef<String?>,
    openCanonicalThreadFn: (CanonicalThreadUrl, ClassicBoard, ClassicThreadOrigin, String?, Boolean, (() -> Unit)?) -> Unit,
    platformAiHistoryRefresh: ToshiakiJobSlot,
    preferencesRef: StateRef<Map<String, String>>,
    savedThreadRepository: SavedThreadRepository?,
    stateRef: StateRef<ClassicWorkspaceState>,
    stateStore: AppStateStore?,
    store: ClassicStore,
    appNavigation: ToshiakiAppNavigationState,
) {
    var boards by boardsRef
    var deepLinkError by appDialogs.deepLinkErrorState
    fun dispatch(requested: ClassicEvent, keepMixReturn: Boolean = false) = dispatchFn(requested, keepMixReturn)
    var histories by historiesRef
    fun launchStoreSafely(operation: String, userMessage: String? = null, block: suspend () -> Unit): Job = launchStoreSafelyFn(operation, userMessage, block)
    var mixOverlayId by mixOverlayIdRef
    fun openCanonicalThread(parsed: CanonicalThreadUrl, board: ClassicBoard, origin: ClassicThreadOrigin = ClassicThreadOrigin.DEEP_LINK, title: String? = null, keepMixReturn: Boolean = false, onOpened: (() -> Unit)? = null) = openCanonicalThreadFn(parsed, board, origin, title, keepMixReturn, onOpened)
    var pendingPlatformAiConfirmation by appDialogs.pendingPlatformAiConfirmationState
    var pendingUnregisteredDeepLink by appDialogs.pendingUnregisteredDeepLinkState
    var platformAiFeedback by appDialogs.platformAiFeedbackState
    var preferences by preferencesRef
    var state by stateRef
    var toolbarRefreshToken by appNavigation.toolbarRefreshTokenState

    if (!appLock.isUnlocked) return
    if (com.valoser.futacha.shared.site.MixAvailability.enabled && mixOverlayId != null && state.host == ClassicHost.Main) {
        deepLinkError = com.valoser.futacha.shared.mix.MIX_AI_REFUSED
        return
    }
    if (command.requiresConfirmation() && !confirmed) {
        if (shouldShowCompatPlatformAiConfirmation(pendingPlatformAiConfirmation)) {
            pendingPlatformAiConfirmation = command
        }
        return
    }
    when (command.action) {
        FutachaAiAction.OpenBoardList -> dispatch(ClassicEvent.OpenHost(ClassicHost.Main))
        FutachaAiAction.OpenBoard, FutachaAiAction.SearchAndOpenBoard -> {
            val board = resolvePlatformAiBoard(command, state, boards)
            if (board == null) deepLinkError = "対象板を特定できませんでした"
            else dispatch(ClassicEvent.OpenCatalog(board.key))
        }
        FutachaAiAction.OpenThread, FutachaAiAction.OpenThreadFromUrl -> {
            val target = resolvePlatformAiThread(command, state, boards)
            val rejection = toshiakiPlatformAiThreadUrlRejection(command)
            if (rejection != null) deepLinkError = rejection
            else if (target == null) deepLinkError = "対象スレを特定できませんでした"
            else if (toshiakiPlatformAiNeedsBoardConsent(target.second, boards)) {
                pendingUnregisteredDeepLink = ToshiakiUnregisteredThreadRequest(target.first.canonicalUrl, target.first)
            } else openCanonicalThread(target.first, target.second)
        }
        FutachaAiAction.OpenThreadExternally -> deliverPlatformAiThreadCommand(command, command.action)
        FutachaAiAction.SaveThread -> deliverPlatformAiThreadCommand(command, FutachaAiAction.SaveCurrentThread)
        FutachaAiAction.OpenHistoryDrawer -> dispatch(ClassicEvent.OpenDrawer(ClassicDrawerPage.HISTORY))
        FutachaAiAction.RefreshHistory -> {
            val refresh = compatibilityHistoryRefresh
            if (refresh == null) {
                deepLinkError = "履歴更新サービスを利用できません"
            } else if (!platformAiHistoryRefresh.isActive) {
                // Coalesced like FutachaApp: a repeated command while one runs is dropped.
                platformAiHistoryRefresh.job = launchStoreSafely("AI command", "操作に失敗しました") {
                    refresh()
                        .onSuccess { message -> platformAiFeedback = message }
                        .onFailure { failure ->
                            deepLinkError = "履歴を更新できませんでした: ${failure.message.orEmpty()}"
                        }
                }
            }
        }
        FutachaAiAction.OpenSavedThreads -> dispatch(ClassicEvent.OpenHost(ClassicHost.SavedThreads(state.host)))
        FutachaAiAction.OpenGlobalSettings,
        FutachaAiAction.OpenVersionInfo,
        FutachaAiAction.OpenCookieManagement,
        FutachaAiAction.OpenFileManagerSettings -> dispatch(ClassicEvent.OpenHost(ClassicHost.Settings(origin = state.host)))
        FutachaAiAction.OpenCatalogSettings,
        FutachaAiAction.OpenCatalogDisplaySettings,
        FutachaAiAction.OpenNgManagement,
        FutachaAiAction.OpenWatchWords -> {
            val board = resolvePlatformAiBoard(command, state, boards)
            if (board == null) deepLinkError = "対象板を特定できませんでした"
            else dispatch(ClassicEvent.OpenHost(ClassicHost.Settings(path = "catalog", origin = ClassicHost.Catalog(board.key))))
        }
        FutachaAiAction.OpenThreadSettings -> dispatch(ClassicEvent.OpenHost(ClassicHost.Settings(path = "thread", origin = state.host)))
        FutachaAiAction.DraftThread -> {
            val board = resolvePlatformAiBoard(command, state, boards)
            if (board == null) deepLinkError = "対象板を特定できませんでした"
            else dispatch(ClassicEvent.OpenHost(ClassicHost.PostBuild(board.key)))
        }
        // DraftReply, RefreshCurrentThread and OpenGallery are thread
        // commands: delivered to the named (or shown) thread's screen (C4-6).
        in TOSHIAKI_THREAD_PLATFORM_AI_ACTIONS -> deliverPlatformAiThreadCommand(command, command.action)
        FutachaAiAction.RefreshCurrentBoard,
        FutachaAiAction.RefreshCatalog -> {
            val board = resolvePlatformAiBoard(command, state, boards)
            if (board == null) deepLinkError = "対象板を特定できませんでした"
            else {
                toolbarRefreshToken += 1L
                // The catalog reads itself again as a manual refresh (L37).
                catalogAiSlot.forward(command)
                dispatch(ClassicEvent.OpenCatalog(board.key))
            }
        }
        FutachaAiAction.ScrollCatalogToTop,
        FutachaAiAction.StartCatalogSearch,
        FutachaAiAction.SearchCatalog,
        FutachaAiAction.OpenBoardExternally -> {
            val board = resolvePlatformAiBoard(command, state, boards)
            if (board == null) deepLinkError = "対象板を特定できませんでした"
            else {
                catalogAiSlot.forward(command)
                dispatch(ClassicEvent.OpenCatalog(board.key))
            }
        }
        FutachaAiAction.EnablePrivacyFilter -> launchStoreSafely("AI command", "操作に失敗しました") { stateStore?.setPrivacyFilterEnabled(true) }
        FutachaAiAction.DisablePrivacyFilter -> launchStoreSafely("AI command", "操作に失敗しました") { stateStore?.setPrivacyFilterEnabled(false) }
        FutachaAiAction.EnableBackgroundRefresh -> launchStoreSafely("AI command", "操作に失敗しました") { stateStore?.setBackgroundRefreshEnabled(true) }
        FutachaAiAction.DisableBackgroundRefresh -> launchStoreSafely("AI command", "操作に失敗しました") { stateStore?.setBackgroundRefreshEnabled(false) }
        FutachaAiAction.EnableThreadSummaryMode -> launchStoreSafely("AI command", "操作に失敗しました") { stateStore?.setThreadSummaryModeEnabled(true) }
        FutachaAiAction.DisableThreadSummaryMode -> launchStoreSafely("AI command", "操作に失敗しました") { stateStore?.setThreadSummaryModeEnabled(false) }
        FutachaAiAction.EnableAiPostFilter -> launchStoreSafely("AI command", "操作に失敗しました") { stateStore?.setAiPostFilterEnabled(true) }
        FutachaAiAction.DisableAiPostFilter -> launchStoreSafely("AI command", "操作に失敗しました") { stateStore?.setAiPostFilterEnabled(false) }
        FutachaAiAction.SetCatalogMode -> {
            val board = resolvePlatformAiBoard(command, state, boards)
            val sort = resolvePlatformAiCatalogSort(command)
            when {
                board == null -> deepLinkError = "対象板を特定できませんでした"
                sort == null -> deepLinkError = "カタログモードを特定できませんでした"
                else -> launchStoreSafely("AI command", "操作に失敗しました") {
                    saveCompatCatalogSortChoice(store, board.key, sort)
                    // The catalog on screen already read its order: it is told to change and read again, as when
                    // the order is chosen there (re-audit L15: the order was stored and the screen stayed as it was).
                    if (state.catalogHostBoardKey == board.key) catalogAiSlot.forward(command)
                    dispatch(ClassicEvent.OpenCatalog(board.key))
                }
            }
        }
        FutachaAiAction.AddWatchWord -> {
            val word = command.wordParameter()
            if (word.isNullOrBlank()) deepLinkError = "追加する監視ワードを指定してください"
            else launchStoreSafely("AI command", "操作に失敗しました") {
                val existing = com.valoser.futacha.shared.classic.classicWatchRules(preferences)
                ClassicWatcherRepository(store).saveRules(
                    (existing + com.valoser.futacha.shared.classic.ClassicWatchRule(word.trim())).distinct()
                )
            }
        }
        FutachaAiAction.AddNgWord,
        FutachaAiAction.AddNgHeader -> {
            val value = if (command.action == FutachaAiAction.AddNgHeader) {
                command.parameter("header") ?: command.wordParameter()
            } else {
                command.wordParameter()
            }?.normalizeCompatNgValue()
            if (value.isNullOrBlank()) {
                deepLinkError = if (command.action == FutachaAiAction.AddNgHeader) {
                    "追加するNGヘッダーを指定してください"
                } else {
                    "追加するNGワードを指定してください"
                }
            } else {
                val kind = if (command.action == FutachaAiAction.AddNgHeader) {
                    ClassicNgKind.THREAD_REFUSE
                } else {
                    ClassicNgKind.THREAD_WORD
                }
                launchStoreSafely("AI command", "操作に失敗しました") {
                    val added = store.upsertNgRule(
                        ClassicNgRule(
                            id = classicNgRuleId(kind, "*", value),
                            kind = kind,
                            scopeKey = "*",
                            normalizedValue = value,
                            createdAtEpochMillis = Clock.System.now().toEpochMilliseconds()
                        )
                    )
                    if (!added) deepLinkError = "NGルールを保存できませんでした"
                }
            }
        }
        FutachaAiAction.ClearHistory -> launchStoreSafely("AI command", "操作に失敗しました") {
            val modernStore = stateStore
            if (modernStore != null) {
                clearHistory(
                    stateStore = modernStore,
                    autoSavedThreadRepository = historyAutoSavedThreadRepository,
                    importedHistoryRepository = importedHistoryRepository,
                    compatibilityStore = store,
                    onSkippedThreadsCleared = {},
                    onAutoSavedThreadDeleteFailure = { failure ->
                        Logger.e("CompatibilityApp", "AI history payload purge failed", failure)
                    }
                )
            } else {
                store.clearHistory()
                listOfNotNull(historyAutoSavedThreadRepository, importedHistoryRepository)
                    .distinct()
                    .forEach { repository ->
                        repository.purgeAllStorage().exceptionOrNull()?.let { failure ->
                            Logger.e("CompatibilityApp", "AI history payload purge failed", failure)
                        }
                    }
            }
        }
        FutachaAiAction.DeleteHistoryEntry -> {
            val target = resolvePlatformAiThread(command, state, boards)
            if (target == null) deepLinkError = "削除する履歴を特定できませんでした"
            else launchStoreSafely("AI command", "操作に失敗しました") {
                val compatibilityEntry = histories.firstOrNull { entry ->
                    entry.canonicalUrl == target.first.canonicalUrl
                }
                if (compatibilityEntry == null) {
                    deepLinkError = "削除する履歴を特定できませんでした"
                    return@launchStoreSafely
                }
                val modernStore = stateStore
                // Searched off the main thread (L44).
                // Every AppState row of that thread (audit F7): the AppState history can hold it under two board ids.
                val modernEntries = modernStore?.history?.first()
                    ?.let { history -> findModernHistoryEntriesFor(history, compatibilityEntry.canonicalUrl) }
                    .orEmpty().ifEmpty { listOfNotNull(compatibilityEntry.toModernThreadHistoryEntry()) }
                if (modernStore != null && modernEntries.isNotEmpty()) {
                    dismissHistoryEntries(
                        stateStore = modernStore,
                        autoSavedThreadRepository = historyAutoSavedThreadRepository,
                        importedHistoryRepository = importedHistoryRepository,
                        compatibilityStore = store,
                        entries = modernEntries,
                        onAutoSavedThreadDeleteFailure = { failure ->
                            Logger.e("CompatibilityApp", "AI history payload deletion failed", failure)
                        }
                    )
                } else {
                    store.deleteHistory(compatibilityEntry.canonicalUrl)
                    listOfNotNull(historyAutoSavedThreadRepository, importedHistoryRepository)
                        .distinct()
                        .forEach { repository ->
                            repository.purgeThreadStorage(
                                threadId = compatibilityEntry.threadNo,
                                boardId = compatibilityEntry.boardKey
                            ).exceptionOrNull()?.let { failure ->
                                Logger.e("CompatibilityApp", "AI history payload deletion failed", failure)
                            }
                        }
                }
            }
        }
        FutachaAiAction.DeleteSavedThread -> {
            val repository = savedThreadRepository
            if (repository == null) {
                deepLinkError = "保存済みスレの保存先を利用できません"
            } else {
                val active = currentPlatformAiTab()
                val requestedThread = command.threadIdParameter() ?: active?.threadNo
                val requestedBoard = resolvePlatformAiBoard(command, state, boards)?.key ?: active?.boardKey
                launchStoreSafely("AI command", "操作に失敗しました") {
                    val matches = repository.getAllThreads().filter { saved ->
                        (requestedThread == null || saved.threadId == requestedThread) &&
                            (requestedBoard == null || saved.boardId.equals(requestedBoard, ignoreCase = true))
                    }
                    when (matches.size) {
                        0 -> deepLinkError = "削除する保存済みスレを特定できませんでした"
                        1 -> repository.deleteThread(matches.single().threadId, matches.single().boardId)
                            .onFailure { failure ->
                                deepLinkError = "保存済みスレを削除できませんでした: ${failure.message.orEmpty()}"
                            }
                        else -> deepLinkError = "同じ条件の保存済みスレが複数あります。板も指定してください"
                    }
                }
            }
        }
        FutachaAiAction.ClearSavedThreads -> {
            val repository = savedThreadRepository
            if (repository == null) deepLinkError = "保存済みスレの保存先を利用できません"
            else launchStoreSafely("AI command", "操作に失敗しました") {
                repository.deleteAllThreads().onFailure { failure ->
                    deepLinkError = "保存済みスレを全削除できませんでした: ${failure.message.orEmpty()}"
                }
            }
        }
        FutachaAiAction.AddBoard -> {
            val url = command.boardUrlParameter()
            val canonical = url?.let(::canonicalizeBoardUrl)
            if (canonical == null) {
                deepLinkError = "追加する板URLを解釈できませんでした"
            } else if (boards.any { it.canonicalUrl.equals(canonical, ignoreCase = true) }) {
                deepLinkError = "その板はすでに追加されています"
            } else {
                val name = command.parameter("name", "board", "title", "label")
                    ?.takeIf { it.isNotBlank() }
                    // The canonical URL ends with '/', which left the name empty.
                    ?: toshiakiPlatformAiDefaultBoardName(canonical)
                launchStoreSafely("AI command", "操作に失敗しました") {
                    store.upsertBoard(
                        ClassicBoard(
                            key = compatBoardKey(canonical),
                            name = name,
                            canonicalUrl = canonical,
                            originalUrl = url,
                            sortOrder = boards.size
                        )
                    )
                }
            }
        }
        FutachaAiAction.DeleteBoard -> {
            val board = resolvePlatformAiBoard(command, state, boards)
            if (board == null) deepLinkError = "削除する板を特定できませんでした"
            else launchStoreSafely("AI command", "操作に失敗しました") {
                store.deleteBoard(board.key)
                if ((state.host as? ClassicHost.Catalog)?.boardKey == board.key) {
                    dispatch(ClassicEvent.OpenHost(ClassicHost.Main))
                }
            }
        }
        else -> {
            // Every remaining action has an equivalent visible destination
            // in the compatibility workspace. Keep the command explicit
            // instead of silently consuming it while that destination
            // performs its own confirmation or user-initiated operation.
            deepLinkError = "${command.action.label} は対象画面を開いてから実行してください"
        }
    }

}
