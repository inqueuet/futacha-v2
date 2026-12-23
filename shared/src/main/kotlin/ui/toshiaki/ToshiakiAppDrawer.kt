@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.TabUpdate
import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.ui.rememberCallback
import com.valoser.futacha.shared.classic.classicTabProtectionKey
import com.valoser.futacha.shared.classic.isCompatTabProtected
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicHost
import com.valoser.futacha.shared.classic.ClassicThreadOrigin
import com.valoser.futacha.shared.classic.ClassicEvent
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicWorkspaceState
import com.valoser.futacha.shared.classic.distinctCompatTabs
import com.valoser.futacha.shared.classic.ClassicDrawerPage
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.clearHistory
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.time.Clock
import com.valoser.futacha.shared.util.StateRef
import kotlinx.coroutines.CoroutineScope
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

internal fun toshiakiEdgeDrawerModifier(
    drawerEdgeWidthPx: Float,
    drawerOpeningGesturesEnabled: Boolean,
    appNavigation: ToshiakiAppNavigationState,
    drawerPreviewWidthPx: Float,
    drawerState: DrawerState,
    drawerSwipeTriggerPx: Float,
    drawerTouchSlopPx: Float,
    /** Called by a gesture that outlives compositions: the caller passes one that reads its newest state. */
    latestSettleDrawerPreview: (Float, Boolean) -> Unit,
) = run {
    var drawerPreviewAnimationJob by appNavigation.drawerPreviewAnimationJobState
    var drawerPreviewOffsetPx by appNavigation.drawerPreviewOffsetPxState
    Modifier.pointerInput(
        drawerState.isOpen,
        drawerState.targetValue,
        drawerEdgeWidthPx,
        drawerSwipeTriggerPx,
        drawerPreviewWidthPx,
        drawerOpeningGesturesEnabled
    ) {
        if (!drawerOpeningGesturesEnabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(
                requireUnconsumed = false,
                pass = PointerEventPass.Initial
            )
            if (!drawerState.isOpen && drawerState.targetValue == DrawerValue.Closed) {
                var totalDx = 0f
                var totalDy = 0f
                var draggingDrawer = false
                var horizontalEdgeGesture = false
                drawerPreviewAnimationJob?.cancel()
                drawerPreviewOffsetPx = 0f
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    totalDx += change.position.x - change.previousPosition.x
                    totalDy += change.position.y - change.previousPosition.y
                    // Claim a rightward edge gesture before the thread pager
                    // sees enough movement to change tabs or scroll the page.
                    // Do not consume the initial down event: a tap on the
                    // hamburger button must remain clickable.
                    if (!horizontalEdgeGesture &&
                        totalDx > 2f &&
                        totalDx >= kotlin.math.abs(totalDy) * TOSHIAKI_PAGER_DIRECTION_RATIO &&
                        down.position.x <= drawerEdgeWidthPx
                    ) {
                        horizontalEdgeGesture = true
                    }
                    if (horizontalEdgeGesture) {
                        change.consume()
                    }
                    if (!draggingDrawer && horizontalEdgeGesture && toshiakiDrawerSwipeShouldOpen(
                            startX = down.position.x,
                            totalDx = totalDx,
                            totalDy = totalDy,
                            edgeWidthPx = drawerEdgeWidthPx,
                            // Use touch slop as the preview start. The drawer
                            // must visibly follow the finger before the
                            // short-open threshold is reached (#25).
                            triggerPx = drawerTouchSlopPx
                        )
                    ) {
                        draggingDrawer = true
                    }
                    if (draggingDrawer) {
                        change.consume()
                        drawerPreviewOffsetPx = totalDx.coerceIn(0f, drawerPreviewWidthPx)
                    }
                }
                if (draggingDrawer) {
                    if (drawerPreviewOffsetPx >= drawerSwipeTriggerPx) {
                        latestSettleDrawerPreview(drawerPreviewWidthPx, true)
                    } else {
                        latestSettleDrawerPreview(0f, false)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ToshiakiAppDrawer(
    pageOverride: ClassicDrawerPage?,
    checkAllTabsFn: (BoardRepository) -> Unit,
    closeDrawerForNavigation: () -> Unit,
    @com.valoser.futacha.shared.util.OutlivesTheScreen deleteCompatHistoryRows: suspend (List<ClassicHistoryEntry>) -> Unit,
    dispatchFn: (ClassicEvent, Boolean) -> Unit,
    patrolResults: PatrolResults,
    appDialogs: ToshiakiAppDialogState,
    historiesRef: StateRef<List<ClassicHistoryEntry>>,
    historyAutoSavedThreadRepository: SavedThreadRepository?,
    historyTools: ToshiakiHistoryTools?,
    importedHistoryRepository: SavedThreadRepository?,
    storeWork: ToshiakiStoreWork,
    openExternalWatcherEntryFn: (ToshiakiExternalWatcherEntry) -> Unit,
    openHistoryFn: (ClassicHistoryEntry) -> Unit,
    preferencesRef: StateRef<Map<String, String>>,
    preferredDrawerPage: () -> ClassicDrawerPage,
    refreshExternalWatcherFn: () -> Unit,
    repository: BoardRepository?,
    scope: CoroutineScope,
    moves: com.valoser.futacha.shared.ui.ScreenMoves,
    stateRef: StateRef<ClassicWorkspaceState>,
    stateStore: AppStateStore?,
    store: ClassicStore,
) {
    fun checkAllTabs(activeRepository: BoardRepository) = checkAllTabsFn(activeRepository)
    fun dispatch(requested: ClassicEvent, keepMixReturn: Boolean = false) = dispatchFn(requested, keepMixReturn)
    var externalWatcherSnapshot by appDialogs.externalWatcherSnapshotState
    var histories by historiesRef
    fun openExternalWatcherEntry(entry: ToshiakiExternalWatcherEntry) = openExternalWatcherEntryFn(entry)
    fun openHistory(entry: ClassicHistoryEntry) = openHistoryFn(entry)
    var preferences by preferencesRef
    fun refreshExternalWatcher() = refreshExternalWatcherFn()
    var state by stateRef
    var watcherManagerOpen by appDialogs.watcherManagerOpenState

    ToshiakiNavigationDrawer(
        // Drawer content remains composed while closed. Use the remembered
        // page for both that hidden content and the edge preview so a
        // swipe never flashes the default tab page (#41).
        page = pageOverride ?: state.drawerPage ?: preferredDrawerPage(),
        tabs = distinctCompatTabs(state.tabs),
        activeTabKey = state.activeTabKey,
        isTabProtected = preferences::isCompatTabProtected,
        onTabProtectionChange = { tab, protected ->
            storeWork.launchTold("tab protection update", "スレの保護を変更できませんでした") {
                store.savePreference(classicTabProtectionKey(tab.key), if (protected) "ON" else "OFF")
            }
        },
        histories = histories,
        externalWatcherSnapshot = externalWatcherSnapshot,
        // ModalNavigationDrawer keeps drawerContent composed while it is
        // closed. Only expose its undo snackbar while the drawer is
        // actually open; the root owns the closed-drawer snackbar.
        pendingClose = null,
        onPageSelected = { dispatch(ClassicEvent.OpenDrawer(it)) },
        onTabSelected = { tab ->
            val origin = when (val host = state.host) {
                ClassicHost.Main -> ClassicThreadOrigin.MAIN
                is ClassicHost.Catalog -> ClassicThreadOrigin.CATALOG
                is ClassicHost.ThreadWorkspace -> host.origin
                else -> ClassicThreadOrigin.MAIN
            }
            // Selection is a UI navigation action, not a database action.
            // Dispatch it synchronously so a slow/contended SQLite write
            // cannot leave the user staring at the drawer.
            closeDrawerForNavigation()
            dispatch(ClassicEvent.OpenThread(tab.key, origin), keepMixReturn = state.host is ClassicHost.ThreadWorkspace)
        },
        onHistorySelected = rememberCallback { entry: ClassicHistoryEntry -> openHistory(entry) },
        onTabFavoriteToggle = { tab ->
            storeWork.launchTold("favorite tab update") {
                // Only the flag: a whole-tab copy reverts concurrent changes
                // and re-adds a tab closed in the meantime.
                val favorite = !tab.favorite
                when (store.updateTabIfPresent(tab.key) { current ->
                    current.takeIf { it.favorite != favorite }?.copy(favorite = favorite)
                }) {
                    // Closed meanwhile: the drawer follows the store and no longer shows it.
                    TabUpdate.Written, TabUpdate.Unchanged, TabUpdate.Gone -> Unit
                }
            }
        },
        onTabsClosed = { keys ->
            dispatch(ClassicEvent.CloseTabs(keys, Clock.System.now().toEpochMilliseconds()))
        },
        onCheckDeadTabs = { protectFavorites ->
            checkCompatDeadTabCloseKeys(
                tabs = store.tabs.first().filterNot { preferences.isCompatTabProtected(it.key) },
                protectFavorites = protectFavorites,
                currentTabs = { store.tabs.first().filterNot { preferences.isCompatTabProtected(it.key) } },
                probeGone = { url -> repository?.probeThread(url) == ThreadPresence.GONE }
            )
        },
        onHistoryDeleted = { entry ->
            ToshiakiRowRemoval.launched({ work -> storeWork.launchTold("history deletion", "履歴を削除できませんでした") { work() } }) {
                deleteCompatHistoryRows(listOf(entry))
                // Optional link (review 2026-11-11, off by default): deleting history also closes its tabs.
                if (toshiakiHistoryDeleteClosesTab(store.preferences.first())) {
                    val keys = toshiakiTabKeysForDeletedHistory(entry.canonicalUrl, store.tabs.first())
                    if (keys.isNotEmpty()) dispatch(ClassicEvent.CloseTabs(keys, Clock.System.now().toEpochMilliseconds()))
                }
                true
            }
        },
        onHistoryCleared = {
            storeWork.launchTold("history clear", "履歴をすべて削除できませんでした") {
                val modernStore = stateStore
                if (modernStore != null) {
                    clearHistory(
                        stateStore = modernStore,
                        autoSavedThreadRepository = historyAutoSavedThreadRepository,
                        importedHistoryRepository = importedHistoryRepository,
                        compatibilityStore = store,
                        onSkippedThreadsCleared = {},
                    ).toldWhenNotDone()
                } else {
                    store.clearHistory()
                }
            }
        },
        onExternalWatcherSelected = rememberCallback { entry: ToshiakiExternalWatcherEntry -> openExternalWatcherEntry(entry) },
        // Each names the rows the drawer showed; the answer is the patrol results' notice, shown by the app frame.
        onExternalWatcherDelete = { entry ->
            // A row にじろぐ gave no key is told, as futaber tells it (it was nothing, silently, and the row hid).
            entry.shown?.let { shown ->
                ToshiakiRowRemoval.launched({ work -> storeWork.launchTold("watcher result deletion") { work() } }) {
                    patrolResults.delete(shown)
                }
            } ?: ToshiakiRowRemoval.refused { patrolResults.cannotName() }
        },
        onExternalWatcherDeleteAll = {
            val shown = patrolResults.deletable
            storeWork.launchTold("watcher result clear") { patrolResults.deleteShown(shown) }
        },
        onOpenExternalWatcherManager = { watcherManagerOpen = true },
        onRefreshExternalWatcher = rememberCallback { -> refreshExternalWatcher() },
        historyTools = historyTools,
        historyClearReachesEveryMode = stateStore != null,
        historyClearCount = stateStore?.let { shared -> { shared.readHistory().size } },
        onRefreshAllTabs = { repository?.let { checkAllTabs(it) } },
        onOpenSettings = {
            val origin = state.host
            closeDrawerForNavigation()
            // After the drawer's close is under way; only while no later move was made (ScreenMoves).
            val move = moves.ask()
            scope.launch {
                moves.showIfLatest(move) { dispatch(ClassicEvent.OpenHost(ClassicHost.Settings(origin = origin))) }
            }
        },
        onClose = { dispatch(ClassicEvent.CloseDrawer) },
        onUndoClose = { dispatch(ClassicEvent.UndoClose) },
        leaveThreadLabel = (state.host as? ClassicHost.ThreadWorkspace)?.let {
            if (it.origin == ClassicThreadOrigin.CATALOG) "カタログに戻る" else "板一覧に戻る"
        },
        leaveThreadAtBottom = preferences[TOSHIAKI_DRAWER_RETURN_AT_BOTTOM_KEY] == "ON",
        onLeaveThread = {
            closeDrawerForNavigation()
            dispatch(ClassicEvent.Back)
        }
    )

}
