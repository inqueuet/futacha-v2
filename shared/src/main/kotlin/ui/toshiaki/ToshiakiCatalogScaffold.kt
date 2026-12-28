@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.TabStripScale
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicCatalogLayout
import com.valoser.futacha.shared.classic.ClassicCatalogDroppedClass
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicOtherMenuRoute
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.mode.ModeVolumeKey
import com.valoser.futacha.shared.classic.SelectorPresentation
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.ui.board.catalog.buildCatalogItemLazyKeys
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.classic.classicPreferenceValue
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.MutableState
import com.valoser.futacha.shared.util.StateRef
import kotlinx.coroutines.CoroutineScope

@Composable
internal fun ToshiakiCatalogScaffold(
    activeTabKey: String?,
    board: ClassicBoard,
    catalogCommands: List<ToshiakiToolbarCommand>,
    catalogExtraModeRef: StateRef<ToshiakiCatalogExtraMode?>,
    catalogExtractRules: List<ClassicNgRule>,
    catalogFastScrollEnabled: Boolean,
    catalogFullTitles: Map<String, String>,
    catalogGridState: LazyGridState,
    catalogLoad: ToshiakiCatalogLoadState,
    catalogImageNgProgressState: MutableState<Pair<Int, Int>?>,
    catalogImageNgProgressShown: Boolean,
    catalogLayout: ClassicCatalogLayout,
    catalogListState: LazyListState,
    catalogLowQuality: Boolean,
    catalogPrivacyEnabled: Boolean,
    catalogPullRefreshEnabled: Boolean,
    catalogScrollIndicator: Boolean,
    catalogVolumeKeyAction: String,
    cropCatalogThumbnails: Boolean,
    designLoading: String,
    displayedCatalogItems: List<CatalogItem>,
    droppedClassByThreadId: Map<String, ClassicCatalogDroppedClass>,
    gridFontSize: Int,
    gridTitleLength: Int,
    handleCatalogLongTap: (CatalogItem) -> Unit,
    isDrawerOpen: Boolean,
    landscapeColumns: Int,
    listFontSize: Int,
    listTitleLength: Int,
    onBack: () -> Unit,
    onCheckUpdates: () -> Unit,
    onCloseDrawer: () -> Unit,
    onCloseTab: (ClassicTab) -> Unit,
    onOpenDisplayOptions: () -> Unit,
    onOpenDrawer: () -> Unit,
    onOpenHelp: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenThread: (CatalogItem) -> Unit,
    onSelectTab: (ClassicTab) -> Unit,
    onToolbarEdit: () -> Unit,
    otherMenuRouteRef: StateRef<ClassicOtherMenuRoute?>,
    catalogDialogs: ToshiakiCatalogDialogState,
    portraitColumns: Int,
    preferences: Map<String, String>,
    privacyAlpha: Float,
    refreshFn: suspend (ClassicCatalogSort, Boolean) -> Unit,
    scope: CoroutineScope,
    searchActiveRef: StateRef<Boolean>,
    searchQueryRef: StateRef<String>,
    selectorLongTapAction: String,
    selectorScale: TabStripScale,
    selectorOpen: Boolean,
    selectorPresentation: SelectorPresentation,
    showReplyCountOnThumbnail: Boolean,
    tabs: List<ClassicTab>,
    toolbarItemsRef: StateRef<List<ClassicToolbarItem>>,
    transientMessageRef: StateRef<String?>,
    watchWords: List<String>,
) {
    var catalogExtraMode by catalogExtraModeRef
    var catalogHistoryGeneration by catalogLoad.catalogHistoryGenerationState
    var catalogItemStates by catalogLoad.catalogItemStatesState
    var catalogRefreshGeneration by catalogLoad.catalogRefreshGenerationState
    var catalogReplyDeltas by catalogLoad.catalogReplyDeltasState
    var error by catalogLoad.errorState
    val items by catalogLoad.itemsState
    var lastUpdatedAtEpochMillis by catalogLoad.lastUpdatedAtEpochMillisState
    var layoutSwitchLoading by catalogLoad.layoutSwitchLoadingState
    var loading by catalogLoad.loadingState
    var otherMenuRoute by otherMenuRouteRef
    var pendingDroppedUndoIds by catalogDialogs.pendingDroppedUndoIdsState
    var preference by catalogLoad.preferenceState
    var searchActive by searchActiveRef
    var searchQuery by searchQueryRef
    var showLoadingIndicator by catalogLoad.showLoadingIndicatorState
    var suppressedDroppedThreadIds by catalogDialogs.suppressedDroppedThreadIdsState
    var toolbarItems by toolbarItemsRef
    var transientMessage by transientMessageRef
    suspend fun refresh(sort: ClassicCatalogSort = preference.sort, manual: Boolean = false): Unit = refreshFn(sort, manual)
    Scaffold(
        containerColor = ToshiakiFutabaBackground,
        topBar = {
            Column {
                if (searchActive) {
                    ToshiakiCatalogSearchTopBar(
                        query = searchQuery,
                        resultCount = displayedCatalogItems.size,
                        onQueryChanged = { searchQuery = it },
                        onClose = { searchActive = false; searchQuery = "" }
                    )
                } else {
                    ToshiakiTopBar(
                        "${board.name} (${items.size}件)",
                        buildString {
                            append(catalogExtraMode?.label ?: preference.sort.displayLabel)
                            lastUpdatedAtEpochMillis?.let { append(" "); append(formatCompatCatalogTime(it)) }
                            if (catalogHistoryGeneration > 0) append(" (${catalogHistoryGeneration}つ前)")
                        },
                        onBack,
                        onOpenDrawer = onOpenDrawer,
                        isDrawerOpen = isDrawerOpen,
                        onCloseDrawer = onCloseDrawer,
                        onSearch = { searchActive = true },
                        onDisplayOptions = onOpenDisplayOptions,
                        onToolbarEdit = onToolbarEdit,
                        onSettings = onOpenSettings,
                        onOpenHelp = onOpenHelp
                    )
                }
                com.valoser.futacha.shared.ui.aimoge.AimogeSupportBannerBar(board.canonicalUrl)
            }
        },
        bottomBar = {
            Column(modifier = if (searchActive) Modifier.imePadding() else Modifier) {
                if (selectorOpen && selectorPresentation == SelectorPresentation.ABOVE) ToshiakiTabSelector(
                    tabs = tabs,
                    currentTabKey = activeTabKey,
                    threadContext = false,
                    onSelect = onSelectTab,
                    onClose = onCloseTab,
                    onCheckUpdates = onCheckUpdates,
                    onReload = { scope.launch { refresh(manual = true) } },
                    scale = selectorScale,
                    longTapAction = selectorLongTapAction,
                    privacyAlpha = if (catalogPrivacyEnabled) toshiakiPrivacyContentAlpha(privacyAlpha) else 1f
                )
                ToshiakiToolbar(
                    surface = ClassicToolbarSurface.CATALOG,
                    commands = catalogCommands,
                    items = toolbarItems,
                    onOther = { otherMenuRoute = ClassicOtherMenuRoute.CATALOG_ROOT },
                    refreshingCommandKeys = if (loading) setOf("reload", "check") else emptySet()
                )
            }
        }
    ) { padding ->
        BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(padding)) {
            val catalogColumns = if (maxWidth > maxHeight) landscapeColumns else portraitColumns
            val catalogDensity = LocalDensity.current.density
            val gridThumbnailSize = (
                maxWidth - 5.7.dp - 7.dp - (5.dp * (catalogColumns - 1))
            ).div(catalogColumns).coerceAtLeast(1.dp)
            val gridThumbnailRequestSizePx = toshiakiThumbnailRequestSizePx(
                displaySizeDp = gridThumbnailSize.value,
                density = catalogDensity
            )
            val listLineCount = preferences.classicPreferenceValue(
                "catalog", "catalogListViewLineNum", "長辺の列数"
            )?.filter(Char::isDigit)?.toIntOrNull()?.coerceIn(2, 30) ?: 7
            // The reference app derives the list row from the screen's long
            // edge. A fixed 60dp row made this setting appear ineffective.
            val listRowHeight = com.valoser.futacha.shared.ui.CatalogListPictureScale.of(
                preferences.classicPreferenceValue("catalog", com.valoser.futacha.shared.ui.CatalogListPictureScale.KEY)
            ).sizeOf((maxHeight / (listLineCount + 4)).coerceIn(40.dp, 180.dp), width = maxWidth)
            val listThumbnailSize = (listRowHeight - 4.dp).coerceAtLeast(36.dp)
            val listThumbnailRequestSizePx = toshiakiThumbnailRequestSizePx(
                displaySizeDp = listThumbnailSize.value,
                density = catalogDensity
            )
            // A malformed/partially merged catalog can contain the same thread
            // more than once.  CatalogItem.id is the semantic identity used by
            // the reference UI, so remove duplicates before handing the list to
            // either LazyVerticalGrid or LazyColumn.  Letting duplicate ids
            // through produces the same fatal LazyLayout exception as duplicate
            // tabs (#29/#30).
            val displayedItems = displayedCatalogItems
            val displayedItemKeys = remember(board.key, displayedItems) {
                buildCatalogItemLazyKeys(board.key, displayedItems)
            }
            val volumeKeyOwner = remember(board.key) { Any() }
            // Read when the key is pressed: the handler outlives the list it was registered with (audit2 S17B-02: it held
            // the first, empty list, so every press went back to the top).
            val latestDisplayedCount by rememberUpdatedState(displayedItems.size)
            val volumeKeys = com.valoser.futacha.shared.mode.volumeKeyBus()
            DisposableEffect(catalogVolumeKeyAction, catalogLayout, board.key) {
                volumeKeys.register(volumeKeyOwner) { key ->
                    if (catalogVolumeKeyAction !in setOf("スクロール", "1画面分スクロール", "screen")) {
                        false
                    } else {
                        scope.launch {
                            val upward = key == ModeVolumeKey.UP
                            if (catalogLayout == ClassicCatalogLayout.GRID) {
                                val target = toshiakiVolumeKeyScrollTarget(
                                    catalogGridState.firstVisibleItemIndex,
                                    catalogGridState.layoutInfo.visibleItemsInfo.size,
                                    upward,
                                    latestDisplayedCount
                                )
                                catalogGridState.animateScrollToItem(target)
                            } else {
                                val target = toshiakiVolumeKeyScrollTarget(
                                    catalogListState.firstVisibleItemIndex,
                                    catalogListState.layoutInfo.visibleItemsInfo.size,
                                    upward,
                                    latestDisplayedCount
                                )
                                catalogListState.animateScrollToItem(target)
                            }
                        }
                        true
                    }
                }
                onDispose { volumeKeys.unregister(volumeKeyOwner) }
            }
            val openThreadNo = remember(tabs, activeTabKey, board.key) {
                toshiakiCatalogOpenThreadNo(tabs, activeTabKey, board.key)
            }
            val cellDecorations = rememberCompatCatalogCellDecorations(
                displayedItems = displayedItems,
                tabs = tabs,
                replyDeltas = catalogReplyDeltas,
                watchWords = watchWords,
                extractRules = catalogExtractRules,
                fullTitles = catalogFullTitles
            )
            ToshiakiBidirectionalPullRefresh(
                enabled = catalogPullRefreshEnabled,
                refreshing = loading,
                canScrollBackward = {
                    if (catalogLayout == ClassicCatalogLayout.GRID) catalogGridState.canScrollBackward
                    else catalogListState.canScrollBackward
                },
                canScrollForward = {
                    if (catalogLayout == ClassicCatalogLayout.GRID) catalogGridState.canScrollForward
                    else catalogListState.canScrollForward
                },
                onRefresh = { refresh(manual = true) },
                modifier = Modifier.fillMaxSize()
            ) {
                if (catalogLayout == ClassicCatalogLayout.GRID) {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(catalogColumns),
                        state = catalogGridState,
                        modifier = Modifier.fillMaxSize().testTag("compat-catalog-grid"),
                        contentPadding = PaddingValues(start = 5.7.dp, end = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        gridItemsIndexed(
                            displayedItems,
                            key = { index, _ -> displayedItemKeys[index] }
                        ) { _, item ->
                            ToshiakiCatalogGridItem(
                                item = item,
                                imageRetryGeneration = catalogRefreshGeneration,
                                thumbnailRequestSizePx = gridThumbnailRequestSizePx,
                                lowQuality = catalogLowQuality,
                                replyIndicator = cellDecorations.replyIndicator(item),
                                isOld = catalogItemStates[item.id]?.isOld == true,
                                droppedClass = droppedClassByThreadId[item.id],
                                titleLength = gridTitleLength,
                                fontSize = gridFontSize,
                                cropThumbnail = cropCatalogThumbnails,
                                showReplyCount = showReplyCountOnThumbnail,
                                privacyAlpha = if (catalogPrivacyEnabled) {
                                    toshiakiPrivacyContentAlpha(privacyAlpha)
                                } else 1f,
                                matchedWatchWords = cellDecorations.matchedWatchWords(item),
                                isOpen = item.id == openThreadNo,
                                onClick = { onOpenThread(item) },
                                onLongClick = { handleCatalogLongTap(item) }
                            )
                        }
                    }
                    ToshiakiFastScrollbar(
                        enabled = catalogFastScrollEnabled,
                        totalItems = displayedItems.size,
                        gridState = catalogGridState
                    )
                    ToshiakiScrollIndicator(catalogScrollIndicator, catalogGridState)
                } else {
                    LazyColumn(
                        state = catalogListState,
                        modifier = Modifier.fillMaxSize().testTag("compat-catalog-list")
                    ) {
                        itemsIndexed(
                            displayedItems,
                            key = { index, _ -> displayedItemKeys[index] }
                        ) { _, item ->
                            ToshiakiCatalogListItem(
                                item = item,
                                imageRetryGeneration = catalogRefreshGeneration,
                                thumbnailRequestSizePx = listThumbnailRequestSizePx,
                                lowQuality = catalogLowQuality,
                                replyIndicator = cellDecorations.replyIndicator(item),
                                isOld = catalogItemStates[item.id]?.isOld == true,
                                droppedClass = droppedClassByThreadId[item.id],
                                titleLength = listTitleLength,
                                fontSize = listFontSize,
                                cropThumbnail = cropCatalogThumbnails,
                                rowHeight = listRowHeight,
                                thumbnailSize = listThumbnailSize,
                                privacyAlpha = if (catalogPrivacyEnabled) {
                                    toshiakiPrivacyContentAlpha(privacyAlpha)
                                } else 1f,
                                matchedWatchWords = cellDecorations.matchedWatchWords(item),
                                isOpen = item.id == openThreadNo,
                                onClick = { onOpenThread(item) },
                                onLongClick = { handleCatalogLongTap(item) }
                            )
                        }
                    }
                    ToshiakiFastScrollbar(
                        enabled = catalogFastScrollEnabled,
                        totalItems = displayedItems.size,
                        listState = catalogListState
                    )
                    ToshiakiScrollIndicator(catalogScrollIndicator, catalogListState)
                }
            }
            if (selectorOpen && selectorPresentation == SelectorPresentation.OVER) {
                ToshiakiTabSelector(
                    tabs = tabs,
                    currentTabKey = activeTabKey,
                    threadContext = false,
                    privacyAlpha = if (catalogPrivacyEnabled) toshiakiPrivacyContentAlpha(privacyAlpha) else 1f,
                    onSelect = onSelectTab,
                    onClose = onCloseTab,
                    onCheckUpdates = onCheckUpdates,
                    onReload = { scope.launch { refresh(manual = true) } },
                    scale = selectorScale,
                    longTapAction = selectorLongTapAction,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
            if (showLoadingIndicator || layoutSwitchLoading) ToshiakiLoadingIndicator(
                style = designLoading,
                modifier = Modifier.align(Alignment.Center).testTag("compat-catalog-blocking-loading"),
                size = 50.dp
            )
            if (catalogImageNgProgressShown) ToshiakiCatalogImageNgProgressLabel(
                progressState = catalogImageNgProgressState,
                modifier = Modifier.align(Alignment.TopCenter)
            )
            // TalkBack (owner 2026-12-09): both are read when they appear.
            error?.let { Text(it, modifier = Modifier.align(Alignment.Center).background(Color(0xFF646464), RoundedCornerShape(22.dp)).padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = Color.White) }
            transientMessage?.let {
                Text(it, modifier = Modifier.align(Alignment.Center).background(Color(0xFF646464), RoundedCornerShape(22.dp)).padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = Color.White)
            }
            if (pendingDroppedUndoIds.isNotEmpty()) {
                Snackbar(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp),
                    action = {
                        TextButton(
                            onClick = {
                                suppressedDroppedThreadIds += pendingDroppedUndoIds
                                pendingDroppedUndoIds = emptySet()
                            }
                        ) {
                            Text(
                                "元に戻す",
                                color = LocalCompatibilityPalette.current.closedThreadUndoAction,
                                maxLines = 1
                            )
                        }
                    }
                ) {
                    Text("落ちたスレを末尾に${pendingDroppedUndoIds.size}件追加しました")
                }
            }
        }
    }
}
