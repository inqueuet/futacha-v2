package com.valoser.futacha.shared.ui.board.boards

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.material3.DrawerState
import androidx.compose.material3.SnackbarHostState
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.ui.board.ScreenPreferencesCallbacks
import com.valoser.futacha.shared.ui.board.ScreenPreferencesState
import com.valoser.futacha.shared.ui.board.autoSavedThreadRepository
import com.valoser.futacha.shared.ui.board.cookieRepository
import com.valoser.futacha.shared.ui.board.fileSystem
import com.valoser.futacha.shared.ui.board.history
import com.valoser.futacha.shared.ui.board.httpClient
import com.valoser.futacha.shared.ui.board.onHistoryCleared
import com.valoser.futacha.shared.ui.board.onHistoryEntryDismissed
import com.valoser.futacha.shared.ui.board.onHistoryEntrySelected
import com.valoser.futacha.shared.ui.board.onHistoryExport
import com.valoser.futacha.shared.ui.board.onHistoryExportSelected
import com.valoser.futacha.shared.ui.board.onHistoryExportThenClear
import com.valoser.futacha.shared.ui.board.onHistoryImport
import com.valoser.futacha.shared.ui.board.onHistoryImportSelected
import com.valoser.futacha.shared.ui.board.onHistoryLoadImportPreview
import com.valoser.futacha.shared.ui.board.onHistoryRefresh
import com.valoser.futacha.shared.ui.board.preferencesCallbacks
import com.valoser.futacha.shared.ui.board.preferencesState

internal data class BoardManagementScaffoldBindings(
    val history: List<ThreadHistoryEntry>,
    val boards: List<BoardSummary>,
    val isDeleteMode: Boolean,
    val isReorderMode: Boolean,
    val isDrawerOpen: Boolean,
    val chromeState: BoardManagementChromeState,
    val isMenuExpanded: Boolean,
    val drawerState: DrawerState,
    val snackbarHostState: SnackbarHostState,
    val isHistoryRefreshing: Boolean = false,
    val onHistoryEntryDismissed: (ThreadHistoryEntry) -> Unit,
    val onDismissDrawerTap: () -> Unit,
    val historyDrawerCallbacks: BoardManagementHistoryDrawerCallbacks,
    val topBarCallbacks: BoardManagementTopBarCallbacks,
    val boardListCallbacks: BoardManagementBoardListCallbacks,
    val onHistorySettingsClick: () -> Unit
)

internal data class BoardManagementOverlayBindings(
    val boards: List<BoardSummary>,
    val history: List<ThreadHistoryEntry>,
    val overlayState: BoardManagementOverlayState,
    val preferencesState: ScreenPreferencesState,
    val preferencesCallbacks: ScreenPreferencesCallbacks,
    val autoSavedThreadRepository: SavedThreadRepository?,
    val fileSystem: FileSystem?,
    val cookieRepository: CookieRepository?,
    val onDismissAddDialog: () -> Unit,
    val onAddBoardSubmitted: (String, String) -> Unit,
    val onAddBoardsSubmitted: (List<Pair<String, String>>) -> Unit,
    val onDismissDeleteDialog: () -> Unit,
    val onDeleteBoardConfirmed: (BoardSummary) -> Unit,
    val onGlobalSettingsBack: () -> Unit,
    val onOpenCookieManagement: (() -> Unit)?,
    val onCookieManagementBack: () -> Unit,
    val httpClient: FutachaHttp? = null
)

internal data class BoardManagementScreenWiringInputs(
    val boards: List<BoardSummary>,
    val history: List<ThreadHistoryEntry>,
    val drawerState: DrawerState,
    val snackbarHostState: SnackbarHostState,
    val coroutineScope: CoroutineScope,
    val isDrawerOpen: Boolean,
    val isDeleteMode: Boolean,
    val isReorderMode: Boolean,
    val isMenuExpanded: Boolean,
    val overlayState: BoardManagementOverlayState,
    val isHistoryRefreshing: Boolean,
    val onBoardSelected: (BoardSummary) -> Unit,
    val onAddBoard: suspend (String, String) -> Boolean,
    val onMenuAction: (BoardManagementMenuAction) -> Unit,
    val onBoardDeleted: suspend (BoardSummary) -> Boolean,
    val onBoardsReordered: suspend (List<BoardSummary>) -> Boolean,
    val onHistoryEntrySelected: (ThreadHistoryEntry) -> Unit,
    val onHistoryRefresh: suspend () -> Unit,
    val onHistoryExport: suspend () -> String = { "" },
    val onHistoryExportThenClear: suspend () -> String = { "" },
    val onHistoryExportSelected: suspend (List<ThreadHistoryEntry>) -> String = { "" },
    val onHistoryLoadImportPreview: suspend () -> com.valoser.futacha.shared.ui.FutachaHistoryArchivePreview? = { null },
    val onHistoryImport: suspend () -> String = { "" },
    val onHistoryImportSelected: suspend (Set<String>) -> String = { "" },
    val onHistoryEntryDismissed: (ThreadHistoryEntry) -> Unit,
    val onHistoryCleared: () -> Unit,
    val setIsDeleteMode: (Boolean) -> Unit,
    val setIsReorderMode: (Boolean) -> Unit,
    val setIsHistoryRefreshing: (Boolean) -> Unit,
    val setIsMenuExpanded: (Boolean) -> Unit,
    val setOverlayState: (BoardManagementOverlayState) -> Unit,
    val chromeState: BoardManagementChromeState,
    val preferencesState: ScreenPreferencesState,
    val preferencesCallbacks: ScreenPreferencesCallbacks,
    val autoSavedThreadRepository: SavedThreadRepository?,
    val fileSystem: FileSystem?,
    val cookieRepository: CookieRepository?,
    val httpClient: FutachaHttp? = null
)

internal data class BoardManagementScreenWiringBundle(
    val interactionBindings: BoardManagementInteractionBindingsBundle,
    val lifecycleBindings: BoardManagementLifecycleBindings,
    val scaffoldBindings: BoardManagementScaffoldBindings,
    val overlayBindings: BoardManagementOverlayBindings
)

@Composable
internal fun rememberBoardManagementScreenWiringBundle(
    inputs: BoardManagementScreenWiringInputs
): BoardManagementScreenWiringBundle {
    val compositionLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    // What a press reads is the state then, not the one these callbacks were made with (a mode chosen again did not end).
    val latestInputs by rememberUpdatedState(inputs)
    val onHistoryEntrySelectedState by rememberUpdatedState(inputs.onHistoryEntrySelected)
    val onHistoryRefreshState by rememberUpdatedState(inputs.onHistoryRefresh)
    val onHistoryExportState by rememberUpdatedState(inputs.onHistoryExport)
    val onHistoryExportThenClearState by rememberUpdatedState(inputs.onHistoryExportThenClear)
    val onHistoryExportSelectedState by rememberUpdatedState(inputs.onHistoryExportSelected)
    val onHistoryLoadImportPreviewState by rememberUpdatedState(inputs.onHistoryLoadImportPreview)
    val onHistoryImportState by rememberUpdatedState(inputs.onHistoryImport)
    val onHistoryImportSelectedState by rememberUpdatedState(inputs.onHistoryImportSelected)
    val onHistoryClearedState by rememberUpdatedState(inputs.onHistoryCleared)
    val notices = com.valoser.futacha.shared.ui.board.rememberFutachaNotices(inputs.snackbarHostState)
    val interactionBindings = remember(
        notices,
        inputs.drawerState,
        inputs.coroutineScope,
        inputs.snackbarHostState,
        inputs.cookieRepository,
        inputs.onMenuAction,
        inputs.onAddBoard,
        inputs.onBoardDeleted,
        inputs.onBoardSelected,
        inputs.onBoardsReordered
    ) {
        buildBoardManagementInteractionBindingsBundle(
        lastingWork = compositionLastingWork,
            historyInputs = BoardManagementHistoryInteractionInputs(
                coroutineScope = inputs.coroutineScope,
                closeDrawer = { com.valoser.futacha.shared.util.moveDrawerUnlessHeld { inputs.drawerState.close() } },
                openDrawer = { com.valoser.futacha.shared.util.moveDrawerUnlessHeld { inputs.drawerState.open() } },
                onExternalMenuAction = inputs.onMenuAction,
                onHistoryEntrySelected = { onHistoryEntrySelectedState(it) },
                onHistoryRefresh = { onHistoryRefreshState() },
                onHistoryExport = { onHistoryExportState() },
                onHistoryExportThenClear = { onHistoryExportThenClearState() },
                onHistoryExportSelected = { onHistoryExportSelectedState(it) },
                onHistoryLoadImportPreview = { onHistoryLoadImportPreviewState() },
                onHistoryImport = { onHistoryImportState() },
                onHistoryImportSelected = { onHistoryImportSelectedState(it) },
                onHistoryCleared = { onHistoryClearedState() },
                showSnackbar = notices
            ),
            stateInputs = BoardManagementStateInteractionInputs(
                currentIsDeleteMode = { latestInputs.isDeleteMode },
                currentIsReorderMode = { latestInputs.isReorderMode },
                currentIsHistoryRefreshing = { latestInputs.isHistoryRefreshing },
                setIsDeleteMode = inputs.setIsDeleteMode,
                setIsReorderMode = inputs.setIsReorderMode,
                setIsHistoryRefreshing = inputs.setIsHistoryRefreshing,
                currentIsMenuExpanded = { latestInputs.isMenuExpanded },
                setIsMenuExpanded = inputs.setIsMenuExpanded
            ),
            overlayInputs = BoardManagementOverlayInteractionInputs(
                currentOverlayState = { latestInputs.overlayState },
                setOverlayState = inputs.setOverlayState,
                hasCookieRepository = inputs.cookieRepository != null
            ),
            boardInputs = BoardManagementBoardInteractionInputs(
                onAddBoard = inputs.onAddBoard,
                onBoardDeleted = inputs.onBoardDeleted,
                onBoardSelected = inputs.onBoardSelected,
                onBoardsReordered = inputs.onBoardsReordered
            )
        )
    }
    val lifecycleBindings = remember(
        inputs.drawerState,
        inputs.coroutineScope,
        inputs.isDrawerOpen,
        inputs.isDeleteMode,
        inputs.isReorderMode
    ) {
        buildBoardManagementLifecycleBindings(
            coroutineScope = inputs.coroutineScope,
            currentBackAction = {
                resolveBoardManagementBackAction(
                    isDrawerOpen = inputs.isDrawerOpen,
                    isDeleteMode = inputs.isDeleteMode,
                    isReorderMode = inputs.isReorderMode
                )
            },
            closeDrawer = { com.valoser.futacha.shared.util.moveDrawerUnlessHeld { inputs.drawerState.close() } },
            clearEditModes = {
                val clearedState = clearBoardManagementEditModes()
                inputs.setIsDeleteMode(clearedState.isDeleteMode)
                inputs.setIsReorderMode(clearedState.isReorderMode)
            }
        )
    }
    val scaffoldBindings = remember(
        inputs.history,
        inputs.boards,
        inputs.isDeleteMode,
        inputs.isReorderMode,
        inputs.isDrawerOpen,
        inputs.chromeState,
        inputs.isMenuExpanded,
        inputs.drawerState,
        inputs.snackbarHostState,
        inputs.isHistoryRefreshing,
        inputs.onHistoryEntryDismissed,
        interactionBindings
    ) {
        BoardManagementScaffoldBindings(
            history = inputs.history,
            boards = inputs.boards,
            isDeleteMode = inputs.isDeleteMode,
            isReorderMode = inputs.isReorderMode,
            isDrawerOpen = inputs.isDrawerOpen,
            chromeState = inputs.chromeState,
            isMenuExpanded = inputs.isMenuExpanded,
            drawerState = inputs.drawerState,
            snackbarHostState = inputs.snackbarHostState,
            isHistoryRefreshing = inputs.isHistoryRefreshing,
            onHistoryEntryDismissed = inputs.onHistoryEntryDismissed,
            onDismissDrawerTap = { inputs.coroutineScope.launch { inputs.drawerState.close() } },
            historyDrawerCallbacks = interactionBindings.historyDrawerCallbacks,
            topBarCallbacks = interactionBindings.topBarCallbacks,
            boardListCallbacks = interactionBindings.boardListCallbacks,
            onHistorySettingsClick = interactionBindings.onHistorySettingsClick
        )
    }
    val overlayBindings = remember(
        inputs.boards,
        inputs.history,
        inputs.overlayState,
        inputs.preferencesState,
        inputs.preferencesCallbacks,
        inputs.autoSavedThreadRepository,
        inputs.fileSystem,
        inputs.cookieRepository,
        inputs.httpClient,
        interactionBindings
    ) {
        BoardManagementOverlayBindings(
            boards = inputs.boards,
            history = inputs.history,
            overlayState = inputs.overlayState,
            preferencesState = inputs.preferencesState,
            preferencesCallbacks = inputs.preferencesCallbacks,
            autoSavedThreadRepository = inputs.autoSavedThreadRepository,
            fileSystem = inputs.fileSystem,
            cookieRepository = inputs.cookieRepository,
            httpClient = inputs.httpClient,
            onDismissAddDialog = interactionBindings.onDismissAddDialog,
            onAddBoardSubmitted = interactionBindings.dialogCallbacks.onAddBoardSubmitted,
            onAddBoardsSubmitted = interactionBindings.dialogCallbacks.onAddBoardsSubmitted,
            onDismissDeleteDialog = interactionBindings.onDismissDeleteDialog,
            onDeleteBoardConfirmed = interactionBindings.dialogCallbacks.onDeleteBoardConfirmed,
            onGlobalSettingsBack = interactionBindings.onGlobalSettingsBack,
            onOpenCookieManagement = interactionBindings.onOpenCookieManagement,
            onCookieManagementBack = interactionBindings.onCookieManagementBack
        )
    }
    return remember(
        interactionBindings,
        lifecycleBindings,
        scaffoldBindings,
        overlayBindings
    ) {
        BoardManagementScreenWiringBundle(
            interactionBindings = interactionBindings,
            lifecycleBindings = lifecycleBindings,
            scaffoldBindings = scaffoldBindings,
            overlayBindings = overlayBindings
        )
    }
}
