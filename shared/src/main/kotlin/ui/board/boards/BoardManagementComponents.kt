package com.valoser.futacha.shared.ui.board.boards

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.valoser.futacha.shared.ui.lazy.uniqueKeyedItems
import com.valoser.futacha.shared.util.launchAlwaysCleaning
import com.valoser.futacha.shared.util.BoundedSavedNullableText
import com.valoser.futacha.shared.util.BoundedSavedText
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DrawerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.graphicsLayer
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogNavEntryConfig
import com.valoser.futacha.shared.model.ThemePalette
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadMenuEntryConfig
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.ui.theme.LocalFutachaChromeColors
import com.valoser.futacha.shared.ui.theme.LocalFutachaThemePalette
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.SaveDirectorySelection
import com.valoser.futacha.shared.classic.modernBoardsToCompatibility
import com.valoser.futacha.shared.ui.toshiaki.fetchDefaultCompatBoardsFromMenu
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.util.movedByKey
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import com.valoser.futacha.shared.ui.board.CookieManagementScreen
import com.valoser.futacha.shared.ui.board.FutachaScreenSnackbarHost
import com.valoser.futacha.shared.ui.board.settings.GlobalSettingsScreen
import com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.mix.LocalHasExistingMix
import com.valoser.futacha.shared.ui.board.autoSavedThreadRepository
import com.valoser.futacha.shared.ui.board.fileSystem
import com.valoser.futacha.shared.ui.board.futachaDialogTextButtonColors
import com.valoser.futacha.shared.ui.board.history
import com.valoser.futacha.shared.ui.board.httpClient
import com.valoser.futacha.shared.ui.board.mix.mixOfferable
import com.valoser.futacha.shared.ui.board.onHistoryEntryDismissed
import com.valoser.futacha.shared.ui.board.onHistoryEntrySelected
import com.valoser.futacha.shared.ui.board.preferencesCallbacks
import com.valoser.futacha.shared.ui.board.preferencesState
import com.valoser.futacha.shared.ui.board.rememberImeClauseHighlight
import com.valoser.futacha.shared.ui.board.rememberSyncedTextInput
import com.valoser.futacha.shared.util.fieldEdit

@Composable
internal fun AddBoardDialog(
    existingBoards: List<BoardSummary>,
    httpClient: FutachaHttp? = null,
    onDismiss: () -> Unit,
    onSubmit: (String, String) -> Unit,
    onBulkSubmit: (List<Pair<String, String>>) -> Unit,
    loadAimogeBoards: (suspend () -> List<com.valoser.futacha.shared.repo.aimoge.AimogeBoardInfo>)? = null
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var name by rememberSaveable(stateSaver = BoundedSavedText) { mutableStateOf("") }
    var url by rememberSaveable(stateSaver = BoundedSavedText) { mutableStateOf("") }
    var bulkMode by rememberSaveable { mutableStateOf(false) }
    var bulkLoading by remember { mutableStateOf(false) }
    var bulkError by remember { mutableStateOf<String?>(null) }
    val aimogeAdder = com.valoser.futacha.shared.ui.aimoge.rememberAimogeBoardUrlAdder(
        onAdd = { boardName, boardUrl -> onSubmit(boardName, boardUrl); name = ""; url = "" },
        registeredUrls = existingBoards.mapNotNull { com.valoser.futacha.shared.site.storeCanonicalBoardUrlOf(it.url) }.toSet(),
        loadBoards = loadAimogeBoards,
        onAddBoards = { boards -> onBulkSubmit(boards.map { it.name to it.url }); name = ""; url = "" }
    )
    val nameInputState = rememberSyncedTextInput(
        text = name,
        onTextChange = { name = fieldEdit(name, it, BOARD_MANAGEMENT_NAME_MAX_CHARS) }
    )
    val urlInputState = rememberSyncedTextInput(
        text = url,
        onTextChange = { url = fieldEdit(url, it, BOARD_MANAGEMENT_URL_MAX_CHARS) }
    )
    val aimogeInput = remember(url) { com.valoser.futacha.shared.ui.aimoge.classifyAimogeBoardUrlInput(url) }
    val validationState = remember(name, url, existingBoards, aimogeInput) {
        buildAddBoardValidationState(
            name = name,
            url = url,
            existingBoards = existingBoards
        ).withAimoge(aimogeInput, existingBoards)
    }
    val focusedFieldColor = if (LocalFutachaThemePalette.current == ThemePalette.FutabaClassic) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.primary
    }
    val textFieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = focusedFieldColor,
        focusedLabelColor = focusedFieldColor,
        cursorColor = focusedFieldColor
    )

    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = {
            onDismiss()
        },
        title = { Text(text = "板を追加") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (bulkMode) {
                    Text(
                        "未登録の板をまとめて追加します。",
                        style = MaterialTheme.typography.bodySmall
                    )
                    bulkError?.let { message ->
                        Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                OutlinedTextField(
                    state = nameInputState.state,
                    inputTransformation = nameInputState.inputTransformation,
                    outputTransformation = rememberImeClauseHighlight(nameInputState.state),
                    label = { Text("板の名前") },
                    lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth(),
                    isError = !validationState.hasName && name.isNotEmpty(),
                    colors = textFieldColors
                )
                OutlinedTextField(
                    state = urlInputState.state,
                    inputTransformation = urlInputState.inputTransformation,
                    outputTransformation = rememberImeClauseHighlight(urlInputState.state),
                    label = { Text("板のURL") },
                    lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth(),
                    isError = validationState.hasUrl && (!validationState.isValidUrl || validationState.isDuplicateUrl),
                    colors = textFieldColors
                )
                validationState.helperText?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                }
                if (!bulkMode && com.valoser.futacha.shared.ui.InAppThreadLinks.normalized(url) != null) {
                    TextButton(
                        onClick = { com.valoser.futacha.shared.ui.InAppThreadLinks.open(url); onDismiss() },
                        colors = futachaDialogTextButtonColors(),
                        modifier = Modifier.testTag("board-add-open-thread")
                    ) { Text("このスレを開く") }
                }
                if (httpClient != null) {
                    TextButton(
                        onClick = { bulkMode = !bulkMode; bulkError = null },
                        enabled = !bulkLoading,
                        colors = futachaDialogTextButtonColors()
                    ) {
                        Text(if (bulkMode) "1件ずつ追加" else "板一覧から一括追加")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = if (bulkMode) !bulkLoading else validationState.canSubmit && !aimogeAdder.busy,
                colors = futachaDialogTextButtonColors(),
                onClick = {
                    if (bulkMode) {
                        val client = httpClient ?: return@TextButton
                        bulkLoading = true
                        bulkError = null
                        scope.launchAlwaysCleaning(cleanUp = { bulkLoading = false }) {
                            fetchDefaultCompatBoardsFromMenu(
                                httpClient = client,
                                existingBoards = modernBoardsToCompatibility(existingBoards)
                            ).onSuccess { discovered ->
                                val existingUrls = modernBoardsToCompatibility(existingBoards)
                                    .mapTo(mutableSetOf()) { it.canonicalUrl }
                                val additions = discovered.filterNot { it.canonicalUrl in existingUrls }
                                if (additions.isEmpty()) {
                                    bulkError = "追加できる新しい板はありませんでした"
                                } else {
                                    onBulkSubmit(additions.map { board -> board.name to board.originalUrl })
                                }
                            }.onFailure {
                                // Transport exceptions can contain the requested address.
                                // Keep the hidden discovery endpoint out of user-visible errors.
                                bulkError = "板一覧を取得できませんでした"
                            }
                            bulkLoading = false
                        }
                        return@TextButton
                    }
                    if (aimogeInput is com.valoser.futacha.shared.ui.aimoge.AimogeBoardUrlInput.SelectBoards) {
                        aimogeAdder.selectBoards(aimogeInput.site)
                        return@TextButton
                    }
                    (aimogeInput as? com.valoser.futacha.shared.ui.aimoge.AimogeBoardUrlInput.Board)?.let { board ->
                        aimogeAdder.start(board.url, validationState.trimmedName)
                        return@TextButton
                    }
                    onSubmit(validationState.trimmedName, validationState.normalizedInputUrl)
                    name = ""
                    url = ""
                }
            ) {
                Text(if (bulkMode) if (bulkLoading) "取得中…" else "一括追加" else "追加")
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    onDismiss()
                },
                colors = futachaDialogTextButtonColors()
            ) {
                Text("キャンセル")
            }
        }
    ) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BoardManagementTopBar(
    chromeState: BoardManagementChromeState,
    isMenuExpanded: Boolean,
    topBarCallbacks: BoardManagementTopBarCallbacks,
    onOpenAimogeCalendar: (() -> Unit)? = null,
    mixOffered: Boolean = true
) {
    val chromeColors = LocalFutachaChromeColors.current
    CenterAlignedTopAppBar(
        navigationIcon = {
            if (chromeState.showsBackButton) {
                IconButton(onClick = {
                    topBarCallbacks.onBackClick()
                }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "戻る"
                    )
                }
            } else {
                IconButton(onClick = {
                    topBarCallbacks.onNavigationClick()
                }) {
                    Icon(
                        imageVector = Icons.Outlined.Menu,
                        contentDescription = "履歴を開く"
                    )
                }
            }
        },
        title = {
            Text(chromeState.title)
        },
        actions = {
            IconButton(onClick = {
                topBarCallbacks.onOpenMenu()
            }) {
                Icon(
                    imageVector = Icons.Outlined.MoreVert,
                    contentDescription = "メニュー"
                )
            }
            var showOpenThreadUrl by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
            val openAnnouncements = com.valoser.futacha.shared.ui.aimoge.rememberAimogeAnnouncementsOpener()
            if (showOpenThreadUrl) com.valoser.futacha.shared.ui.OpenThreadUrlDialog(onDismiss = { showOpenThreadUrl = false })
            DropdownMenu(
                expanded = isMenuExpanded,
                onDismissRequest = topBarCallbacks.onDismissMenu,
                containerColor = MaterialTheme.colorScheme.surface,
                tonalElevation = 0.dp,
                shadowElevation = 8.dp
            ) {
                com.valoser.futacha.shared.ui.media.DeviceImageEditorMenuItem(topBarCallbacks.onDismissMenu)
                com.valoser.futacha.shared.ui.media.DeviceVideoEditorMenuItem(topBarCallbacks.onDismissMenu)
                if (onOpenAimogeCalendar != null) {
                    DropdownMenuItem(
                        text = { Text("あいもげのイベントカレンダー") },
                        onClick = {
                            topBarCallbacks.onDismissMenu()
                            onOpenAimogeCalendar()
                        },
                        modifier = Modifier.testTag("futacha-aimoge-calendar")
                    )
                    DropdownMenuItem(
                        text = { Text(com.valoser.futacha.shared.ui.aimoge.AIMOGE_ANNOUNCEMENTS_TITLE) },
                        onClick = {
                            topBarCallbacks.onDismissMenu()
                            openAnnouncements()
                        },
                        modifier = Modifier.testTag("futacha-aimoge-announcements")
                    )
                }
                DropdownMenuItem(
                    text = { Text("URLから開く") },
                    onClick = {
                        topBarCallbacks.onDismissMenu()
                        showOpenThreadUrl = true
                    },
                    modifier = Modifier.testTag("futacha-open-thread-url")
                )
                BoardManagementMenuAction.entries.filter { it != BoardManagementMenuAction.MIX || (mixOffered && com.valoser.futacha.shared.site.MixAvailability.enabled) }.forEach { action ->
                    DropdownMenuItem(
                        text = { Text(action.label) },
                        onClick = {
                            topBarCallbacks.onMenuActionSelected(action)
                        }
                    )
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = chromeColors.topBar,
            titleContentColor = chromeColors.onBar,
            navigationIconContentColor = chromeColors.onBar,
            actionIconContentColor = chromeColors.onBar
        )
    )
}

/**
 * The board lists key their rows by id, and a board stored twice crashed ふたちゃ at start (2026-10-13 全体検証 7.6).
 * The stores remove such copies; the list also shows each id once, so a copy left anywhere cannot crash it.
 * Returns [boards] itself when every id is distinct.
 */
internal fun distinctBoardsById(boards: List<BoardSummary>): List<BoardSummary> {
    val ids = HashSet<String>(boards.size)
    return if (boards.all { ids.add(it.id) }) boards else boards.distinctBy(BoardSummary::id)
}

@Composable
internal fun BoardManagementBoardList(
    boards: List<BoardSummary>,
    isDeleteMode: Boolean,
    isReorderMode: Boolean,
    boardListCallbacks: BoardManagementBoardListCallbacks,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(vertical = 12.dp),
    bottomAligned: Boolean = boardsFromBottom(LocalFutachaSharedFeatures.current?.preferences.orEmpty())
) {
    val listState = rememberLazyListState()
    // Order shown while dragging, saved once on drop. Kept after the drop until the saved list arrives, so it doesn't
    // flash back. Phase 14 stage 4 (11-4): the drag itself (lift, follow, auto-scroll at the edges) is Reorderable's.
    var dragOrder by remember { mutableStateOf<List<BoardSummary>?>(null) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(boards, isReorderMode) {
        if (!dragging) dragOrder = null
    }
    val displayedBoards = remember(dragOrder, boards) { distinctBoardsById(dragOrder ?: boards) }
    var renamingBoardId by rememberSaveable(stateSaver = BoundedSavedNullableText) { mutableStateOf<String?>(null) }
    var renamedBoardName by rememberSaveable(stateSaver = BoundedSavedText) { mutableStateOf("") }
    val currentBoards = rememberUpdatedState(boards)
    val currentBoardListCallbacks = rememberUpdatedState(boardListCallbacks)
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        dragOrder = distinctBoardsById(dragOrder ?: currentBoards.value).movedByKey(from.key, to.key) { it.id }
    }

    LazyColumn(
        state = listState,
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp,
            if (bottomAligned) Alignment.Bottom else Alignment.Top),
        contentPadding = contentPadding
    ) {
        uniqueKeyedItems(
            items = displayedBoards,
            key = { board -> board.id }
        ) { index, rowKey, board ->
            ReorderableItem(reorderState, key = rowKey, enabled = isReorderMode) { isDragging ->
                val reorderDragModifier = if (isReorderMode) {
                    Modifier.longPressDraggableHandle(
                        onDragStarted = {
                            dragging = true
                            dragOrder = dragOrder ?: currentBoards.value
                        },
                        onDragStopped = {
                            dragging = false
                            val finalOrder = dragOrder
                            if (finalOrder == null || finalOrder == currentBoards.value) {
                                dragOrder = null
                            } else {
                                // Not saved: the stored order shows again (the drag's order stayed, as if saved, and the
                                // next drag started from it and saved this move with its own).
                                currentBoardListCallbacks.value.onReorder(finalOrder) { if (!dragging) dragOrder = null }
                            }
                        }
                    ).graphicsLayer {
                        if (isDragging) shadowElevation = 8.dp.toPx()
                    }
                } else {
                    Modifier
                }
                Box(modifier = reorderDragModifier.fillMaxWidth()) {
                    when {
                        isDeleteMode -> {
                            BoardSummaryCardWithDelete(
                                board = board,
                                onDelete = { boardListCallbacks.onDeleteClick(board) }
                            )
                        }
                        isReorderMode -> {
                            BoardSummaryCardWithReorder(
                                board = board,
                                onMoveUp = { boardListCallbacks.onMoveUp(displayedBoards, index) },
                                onMoveDown = { boardListCallbacks.onMoveDown(displayedBoards, index) },
                                onPinToggle = { boardListCallbacks.onPinClick(displayedBoards, index) },
                                canMoveUp = index > 0,
                                canMoveDown = index < displayedBoards.size - 1
                            )
                        }
                        else -> {
                            BoardSummaryCard(
                                board = board,
                                onClick = { boardListCallbacks.onBoardClick(board) },
                                onPinToggle = { boardListCallbacks.onPinClick(displayedBoards, index) },
                                onRename = { renamedBoardName = board.name; renamingBoardId = board.id }
                            )
                        }
                    }
                }
            }
        }
    }
    renamingBoardId?.let { boardId ->
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { renamingBoardId = null },
            title = { Text("板の名前を変更") },
            text = {
                OutlinedTextField(
                    value = renamedBoardName,
                    onValueChange = { renamedBoardName = fieldEdit(renamedBoardName, it, BOARD_MANAGEMENT_NAME_MAX_CHARS) },
                    label = { Text("板の名前") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(enabled = renamedBoardName.isNotBlank(), onClick = {
                    currentBoardListCallbacks.value.onRename(currentBoards.value, boardId, renamedBoardName)
                    renamingBoardId = null
                }) { Text("変更") }
            },
            dismissButton = { TextButton(onClick = { renamingBoardId = null }) { Text("キャンセル") } }
        ) }
    }
}

@Composable
internal fun BoardManagementScaffold(
    bindings: BoardManagementScaffoldBindings,
    modifier: Modifier = Modifier
) {
    var aimogeCalendarOpen by remember { mutableStateOf(false) }
    var aimogeCalendarNotice by remember { mutableStateOf<String?>(null) }
    if (aimogeCalendarOpen) {
        com.valoser.futacha.shared.ui.aimoge.AimogeEventCalendarDialog(
            onOpenThread = { row ->
                val threadId = row.threadId
                val board = bindings.boards.firstOrNull {
                    com.valoser.futacha.shared.site.siteCanonicalBoardUrlOf(it.url) == row.boardUrl
                }
                if (threadId == null || board == null) {
                    aimogeCalendarNotice = "この板（/${row.slug}/）は登録されていません。板一覧の「新規追加」から追加してください"
                } else {
                    aimogeCalendarOpen = false
                    bindings.historyDrawerCallbacks.onHistoryEntrySelected(
                        ThreadHistoryEntry(
                            threadId = threadId,
                            boardId = board.id,
                            title = row.title,
                            titleImageUrl = row.thumbnailUrl.orEmpty(),
                            boardName = board.name,
                            boardUrl = row.threadUrl ?: board.url,
                            lastVisitedEpochMillis = kotlin.time.Clock.System.now().toEpochMilliseconds(),
                            replyCount = 0
                        )
                    )
                }
            },
            onDismiss = { aimogeCalendarOpen = false }
        )
    }
    aimogeCalendarNotice?.let { notice ->
        com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { aimogeCalendarNotice = null },
            text = { Text(notice) },
            confirmButton = { TextButton(onClick = { aimogeCalendarNotice = null }) { Text("OK") } }
        ) }
    }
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
                onSettingsClick = bindings.onHistorySettingsClick
            )
        }
    ) {
        Scaffold(
            modifier = modifier,
            snackbarHost = { FutachaScreenSnackbarHost(bindings.snackbarHostState) },
            topBar = {
                BoardManagementTopBar(
                    chromeState = bindings.chromeState,
                    isMenuExpanded = bindings.isMenuExpanded,
                    topBarCallbacks = bindings.topBarCallbacks,
                    onOpenAimogeCalendar = { aimogeCalendarOpen = true }
                        .takeIf { com.valoser.futacha.shared.ui.aimoge.aimogeEventCalendarAvailable(bindings.boards.map { it.url }) },
                    mixOffered = LocalHasExistingMix.current || mixOfferable(bindings.boards.map { it.url })
                )
            }
        ) { innerPadding ->
            BoardManagementBoardList(
                boards = bindings.boards,
                isDeleteMode = bindings.isDeleteMode,
                isReorderMode = bindings.isReorderMode,
                boardListCallbacks = bindings.boardListCallbacks,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp)
            )
        }
    }
}

@Composable
internal fun BoardManagementOverlayHost(
    bindings: BoardManagementOverlayBindings
) {
    if (bindings.overlayState.isAddDialogVisible) {
        AddBoardDialog(
            existingBoards = bindings.boards,
            httpClient = bindings.httpClient,
            onDismiss = bindings.onDismissAddDialog,
            onSubmit = bindings.onAddBoardSubmitted,
            onBulkSubmit = bindings.onAddBoardsSubmitted
        )
    }

    bindings.overlayState.boardToDelete?.let { board ->
        DeleteBoardDialog(
            board = board,
            onDismiss = bindings.onDismissDeleteDialog,
            onConfirm = { bindings.onDeleteBoardConfirmed(board) }
        )
    }

    if (bindings.overlayState.isGlobalSettingsVisible) {
        GlobalSettingsScreen(
            onBack = bindings.onGlobalSettingsBack,
            preferencesState = bindings.preferencesState,
            preferencesCallbacks = bindings.preferencesCallbacks,
            onOpenCookieManager = bindings.onOpenCookieManagement,
            historyEntries = bindings.history,
            fileSystem = bindings.fileSystem,
            autoSavedThreadRepository = bindings.autoSavedThreadRepository
        )
    }

    if (bindings.overlayState.isCookieManagementVisible && bindings.cookieRepository != null) {
        CookieManagementScreen(
            onBack = bindings.onCookieManagementBack,
            repository = bindings.cookieRepository,
            clearAll = com.valoser.futacha.shared.ui.board.CookieClearAll.Always,
        )
    }
}
