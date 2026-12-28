package com.valoser.futacha.shared.ui.board.catalog

import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.util.inferCatalogTitleCompletionPolicy
import com.valoser.futacha.shared.util.resolveCatalogTitleCompletionPolicy
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiFastScrollbar
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.board.boards.HistoryDrawerContent
import com.valoser.futacha.shared.ui.board.CookieManagementScreen
import com.valoser.futacha.shared.ui.board.CookiePostingRecoveryDialog
import com.valoser.futacha.shared.ui.board.FutachaBottomBar
import com.valoser.futacha.shared.ui.board.FutachaScreenSnackbarHost
import com.valoser.futacha.shared.ui.board.settings.GlobalSettingsScreen
import com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.NgManagementSheet
import com.valoser.futacha.shared.ui.board.autoSavedThreadRepository
import com.valoser.futacha.shared.ui.board.buildPastThreadSearchDialogInitialQuery
import com.valoser.futacha.shared.ui.board.fileSystem
import com.valoser.futacha.shared.ui.board.history
import com.valoser.futacha.shared.ui.board.onHistoryEntryDismissed
import com.valoser.futacha.shared.ui.board.onHistoryEntrySelected
import com.valoser.futacha.shared.ui.board.preferencesCallbacks
import com.valoser.futacha.shared.ui.board.preferencesState
import com.valoser.futacha.shared.ui.board.intValue
@Composable
internal fun CatalogScreenScaffold(
    bindings: CatalogScreenScaffoldBindings,
    modifier: Modifier = Modifier
) {
    ModalNavigationDrawer(
        drawerState = bindings.drawerState,
        gesturesEnabled = true,
        drawerContent = {
            HistoryDrawerContent(
                history = bindings.history,
                isVisible = bindings.isDrawerOpen,
                onHistoryEntryDismissed = bindings.onHistoryEntryDismissed,
                onHistoryEntrySelected = bindings.historyDrawerCallbacks.onHistoryEntrySelected,
                isHistoryRefreshing = bindings.isHistoryRefreshing,
                onBoardClick = bindings.historyDrawerCallbacks.onBoardClick,
                onRefreshClick = bindings.historyDrawerCallbacks.onRefreshClick,
                onBatchDeleteClick = bindings.historyDrawerCallbacks.onBatchDeleteClick,
                onExportClick = bindings.historyDrawerCallbacks.onExportClick,
                onExportThenClearClick = bindings.historyDrawerCallbacks.onExportThenClearClick,
                onExportSelectedClick = bindings.historyDrawerCallbacks.onExportSelectedClick,
                onLoadImportPreview = bindings.historyDrawerCallbacks.onLoadImportPreview,
                onImportClick = bindings.historyDrawerCallbacks.onImportClick,
                onImportSelectedClick = bindings.historyDrawerCallbacks.onImportSelectedClick,
                onSettingsClick = bindings.historyDrawerCallbacks.onSettingsClick,
                bodyTextSize = bindings.historyDrawerTextSize
            )
        }
    ) {
        Scaffold(
            modifier = modifier,
            snackbarHost = { FutachaScreenSnackbarHost(bindings.snackbarHostState) },
            topBar = {
                Column {
                    CatalogTopBar(
                        board = bindings.board,
                        mode = bindings.catalogMode,
                        searchQueryState = bindings.searchQueryState,
                        isSearchActive = bindings.isSearchActive,
                        onSearchQueryChange = bindings.topBarCallbacks.onSearchQueryChange,
                        onSearchActiveChange = bindings.topBarCallbacks.onSearchActiveChange,
                        onNavigationClick = bindings.topBarCallbacks.onNavigationClick,
                        onModeSelected = bindings.topBarCallbacks.onModeSelected,
                        onMenuAction = bindings.topBarCallbacks.onMenuAction,
                        compact = bindings.compactBars
                    )
                    com.valoser.futacha.shared.ui.aimoge.AimogeSupportBannerBar(bindings.board?.url)
                }
            },
            bottomBar = {
                FutachaBottomBar {
                CatalogNavigationBar(
                    menuEntries = bindings.catalogNavEntries,
                    onNavigate = bindings.navigationCallbacks.onNavigate,
                    isRefreshing = bindings.isRefreshing,
                    compact = bindings.compactBars
                )
                }
            }
        ) { innerPadding ->
            val contentModifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
            when (val state = bindings.uiState) {
                CatalogUiState.Loading -> LoadingCatalog(modifier = contentModifier)
                is CatalogUiState.Error -> CatalogError(message = state.message, modifier = contentModifier)
                is CatalogUiState.Success -> {
                    val computedVisibleItems = rememberCatalogVisibleItems(
                        buildCatalogVisibleItemsRequest(
                            sourceKey = bindings.board?.id ?: bindings.board?.url,
                            items = state.content.items,
                            mode = bindings.catalogMode,
                            watchWords = bindings.watchWords,
                            catalogNgWords = bindings.catalogNgWords,
                            catalogNgFilteringEnabled = bindings.catalogNgFilteringEnabled,
                            query = bindings.debouncedSearchQuery
                        )
                    )
                    val titleCompletionPolicy = remember(state.content.items, bindings.board?.url) {
                        inferCatalogTitleCompletionPolicy(state.content.items)
                            ?: resolveCatalogTitleCompletionPolicy(bindings.board?.url)
                    }
                    val visibleItems = computedVisibleItems
                    if (visibleItems == null) {
                        LoadingCatalog(modifier = contentModifier)
                    } else Box(contentModifier) {
                    CatalogSuccessContent(
                        items = visibleItems,
                        embeddedHtml = state.content.embeddedHtml,
                        titleCompletionPolicy = titleCompletionPolicy,
                        board = bindings.board,
                        repository = bindings.activeRepository,
                        watchWords = bindings.watchWords,
                        isSearching = bindings.debouncedSearchQuery.isNotBlank(),
                        onThreadSelected = bindings.onThreadSelected,
                        onRefresh = bindings.performRefresh,
                        isRefreshing = bindings.isRefreshing,
                        displayStyle = bindings.catalogDisplayStyle,
                        gridColumns = bindings.catalogGridColumns,
                        gridState = bindings.catalogGridState,
                        listState = bindings.catalogListState,
                        resolveHeadMetadata = bindings.resolveCatalogHeadMetadata,
                        modifier = Modifier.fillMaxSize()
                    )
                    val fastScroll = LocalFutachaSharedFeatures.current?.value("catalog", "catalogFastScroll") == "ON"
                    if (bindings.catalogDisplayStyle == com.valoser.futacha.shared.model.CatalogDisplayStyle.Grid)
                        ToshiakiFastScrollbar(fastScroll, visibleItems.size, bindings.catalogGridState)
                    else ToshiakiFastScrollbar(fastScroll, visibleItems.size, bindings.catalogListState)
                    }
                }
            }
        }
    }
}

@Composable
internal fun CatalogScreenOverlayHost(
    bindings: CatalogScreenOverlayHostBindings
) {
    if (bindings.overlayState.showCreateThreadDialog) {
        val isCreateThreadSubmitEnabled = canSubmitCreateThread(
            bindings.createThreadDraft.title,
            bindings.createThreadDraft.comment
        ) && !bindings.isCreateThreadSubmitting
        val createThreadDialogCallbacks = buildCatalogCreateThreadDialogCallbacks(
            currentDraft = { bindings.createThreadDraft },
            setDraft = bindings.setCreateThreadDraft,
            setImage = bindings.setCreateThreadImage,
            setPendingImage = bindings.setCreateThreadPendingImage,
            setShowCreateThreadDialog = bindings.setCreateThreadDialogVisible,
            onSubmit = bindings.createThreadBindings.submitCreateThread,
            onClear = bindings.createThreadBindings.resetCreateThreadDraft
        )
        CreateThreadDialog(
            boardName = bindings.board?.name,
            boardUrl = bindings.board?.url.orEmpty(),
            attachmentPickerPreference = bindings.preferencesState.attachmentPickerPreference,
            preferredFileManagerPackage = bindings.preferencesState.preferredFileManagerPackage,
            name = bindings.createThreadDraft.name,
            onNameChange = createThreadDialogCallbacks.onNameChange,
            email = bindings.createThreadDraft.email,
            onEmailChange = createThreadDialogCallbacks.onEmailChange,
            title = bindings.createThreadDraft.title,
            onTitleChange = createThreadDialogCallbacks.onTitleChange,
            comment = bindings.createThreadDraft.comment,
            onCommentChange = createThreadDialogCallbacks.onCommentChange,
            password = bindings.createThreadDraft.password,
            onPasswordChange = createThreadDialogCallbacks.onPasswordChange,
            selectedImage = bindings.createThreadImage,
            onImageSelected = createThreadDialogCallbacks.onImageSelected,
            pendingInput = bindings.createThreadPendingImage,
            onPendingInputChange = createThreadDialogCallbacks.onPendingInputChange,
            isSubmitEnabled = isCreateThreadSubmitEnabled,
            attachmentsEnabled = !bindings.isCreateThreadSubmitting,
            onDismiss = createThreadDialogCallbacks.onDismiss,
            onSubmit = createThreadDialogCallbacks.onSubmit,
            onClear = createThreadDialogCallbacks.onClear,
            bodyTextSize = bindings.preferencesState.threadBodyTextSize
        )
    }

    if (bindings.isPrivacyFilterEnabled && com.valoser.futacha.shared.ui.privacy.LocalPrivacyMode.current == null) {
        val opacity = LocalFutachaSharedFeatures.current?.intValue("catalog", "commonPrivacyAlpha", 0..100)?.let { 1f - it / 100f } ?: 0.5f
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(color = Color.White.copy(alpha = opacity))
        }
    }

    if (bindings.overlayState.showModeDialog) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = {
                bindings.overlayBindings.modeDialogCallbacks.onDismiss()
            },
            title = { Text("モード選択") },
            text = {
                CatalogModeChoices(bindings.catalogMode, bindings.overlayBindings.modeDialogCallbacks.onModeSelected,
                    openIsolated = LocalFutachaOpenIsolated.current?.let { open ->
                        { bindings.overlayBindings.modeDialogCallbacks.onDismiss(); open() }
                    })
            },
            confirmButton = {
                TextButton(onClick = {
                    bindings.overlayBindings.modeDialogCallbacks.onDismiss()
                }) {
                    Text("閉じる")
                }
            }
        ) }
    }

    if (bindings.overlayState.showDisplayStyleDialog) {
        DisplayStyleDialog(
            currentStyle = bindings.catalogDisplayStyle,
            currentGridColumns = bindings.catalogGridColumns,
            onStyleSelected = bindings.overlayBindings.displayStyleDialogCallbacks.onStyleSelected,
            onGridColumnsSelected = bindings.overlayBindings.displayStyleDialogCallbacks.onGridColumnsSelected,
            onDismiss = bindings.overlayBindings.displayStyleDialogCallbacks.onDismiss
        )
    }

    if (bindings.overlayState.showPastThreadSearchNoticeDialog) {
        PastThreadSearchNoticeDialog(
            scope = bindings.board?.let { com.valoser.futacha.shared.network.extractPastSearchScope(it) },
            onDismiss = bindings.overlayBindings.pastThreadSearchNoticeCallbacks.onDismiss,
            onContinue = bindings.overlayBindings.pastThreadSearchNoticeCallbacks.onContinue
        )
    }

    if (bindings.overlayState.showPastThreadSearchDialog) {
        val initialQuery = remember(bindings.overlayState.showPastThreadSearchDialog) {
            buildPastThreadSearchDialogInitialQuery(
                archiveSearchQuery = bindings.archiveSearchQuery,
                searchQuery = bindings.searchQueryState.value
            )
        }
        PastThreadSearchDialog(
            initialQuery = initialQuery,
            onDismiss = bindings.overlayBindings.pastThreadSearchDialogCallbacks.onDismiss,
            onSearch = bindings.overlayBindings.pastThreadSearchDialogCallbacks.onSearch
        )
    }

    if (bindings.overlayState.isPastSearchSheetVisible) {
        val pastScope = bindings.board?.let { com.valoser.futacha.shared.network.extractPastSearchScope(it) }
        PastThreadSearchResultSheet(
            state = bindings.pastSearchRuntimeState.state,
            onDismiss = bindings.overlayBindings.pastThreadSearchResultCallbacks.onDismiss,
            onRetry = bindings.overlayBindings.pastThreadSearchResultCallbacks.onRetry,
            onItemSelected = bindings.overlayBindings.pastThreadSearchResultCallbacks.onItemSelected,
            query = bindings.archiveSearchQuery,
            archiveScope = pastScope,
            searchAllSources = pastSearchAllSourcesOf(
                com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures.current?.httpClient, bindings.archiveSearchQuery, pastScope
            )
        )
    }

    if (bindings.overlayState.showSettingsMenu) {
        CatalogSettingsSheet(
            onDismiss = bindings.overlayBindings.settingsMenuCallbacks.onDismiss,
            onAction = bindings.overlayBindings.settingsMenuCallbacks.onAction
        )
    }

    if (bindings.overlayState.isGlobalSettingsVisible) {
        GlobalSettingsScreen(
            onBack = bindings.overlayBindings.globalSettingsCallbacks.onBack,
            preferencesState = bindings.preferencesState,
            preferencesCallbacks = bindings.preferencesCallbacks,
            onOpenCookieManager = bindings.overlayBindings.globalSettingsCallbacks.onOpenCookieManager,
            historyEntries = bindings.history,
            fileSystem = bindings.fileSystem,
            autoSavedThreadRepository = bindings.autoSavedThreadRepository,
        )
    }

    if (bindings.overlayState.isCookieRecoveryGuideVisible && bindings.cookieRepository != null) {
        CookiePostingRecoveryDialog(
            boardUrl = bindings.board?.url,
            repository = bindings.cookieRepository,
            onDismiss = bindings.onDismissCookieRecoveryGuide,
            onOpenCookieManager = bindings.onOpenCookieManagerFromRecoveryGuide
        )
    }

    if (bindings.overlayState.isCookieManagementVisible && bindings.cookieRepository != null) {
        CookieManagementScreen(
            onBack = bindings.overlayBindings.onCookieManagementBack,
            repository = bindings.cookieRepository,
            clearAll = com.valoser.futacha.shared.ui.board.CookieClearAll.Always,
        )
    }

    if (bindings.overlayState.isNgManagementVisible) {
        val ngSheetState = resolveCatalogNgManagementSheetState(
            ngWords = bindings.catalogNgWords,
            ngFilteringEnabled = bindings.catalogNgFilteringEnabled
        )
        NgManagementSheet(
            ngHeaders = ngSheetState.ngHeaders,
            ngWords = ngSheetState.ngWords,
            ngFilteringEnabled = ngSheetState.ngFilteringEnabled,
            onDismiss = bindings.overlayBindings.ngManagementCallbacks.onDismiss,
            onAddHeader = {},
            onAddWord = bindings.overlayBindings.ngManagementCallbacks.onAddWord,
            onRemoveHeader = {},
            onRemoveWord = bindings.overlayBindings.ngManagementCallbacks.onRemoveWord,
            onToggleFiltering = bindings.overlayBindings.ngManagementCallbacks.onToggleFiltering,
            notices = bindings.snackbarHostState,
            includeHeaderSection = ngSheetState.includeHeaderSection
        )
    }

    if (bindings.overlayState.isWatchWordsVisible) {
        WatchWordsSheet(
            globalWatchWords = bindings.globalWatchWords,
            boardWatchWordsOverride = bindings.boardWatchWordsOverride,
            effectiveBoardWatchWords = bindings.watchWords,
            boardName = bindings.board?.name.orEmpty(),
            isLoaded = bindings.isWatchWordsLoaded,
            onAddGlobalWord = bindings.overlayBindings.watchWordsCallbacks.onAddGlobalWord,
            onRemoveGlobalWord = bindings.overlayBindings.watchWordsCallbacks.onRemoveGlobalWord,
            onAddBoardWord = bindings.overlayBindings.watchWordsCallbacks.onAddBoardWord,
            onRemoveBoardWord = bindings.overlayBindings.watchWordsCallbacks.onRemoveBoardWord,
            onClearBoardOverride = bindings.overlayBindings.watchWordsCallbacks.onClearBoardOverride,
            onDismiss = bindings.overlayBindings.watchWordsCallbacks.onDismiss,
            notices = bindings.snackbarHostState,
        )
    }
}

/** The rows of 「モード選択」: the orders, and the list of the isolated threads where the board has them. */
@Composable
internal fun CatalogModeChoices(chosen: CatalogMode, onModeSelected: (CatalogMode) -> Unit, openIsolated: (() -> Unit)?) {
    // Owner 2026-12-09 (standard parts): each row is one radio button for TalkBack, in a group.
    Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
        CatalogMode.entries.forEach { mode ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = chosen == mode,
                        role = androidx.compose.ui.semantics.Role.RadioButton,
                        onClick = { onModeSelected(mode) }
                    )
                    .padding(vertical = 12.dp, horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = chosen == mode, onClick = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = mode.label, style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (openIsolated != null) {
            // Not an order: it opens the list of the isolated threads and leaves the chosen one.
            TextButton(onClick = openIsolated, modifier = Modifier.fillMaxWidth().testTag("futacha-catalog-mode-isolated")) {
                Text("${com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_ISOLATED_LIST_LABEL}（隔離されたスレの一覧）",
                    modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
