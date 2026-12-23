package com.valoser.futacha.shared.ui.board.catalog

import androidx.compose.material3.DrawerState
import androidx.compose.material3.SnackbarHostState
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.CatalogPageContent
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.network.ArchiveSearchScope
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.state.AppStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.serialization.json.Json
import com.valoser.futacha.shared.ui.board.httpClient
import com.valoser.futacha.shared.ui.board.onHistoryCleared
import com.valoser.futacha.shared.ui.board.onHistoryEntrySelected
import com.valoser.futacha.shared.ui.board.onHistoryExport
import com.valoser.futacha.shared.ui.board.onHistoryExportSelected
import com.valoser.futacha.shared.ui.board.onHistoryExportThenClear
import com.valoser.futacha.shared.ui.board.onHistoryImport
import com.valoser.futacha.shared.ui.board.onHistoryImportSelected
import com.valoser.futacha.shared.ui.board.onHistoryLoadImportPreview
import com.valoser.futacha.shared.ui.board.onHistoryRefresh
import com.valoser.futacha.shared.ui.board.showPostingFailureSnackbar
import com.valoser.futacha.shared.ui.board.stateStore
import com.valoser.futacha.shared.ui.board.CreateThreadDraft

internal data class CatalogScreenRuntimeBindingsBundle(
    val executionBindings: CatalogExecutionBindings,
    val initialLoadBindings: CatalogInitialLoadBindings,
    val createThreadBindings: CatalogCreateThreadBindings,
    val historyDrawerCallbacks: CatalogHistoryDrawerCallbacks,
    val topBarCallbacks: CatalogTopBarCallbacks,
    val navigationCallbacks: CatalogNavigationCallbacks
)

internal fun buildCatalogScreenRuntimeBindingsBundle(
    coroutineScope: CoroutineScope,
    lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    drawerState: DrawerState,
    currentBoard: () -> BoardSummary?,
    stateStore: AppStateStore?,
    currentCatalogMode: () -> CatalogMode,
    currentCatalogLoadGeneration: () -> Long,
    setCatalogLoadGeneration: (Long) -> Unit,
    currentCatalogLoadJob: () -> Job?,
    setCatalogLoadJob: (Job?) -> Unit,
    currentIsRefreshing: () -> Boolean,
    setIsRefreshing: (Boolean) -> Unit,
    setCatalogUiState: (CatalogUiState) -> Unit,
    currentCatalogUiState: () -> CatalogUiState? = { null },
    setLastCatalogItems: (List<CatalogItem>) -> Unit,
    loadCatalogItems: CatalogLoadItems,
    activeRepository: BoardRepository,
    currentCreateThreadDraft: () -> CreateThreadDraft,
    currentCreateThreadImage: () -> com.valoser.futacha.shared.util.SanitizedAttachment?,
    currentCreateThreadPendingImage: () -> com.valoser.futacha.shared.util.ImageData?,
    currentIsCreateThreadSubmitting: () -> Boolean,
    setIsCreateThreadSubmitting: (Boolean) -> Unit,
    setCreateThreadSendAttempt: (com.valoser.futacha.shared.ui.board.FutachaSendAttempt?) -> Unit,
    createThreadSendRecord: com.valoser.futacha.shared.ui.board.FutachaSendRecord,
    setCreateThreadDraft: (CreateThreadDraft) -> Unit,
    setCreateThreadImage: (com.valoser.futacha.shared.util.SanitizedAttachment?) -> Unit,
    setCreateThreadPendingImage: (com.valoser.futacha.shared.util.ImageData?) -> Unit,
    setShowCreateThreadDialog: (Boolean) -> Unit,
    updateLastUsedDeleteKey: (String) -> Unit,
    snackbarHostState: SnackbarHostState,
    showSnackbar: suspend (String) -> Unit,
    onOpenCookieManager: (() -> Unit)?,
    currentIsHistoryRefreshing: () -> Boolean,
    setIsHistoryRefreshing: (Boolean) -> Unit,
    onHistoryRefresh: suspend () -> Unit,
    onHistoryExport: suspend () -> String = { "" },
    onHistoryExportThenClear: suspend () -> String = { "" },
    onHistoryExportSelected: suspend (List<ThreadHistoryEntry>) -> String = { "" },
    onHistoryLoadImportPreview: suspend () -> com.valoser.futacha.shared.ui.FutachaHistoryArchivePreview? = { null },
    onHistoryImport: suspend () -> String = { "" },
    onHistoryImportSelected: suspend (Set<String>) -> String = { "" },
    currentPastSearchRuntimeState: () -> CatalogPastSearchRuntimeState,
    setPastSearchRuntimeState: (CatalogPastSearchRuntimeState) -> Unit,
    httpClient: com.valoser.futacha.shared.network.http.FutachaHttp?,
    archiveSearchJson: Json,
    onHistoryEntrySelected: (ThreadHistoryEntry) -> Unit,
    onBack: () -> Unit,
    onHistoryCleared: () -> Unit,
    onShowGlobalSettings: () -> Unit,
    setSearchQuery: (String) -> Unit,
    setSearchActive: (Boolean) -> Unit,
    persistCatalogMode: (CatalogMode) -> Unit,
    lastUsedDeleteKey: String,
    currentCreateThreadPassword: () -> String,
    setCreateThreadPassword: (String) -> Unit,
    scrollCatalogToTop: () -> Unit,
    isPastThreadSearchNoticeHidden: () -> Boolean,
    setShowPastThreadSearchNoticeDialog: (Boolean) -> Unit,
    setShowPastThreadSearchDialog: (Boolean) -> Unit,
    setShowModeDialog: (Boolean) -> Unit,
    setShowSettingsMenu: (Boolean) -> Unit,
    onThreadCreated: () -> Unit = {}
): CatalogScreenRuntimeBindingsBundle {
    val executionBindings = buildCatalogExecutionBindings(
        coroutineScope = coroutineScope,
        currentIsHistoryRefreshing = currentIsHistoryRefreshing,
        setIsHistoryRefreshing = setIsHistoryRefreshing,
        onHistoryRefresh = onHistoryRefresh,
        showSnackbar = showSnackbar,
        currentBoard = currentBoard,
        currentCatalogMode = currentCatalogMode,
        currentIsRefreshing = currentIsRefreshing,
        currentCatalogLoadGeneration = currentCatalogLoadGeneration,
        setCatalogLoadGeneration = setCatalogLoadGeneration,
        setIsRefreshing = setIsRefreshing,
        currentCatalogLoadJob = currentCatalogLoadJob,
        setCatalogLoadJob = setCatalogLoadJob,
        setCatalogUiState = setCatalogUiState,
        currentCatalogUiState = currentCatalogUiState,
        setLastCatalogItems = setLastCatalogItems,
        loadCatalogItems = loadCatalogItems,
        currentPastSearchRuntimeState = currentPastSearchRuntimeState,
        setPastSearchRuntimeState = setPastSearchRuntimeState,
        httpClient = httpClient,
        archiveSearchJson = archiveSearchJson
    )
    return CatalogScreenRuntimeBindingsBundle(
        executionBindings = executionBindings,
        initialLoadBindings = buildCatalogInitialLoadBindings(
            coroutineScope = coroutineScope,
            currentBoard = currentBoard,
            currentCatalogMode = currentCatalogMode,
            currentCatalogLoadGeneration = currentCatalogLoadGeneration,
            setCatalogLoadGeneration = setCatalogLoadGeneration,
            currentCatalogLoadJob = currentCatalogLoadJob,
            setCatalogLoadJob = setCatalogLoadJob,
            setIsRefreshing = setIsRefreshing,
            setCatalogUiState = setCatalogUiState,
            setLastCatalogItems = setLastCatalogItems,
            loadCatalogItems = loadCatalogItems,
            showSnackbar = showSnackbar
        ),
        createThreadBindings = buildCatalogCreateThreadBindings(
            coroutineScope = coroutineScope,
            lastingWork = lastingWork,
            activeRepository = activeRepository,
            currentBoard = currentBoard,
            stateStore = stateStore,
            currentDraft = currentCreateThreadDraft,
            currentImage = currentCreateThreadImage,
            currentPendingImage = currentCreateThreadPendingImage,
            currentIsSubmitting = currentIsCreateThreadSubmitting,
            setIsSubmitting = setIsCreateThreadSubmitting,
            setSendAttempt = setCreateThreadSendAttempt,
            sendRecord = createThreadSendRecord,
            setCreateThreadDraft = setCreateThreadDraft,
            setCreateThreadImage = setCreateThreadImage,
            setCreateThreadPendingImage = setCreateThreadPendingImage,
            setShowCreateThreadDialog = setShowCreateThreadDialog,
            updateLastUsedDeleteKey = updateLastUsedDeleteKey,
            showSnackbar = showSnackbar,
            showCreateThreadFailure = { error ->
                showPostingFailureSnackbar(
                    snackbarHostState = snackbarHostState,
                    message = buildCreateThreadFailureMessage(error),
                    error = error,
                    onOpenCookieManager = onOpenCookieManager
                )
            },
            // Only the refresh after a created thread goes through here.
            performRefresh = { onThreadCreated(); executionBindings.performRefresh() }
        ),
        historyDrawerCallbacks = buildCatalogHistoryDrawerCallbacks(
            coroutineScope = coroutineScope,
            lastingWork = lastingWork,
            drawerState = drawerState,
            onHistoryEntrySelected = onHistoryEntrySelected,
            onBack = onBack,
            onRefreshClick = executionBindings.handleHistoryRefresh,
            onHistoryExport = onHistoryExport,
            onHistoryExportThenClear = onHistoryExportThenClear,
            onHistoryExportSelected = onHistoryExportSelected,
            onHistoryLoadImportPreview = onHistoryLoadImportPreview,
            onHistoryImport = onHistoryImport,
            onHistoryImportSelected = onHistoryImportSelected,
            onHistoryCleared = onHistoryCleared,
            showSnackbar = showSnackbar,
            onShowGlobalSettings = onShowGlobalSettings
        ),
        topBarCallbacks = buildCatalogTopBarCallbacks(
            coroutineScope = coroutineScope,
            drawerState = drawerState,
            setSearchQuery = setSearchQuery,
            setSearchActive = setSearchActive,
            persistCatalogMode = persistCatalogMode,
            onShowGlobalSettings = onShowGlobalSettings,
            showSnackbar = showSnackbar
        ),
        navigationCallbacks = buildCatalogNavigationCallbacks(
            lastUsedDeleteKey = lastUsedDeleteKey,
            currentCreateThreadPassword = currentCreateThreadPassword,
            setCreateThreadPassword = setCreateThreadPassword,
            setShowCreateThreadDialog = setShowCreateThreadDialog,
            scrollCatalogToTop = scrollCatalogToTop,
            performRefresh = executionBindings.performRefresh,
            isPastThreadSearchNoticeHidden = isPastThreadSearchNoticeHidden,
            setShowPastThreadSearchNoticeDialog = setShowPastThreadSearchNoticeDialog,
            setShowPastThreadSearchDialog = setShowPastThreadSearchDialog,
            setShowModeDialog = setShowModeDialog,
            setShowSettingsMenu = setShowSettingsMenu
        )
    )
}
