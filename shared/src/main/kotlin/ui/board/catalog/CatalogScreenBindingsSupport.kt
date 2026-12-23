package com.valoser.futacha.shared.ui.board.catalog

import androidx.compose.material3.DrawerState
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.CatalogNavEntryId
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.network.ArchiveSearchItem
import com.valoser.futacha.shared.state.AppStateStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.ui.board.boards.buildBoardManagementHistoryArchiveFailureMessage
import com.valoser.futacha.shared.ui.board.dismissPastThreadSearchSheet
import com.valoser.futacha.shared.ui.board.onHistoryCleared
import com.valoser.futacha.shared.ui.board.onHistoryEntrySelected
import com.valoser.futacha.shared.ui.board.onHistoryExport
import com.valoser.futacha.shared.ui.board.onHistoryExportSelected
import com.valoser.futacha.shared.ui.board.onHistoryExportThenClear
import com.valoser.futacha.shared.ui.board.onHistoryImport
import com.valoser.futacha.shared.ui.board.onHistoryImportSelected
import com.valoser.futacha.shared.ui.board.onHistoryLoadImportPreview
import com.valoser.futacha.shared.ui.board.selectPastThreadSearchItem
import com.valoser.futacha.shared.ui.board.stateStore

internal fun buildCatalogMockMenuMessage(action: CatalogMenuAction): String {
    return "${action.label} はモックでのみ動作です"
}

internal data class CatalogHistoryDrawerCallbacks(
    val onHistoryEntrySelected: (ThreadHistoryEntry) -> Unit,
    val onBoardClick: () -> Unit,
    val onRefreshClick: () -> Unit,
    val onBatchDeleteClick: () -> Unit,
    val onExportClick: () -> Unit = {},
    val onExportThenClearClick: () -> Unit = {},
    val onExportSelectedClick: (List<ThreadHistoryEntry>) -> Unit = {},
    val onLoadImportPreview: suspend () -> com.valoser.futacha.shared.ui.FutachaHistoryArchivePreview? = { null },
    val onImportClick: () -> Unit = {},
    val onImportSelectedClick: (Set<String>) -> Unit = {},
    val onSettingsClick: () -> Unit
)

internal fun buildCatalogHistoryDrawerCallbacks(
    coroutineScope: CoroutineScope,
    /** Exports and imports run here: they go on to their end when the catalog is left. */
    lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    drawerState: DrawerState,
    onHistoryEntrySelected: (ThreadHistoryEntry) -> Unit,
    onBack: () -> Unit,
    onRefreshClick: () -> Unit,
    @com.valoser.futacha.shared.util.OutlivesTheScreen onHistoryExport: suspend () -> String,
    @com.valoser.futacha.shared.util.OutlivesTheScreen onHistoryExportThenClear: suspend () -> String = { "" },
    @com.valoser.futacha.shared.util.OutlivesTheScreen onHistoryExportSelected: suspend (List<ThreadHistoryEntry>) -> String = { "" },
    onHistoryLoadImportPreview: suspend () -> com.valoser.futacha.shared.ui.FutachaHistoryArchivePreview? = { null },
    @com.valoser.futacha.shared.util.OutlivesTheScreen onHistoryImport: suspend () -> String,
    @com.valoser.futacha.shared.util.OutlivesTheScreen onHistoryImportSelected: suspend (Set<String>) -> String = { "" },
    onHistoryCleared: () -> Unit,
    showSnackbar: suspend (String) -> Unit,
    onShowGlobalSettings: () -> Unit
): CatalogHistoryDrawerCallbacks {
    return CatalogHistoryDrawerCallbacks(
        onHistoryEntrySelected = { entry ->
            coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
                com.valoser.futacha.shared.util.moveDrawerUnlessHeld { drawerState.close() }
                onHistoryEntrySelected(entry)
            }
        },
        onBoardClick = {
            coroutineScope.launch {
                com.valoser.futacha.shared.util.moveDrawerUnlessHeld { drawerState.close() }
                onBack()
            }
        },
        onRefreshClick = {
            onRefreshClick()
        },
        onExportClick = {
            lastingWork.launch {
                try {
                    val message = onHistoryExport()
                    if (message.isNotBlank()) {
                        showSnackbar(message)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showSnackbar(buildBoardManagementHistoryArchiveFailureMessage("エクスポート", e))
                }
            }
        },
        onExportThenClearClick = {
            lastingWork.launch {
                try {
                    val message = onHistoryExportThenClear()
                    if (message.isNotBlank()) {
                        showSnackbar(message)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showSnackbar(buildBoardManagementHistoryArchiveFailureMessage("エクスポート後の削除", e))
                }
            }
        },
        onExportSelectedClick = { selectedEntries ->
            lastingWork.launch {
                try {
                    val message = onHistoryExportSelected(selectedEntries)
                    if (message.isNotBlank()) {
                        showSnackbar(message)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showSnackbar(buildBoardManagementHistoryArchiveFailureMessage("エクスポート", e))
                }
            }
        },
        onLoadImportPreview = {
            onHistoryLoadImportPreview()
        },
        onImportClick = {
            lastingWork.launch {
                try {
                    val message = onHistoryImport()
                    if (message.isNotBlank()) {
                        showSnackbar(message)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showSnackbar(buildBoardManagementHistoryArchiveFailureMessage("インポート", e))
                }
            }
        },
        onImportSelectedClick = { selectedSnapshotIds ->
            lastingWork.launch {
                try {
                    val message = onHistoryImportSelected(selectedSnapshotIds)
                    if (message.isNotBlank()) {
                        showSnackbar(message)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showSnackbar(buildBoardManagementHistoryArchiveFailureMessage("インポート", e))
                }
            }
        },
        onBatchDeleteClick = {
            // The clear tells its own result once it ended.
            onHistoryCleared()
            coroutineScope.launch { drawerState.close() }
        },
        onSettingsClick = {
            coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
                com.valoser.futacha.shared.util.moveDrawerUnlessHeld { drawerState.close() }
                onShowGlobalSettings()
            }
        }
    )
}

internal data class CatalogTopBarCallbacks(
    val onSearchQueryChange: (String) -> Unit,
    val onSearchActiveChange: (Boolean) -> Unit,
    val onNavigationClick: () -> Unit,
    val onModeSelected: (CatalogMode) -> Unit,
    val onMenuAction: (CatalogMenuAction) -> Unit
)

internal fun buildCatalogTopBarCallbacks(
    coroutineScope: CoroutineScope,
    drawerState: DrawerState,
    setSearchQuery: (String) -> Unit,
    setSearchActive: (Boolean) -> Unit,
    persistCatalogMode: (CatalogMode) -> Unit,
    onShowGlobalSettings: () -> Unit,
    showSnackbar: suspend (String) -> Unit
): CatalogTopBarCallbacks {
    return CatalogTopBarCallbacks(
        onSearchQueryChange = { query ->
            setSearchQuery(query)
        },
        onSearchActiveChange = { active ->
            setSearchActive(active)
            if (!active) {
                setSearchQuery("")
            }
        },
        onNavigationClick = {
            coroutineScope.launch { drawerState.open() }
        },
        onModeSelected = { mode ->
            persistCatalogMode(mode)
        },
        onMenuAction = { action ->
            if (action == CatalogMenuAction.Settings) {
                onShowGlobalSettings()
            } else {
                coroutineScope.launch {
                    showSnackbar(buildCatalogMockMenuMessage(action))
                }
            }
        }
    )
}

internal data class CatalogNavigationCallbacks(
    val onNavigate: (CatalogNavEntryId) -> Unit
)

internal fun buildCatalogNavigationCallbacks(
    lastUsedDeleteKey: String,
    currentCreateThreadPassword: () -> String,
    setCreateThreadPassword: (String) -> Unit,
    setShowCreateThreadDialog: (Boolean) -> Unit,
    scrollCatalogToTop: () -> Unit,
    performRefresh: () -> Unit,
    isPastThreadSearchNoticeHidden: () -> Boolean,
    setShowPastThreadSearchNoticeDialog: (Boolean) -> Unit,
    setShowPastThreadSearchDialog: (Boolean) -> Unit,
    setShowModeDialog: (Boolean) -> Unit,
    setShowSettingsMenu: (Boolean) -> Unit
): CatalogNavigationCallbacks {
    return CatalogNavigationCallbacks(
        onNavigate = { destination ->
            when (destination) {
                CatalogNavEntryId.CreateThread -> {
                    setCreateThreadPassword(
                        resolveCreateThreadDialogOpenPassword(
                            currentPassword = currentCreateThreadPassword(),
                            lastUsedDeleteKey = lastUsedDeleteKey
                        )
                    )
                    setShowCreateThreadDialog(true)
                }
                CatalogNavEntryId.ScrollToTop -> scrollCatalogToTop()
                CatalogNavEntryId.RefreshCatalog -> performRefresh()
                CatalogNavEntryId.PastThreadSearch -> {
                    if (isPastThreadSearchNoticeHidden()) {
                        setShowPastThreadSearchDialog(true)
                    } else {
                        setShowPastThreadSearchNoticeDialog(true)
                    }
                }
                CatalogNavEntryId.Mode -> setShowModeDialog(true)
                CatalogNavEntryId.Settings -> setShowSettingsMenu(true)
            }
        }
    )
}

internal data class CatalogPastThreadSearchNoticeCallbacks(
    val onDismiss: () -> Unit,
    val onContinue: (doNotShowAgain: Boolean) -> Unit
)

internal fun buildCatalogPastThreadSearchNoticeCallbacks(
    stateStore: AppStateStore?,
    coroutineScope: CoroutineScope,
    onSettingNotSaved: () -> Unit,
    setShowPastThreadSearchNoticeDialog: (Boolean) -> Unit,
    setShowPastThreadSearchDialog: (Boolean) -> Unit
): CatalogPastThreadSearchNoticeCallbacks {
    return CatalogPastThreadSearchNoticeCallbacks(
        onDismiss = { setShowPastThreadSearchNoticeDialog(false) },
        onContinue = { doNotShowAgain ->
            setShowPastThreadSearchNoticeDialog(false)
            if (doNotShowAgain) {
                coroutineScope.launch {
                    if (stateStore?.setPastThreadSearchNoticeHidden(true) == false) onSettingNotSaved()
                }
            }
            setShowPastThreadSearchDialog(true)
        }
    )
}

internal data class CatalogSettingsMenuCallbacks(
    val onDismiss: () -> Unit,
    val onAction: (CatalogSettingsMenuItem) -> Unit
)

internal fun buildCatalogSettingsMenuCallbacks(
    board: () -> BoardSummary?,
    catalogMode: () -> CatalogMode,
    urlLauncher: (String) -> Unit,
    stateStore: AppStateStore?,
    isPrivacyFilterEnabled: () -> Boolean,
    coroutineScope: CoroutineScope,
    onSettingNotSaved: () -> Unit,
    scrollCatalogToTop: () -> Unit,
    setShowDisplayStyleDialog: (Boolean) -> Unit,
    setIsNgManagementVisible: (Boolean) -> Unit,
    setIsWatchWordsVisible: (Boolean) -> Unit,
    setShowSettingsMenu: (Boolean) -> Unit
): CatalogSettingsMenuCallbacks {
    return CatalogSettingsMenuCallbacks(
        onDismiss = { setShowSettingsMenu(false) },
        onAction = { menuItem ->
            val resolvedAction = resolveCatalogSettingsActionState(menuItem)
            if (resolvedAction.scrollToTop) {
                scrollCatalogToTop()
            }
            if (resolvedAction.showDisplayStyleDialog) {
                setShowDisplayStyleDialog(true)
            }
            if (resolvedAction.showNgManagement) {
                setIsNgManagementVisible(true)
            }
            if (resolvedAction.showWatchWords) {
                setIsWatchWordsVisible(true)
            }
            if (resolvedAction.openExternalApp) {
                board()?.let { currentBoard ->
                    val catalogUrl = buildCatalogExternalAppUrl(currentBoard.url, catalogMode())
                    urlLauncher(catalogUrl)
                }
            }
            if (resolvedAction.togglePrivacy) {
                val enabled = !isPrivacyFilterEnabled()
                coroutineScope.launch {
                    if (stateStore?.setPrivacyFilterEnabled(enabled) == false) onSettingNotSaved()
                }
            }
            if (resolvedAction.closeSettingsMenu) {
                setShowSettingsMenu(false)
            }
        }
    )
}

internal data class CatalogPastThreadSearchResultCallbacks(
    val onDismiss: () -> Unit,
    val onRetry: () -> Unit,
    val onItemSelected: (ArchiveSearchItem) -> Unit
)

internal fun buildCatalogPastThreadSearchResultCallbacks(
    currentPastSearchGeneration: () -> Long,
    currentPastSearchJob: () -> kotlinx.coroutines.Job?,
    setPastSearchGeneration: (Long) -> Unit,
    setPastSearchJob: (kotlinx.coroutines.Job?) -> Unit,
    setIsPastSearchSheetVisible: (Boolean) -> Unit,
    runPastThreadSearch: (String, com.valoser.futacha.shared.network.ArchiveSearchScope?) -> Boolean,
    currentArchiveSearchQuery: () -> String,
    currentLastArchiveSearchScope: () -> com.valoser.futacha.shared.network.ArchiveSearchScope?,
    onThreadSelected: (com.valoser.futacha.shared.model.CatalogItem) -> Unit
): CatalogPastThreadSearchResultCallbacks {
    return CatalogPastThreadSearchResultCallbacks(
        onDismiss = {
            val sheetState = dismissPastThreadSearchSheet(currentPastSearchGeneration())
            setPastSearchGeneration(sheetState.nextGeneration)
            currentPastSearchJob()?.cancel()
            if (sheetState.shouldClearRunningJob) {
                setPastSearchJob(null)
            }
            setIsPastSearchSheetVisible(sheetState.shouldShowSheet)
        },
        onRetry = {
            val _ = runPastThreadSearch(currentArchiveSearchQuery(), currentLastArchiveSearchScope())
        },
        onItemSelected = { item ->
            val selectionState = selectPastThreadSearchItem(currentPastSearchGeneration(), item)
            setPastSearchGeneration(selectionState.sheetState.nextGeneration)
            currentPastSearchJob()?.cancel()
            if (selectionState.sheetState.shouldClearRunningJob) {
                setPastSearchJob(null)
            }
            setIsPastSearchSheetVisible(selectionState.sheetState.shouldShowSheet)
            onThreadSelected(selectionState.selectedCatalogItem)
        }
    )
}
