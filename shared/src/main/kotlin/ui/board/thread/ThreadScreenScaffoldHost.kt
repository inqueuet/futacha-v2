package com.valoser.futacha.shared.ui.board.thread

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.DrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadBodyTextSize
import com.valoser.futacha.shared.model.ThreadMenuEntryConfig
import com.valoser.futacha.shared.ui.util.platformSystemGestureExclusion
import com.valoser.futacha.shared.ui.util.ThreadDrawerBackGestureHandler
import com.valoser.futacha.shared.ui.board.boards.HistoryDrawerContent
import com.valoser.futacha.shared.ui.board.FutachaBottomBar
import com.valoser.futacha.shared.ui.board.FutachaScreenSnackbarHost
import com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.history
import com.valoser.futacha.shared.ui.board.onHistoryEntryDismissed
import com.valoser.futacha.shared.ui.board.onHistoryEntrySelected

private val THREAD_DRAWER_GESTURE_EXCLUSION_WIDTH = 48.dp

internal enum class ThreadSwipeResult { HISTORY, BACK, NOTHING }

/** What a sideways swipe over the posts does: from the left edge the history, or back when 「左端からのスワイプで戻る」 is on. */
internal fun threadSwipeResult(
    swipe: com.valoser.futacha.shared.ui.futaber.FutaberSwipe,
    swipeToCatalog: Boolean,
    edgeSwipeGoesBack: Boolean
): ThreadSwipeResult = when (swipe) {
    com.valoser.futacha.shared.ui.futaber.FutaberSwipe.EdgeRight -> when {
        edgeSwipeGoesBack -> ThreadSwipeResult.BACK
        swipeToCatalog -> ThreadSwipeResult.HISTORY
        else -> ThreadSwipeResult.NOTHING // the drawer's own drag opens it
    }
    com.valoser.futacha.shared.ui.futaber.FutaberSwipe.Right -> if (swipeToCatalog) ThreadSwipeResult.BACK else ThreadSwipeResult.NOTHING
    com.valoser.futacha.shared.ui.futaber.FutaberSwipe.Left -> ThreadSwipeResult.NOTHING
}

internal data class ThreadScreenScaffoldBindings(
    val modifier: Modifier,
    val drawerState: DrawerState,
    val snackbarHostState: SnackbarHostState,
    val history: List<ThreadHistoryEntry>,
    val historyDrawerCallbacks: ThreadHistoryDrawerCallbacks,
    val historyDrawerTextSize: ThreadBodyTextSize,
    val isHistoryRefreshing: Boolean = false,
    val boardName: String,
    /** The board the thread is of; null only in a test that draws no board of its own. */
    val boardUrl: String?,
    val resolvedThreadTitle: String,
    val resolvedReplyCount: Int?,
    val statusLabel: String?,
    val isSearchActive: Boolean,
    val searchQueryState: State<String>,
    val currentSearchResultIndex: Int,
    val totalSearchMatches: Int,
    val compactHeader: Boolean,
    val topBarCallbacks: ThreadTopBarCallbacks,
    val threadMenuEntries: List<ThreadMenuEntryConfig>,
    val actionBarCallbacks: ThreadActionBarCallbacks,
    val isDrawerOpen: () -> Boolean,
    val onDismissDrawerTap: () -> Unit,
    val actionInProgress: Boolean,
    val readAloudIndicatorSegment: () -> ReadAloudSegment?,
    val appColorScheme: ColorScheme
)

@Composable
internal fun ThreadScreenScaffoldHost(
    bindings: ThreadScreenScaffoldBindings,
    content: @Composable BoxScope.() -> Unit
) {
    // 「左端からのスワイプで戻る」（既定OFF）：ドロワーを開かずに前の画面へ戻る。
    val edgeSwipeGoesBack = LocalFutachaSharedFeatures.current
        ?.value("control", com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_THREAD_EDGE_SWIPE_BACK_KEY) == "ON"
    ThreadDrawerBackGestureHandler(
        enabled = !edgeSwipeGoesBack && !bindings.isDrawerOpen() && !bindings.isSearchActive,
        onOpenDrawer = bindings.topBarCallbacks.onOpenHistory
    )
    // Thread 01a1cd5d #47: a right swipe from the middle goes back to the catalog,
    // as in ふたばー風. The left edge still opens the history. Default ON.
    val swipeToCatalog = LocalFutachaSharedFeatures.current
        ?.value("control", com.valoser.futacha.shared.ui.toshiaki.FUTACHA_SWIPE_TO_CATALOG_PREFERENCE_KEY) != "OFF"
    // Owner 2026-12-09 (standard components): only the content area watches for it, after its children, so a sideways
    // scroll or a tab drag in the tab strip or the action bar is never taken as going back.
    val swipeModifier = com.valoser.futacha.shared.ui.futaber.rememberFutaberSwipeModifier(
        enabled = (swipeToCatalog || edgeSwipeGoesBack) && !bindings.isDrawerOpen() && !bindings.isSearchActive,
        yieldToChildren = true
    ) { swipe ->
        when (threadSwipeResult(swipe, swipeToCatalog, edgeSwipeGoesBack)) {
            ThreadSwipeResult.HISTORY -> bindings.topBarCallbacks.onOpenHistory()
            ThreadSwipeResult.BACK -> bindings.topBarCallbacks.onBack()
            ThreadSwipeResult.NOTHING -> Unit
        }
    }
    Box(modifier = Modifier.fillMaxSize()) {
        ModalNavigationDrawer(
            drawerState = bindings.drawerState,
            gesturesEnabled = if (swipeToCatalog || edgeSwipeGoesBack) bindings.isDrawerOpen() else !bindings.isSearchActive || bindings.isDrawerOpen(),
            drawerContent = {
                HistoryDrawerContent(
                    history = bindings.history,
                    isVisible = bindings.isDrawerOpen(),
                    onHistoryEntryDismissed = bindings.historyDrawerCallbacks.onHistoryEntryDismissed,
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
                modifier = bindings.modifier,
                snackbarHost = { FutachaScreenSnackbarHost(bindings.snackbarHostState) },
                topBar = {
                    MaterialTheme(
                        colorScheme = bindings.appColorScheme,
                        typography = MaterialTheme.typography,
                        shapes = MaterialTheme.shapes
                    ) {
                        Column {
                            ThreadTopBar(
                                boardName = bindings.boardName,
                                threadTitle = bindings.resolvedThreadTitle,
                                replyCount = bindings.resolvedReplyCount,
                                statusLabel = bindings.statusLabel,
                                isSearchActive = bindings.isSearchActive,
                                searchQueryState = bindings.searchQueryState,
                                currentSearchIndex = bindings.currentSearchResultIndex,
                                totalSearchMatches = bindings.totalSearchMatches,
                                onSearchQueryChange = bindings.topBarCallbacks.onSearchQueryChange,
                                onSearchPrev = bindings.topBarCallbacks.onSearchPrev,
                                onSearchNext = bindings.topBarCallbacks.onSearchNext,
                                onSearchSubmit = bindings.topBarCallbacks.onSearchSubmit,
                                onSearchClose = bindings.topBarCallbacks.onSearchClose,
                                onBack = bindings.topBarCallbacks.onBack,
                                onOpenHistory = bindings.topBarCallbacks.onOpenHistory,
                                onSearch = bindings.topBarCallbacks.onSearch,
                                onMenuSettings = bindings.topBarCallbacks.onMenuSettings,
                                compactHeader = bindings.compactHeader
                            )
                            com.valoser.futacha.shared.ui.aimoge.AimogeSupportBannerBar(bindings.boardUrl)
                        }
                    }
                },
                bottomBar = {
                    MaterialTheme(
                        colorScheme = bindings.appColorScheme,
                        typography = MaterialTheme.typography,
                        shapes = MaterialTheme.shapes
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                        ) {
                            // Beside the posts, not over them: the list brings the post being read to its top.
                            bindings.readAloudIndicatorSegment()?.let { segment -> ReadAloudIndicator(segment) }
                            FutachaBottomBar {
                            ThreadActionBar(
                                menuEntries = bindings.threadMenuEntries,
                                onAction = bindings.actionBarCallbacks.onAction,
                                applyNavigationBarsPadding = false
                            )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                val contentModifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .testTag("futacha-thread-content")
                    .then(swipeModifier)
                    .background(MaterialTheme.colorScheme.background)

                Box(modifier = contentModifier) {
                    content()
                    if (bindings.actionInProgress) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                        )
                    }
                }
            }
        }

        // The drawer and Android's system Back gesture both start at the physical left edge.
        // Reserve only the drawer's narrow start strip so a slow drawer drag cannot be delivered
        // as Back while the sheet is partially visible (issue #36). This is a no-op off Android.
        if (!bindings.isSearchActive || bindings.isDrawerOpen()) Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .width(THREAD_DRAWER_GESTURE_EXCLUSION_WIDTH)
                .fillMaxHeight()
                .platformSystemGestureExclusion()
        )
    }
}
