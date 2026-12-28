@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import com.valoser.futacha.shared.classic.TabUpdate
import com.valoser.futacha.shared.classic.isCompatTabProtected
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import coil3.ImageLoader
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.site.CanonicalThreadUrl
import com.valoser.futacha.shared.classic.toVisitedHistoryEntry
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.mergeCompatCatalogTab
import com.valoser.futacha.shared.classic.mergeCompatReopenedTab
import com.valoser.futacha.shared.classic.ClassicHost
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadOrigin
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.ClassicViewerCaller
import com.valoser.futacha.shared.classic.ClassicEvent
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicWorkspaceState
import com.valoser.futacha.shared.classic.distinctCompatTabs
import com.valoser.futacha.shared.classic.prependCompatTab
import com.valoser.futacha.shared.classic.ClassicDrawerPage
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.classic.reduceCompatibilityWorkspace
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.classic.toModernThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.classic.message
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.util.shouldResolveCatalogItemTitleFromHead
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlin.time.Clock
import com.valoser.futacha.shared.util.StateRef
import androidx.compose.material3.DrawerState
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import kotlinx.coroutines.CoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import com.valoser.futacha.shared.classic.ClosedTabBatch
import com.valoser.futacha.shared.classic.classicReferencedOwnPostTabKeys
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.ui.PostingInFlight
import kotlinx.coroutines.isActive

/**
 * Each thread tab keeps a SaveableStateProvider entry. Nothing removed the
 * entry of a closed tab, so the holder grew for the process lifetime and
 * bloated Android's saved-instance Bundle (TransactionTooLargeException).
 * Drop the entry once the tab is closed and can no longer be restored by Undo.
 */
@Composable
internal fun PruneCompatClosedTabSaveableState(
    holder: SaveableStateHolder,
    workspace: () -> ClassicWorkspaceState
) {
    val latestWorkspace = rememberUpdatedState(workspace)
    LaunchedEffect(holder) {
        val known = mutableSetOf<String>()
        snapshotFlow {
            val current = latestWorkspace.value()
            current.tabs.mapTo(mutableSetOf(), ClassicTab::key) to
                current.pendingClose?.tabs.orEmpty().mapTo(mutableSetOf()) { it.tab.key }
        }.distinctUntilChanged().collect { (open, pending) ->
            val stale = toshiakiStaleThreadStateKeys(known, open, pending)
            stale.forEach(holder::removeState)
            known.removeAll(stale)
            known.addAll(open)
        }
    }
}

/**
 * Removes own-post markers of threads that are no longer open, undo-able or in history, and catalog fetch counters of
 * deleted boards. Nothing else ever deleted these preference rows. Only references seen earlier in this composition count
 * as dropped, so an empty not-yet-loaded store is harmless. A dropped reference is a candidate, not a proof: the store
 * removes its marks only if nothing references it in the transaction that removes them (a tab closed into the history,
 * whose history row came more than the wait later, kept its marks), and a candidate stays until the store answered (a
 * failed removal used to be forgotten, and the marks stayed for good).
 */
@Composable
internal fun ToshiakiDroppedReferencePruneEffect(
    store: ClassicStore,
    active: Boolean,
    tabs: List<ClassicTab>,
    pendingClose: ClosedTabBatch?,
    histories: List<ClassicHistoryEntry>,
    boards: List<ClassicBoard>
) {
    val seen = remember(store) { ToshiakiSeenReferences() }
    LaunchedEffect(store, active, tabs, pendingClose, histories, boards) {
        if (!active) return@LaunchedEffect
        // Tab, history and board emissions of one operation arrive separately.
        delay(1_000)
        toshiakiRemoveDroppedMarkers(seen, store, tabs, pendingClose, histories, boards)
    }
}

/** One look of [ToshiakiDroppedReferencePruneEffect]: what went since the last look is asked about, with what is still asked. */
internal suspend fun toshiakiRemoveDroppedMarkers(
    seen: ToshiakiSeenReferences,
    store: ClassicStore,
    tabs: List<ClassicTab>,
    pendingClose: ClosedTabBatch?,
    histories: List<ClassicHistoryEntry>,
    boards: List<ClassicBoard>
) {
    val (tabKeys, boardKeys) = withContext(AppDispatchers.parsing) {
        classicReferencedOwnPostTabKeys(tabs, histories, pendingClose) to
            boards.mapTo(HashSet(), ClassicBoard::key)
    }
    seen.droppedTabKeys = toshiakiDroppedCandidates(seen.droppedTabKeys, seen.tabKeys, tabKeys)
    seen.droppedBoardKeys = toshiakiDroppedCandidates(seen.droppedBoardKeys, seen.boardKeys, boardKeys)
    seen.tabKeys = tabKeys
    seen.boardKeys = boardKeys
    val asked = seen.droppedTabKeys to seen.droppedBoardKeys
    if (asked.first.isEmpty() && asked.second.isEmpty()) return
    runSuspendCatchingPreservingCancellation { store.removeUnreferencedMarkers(asked.first, asked.second) }
        .onSuccess {
            // Answered: each was removed or is referenced again. Candidates found since stay.
            seen.droppedTabKeys -= asked.first
            seen.droppedBoardKeys -= asked.second
        }
        .onFailure { Logger.e("CompatibilityApp", "Stale own-post marker cleanup failed; tried again on the next change", it) }
}

/** The candidates after a look: those kept, plus what was referenced before and is not now, less what is referenced again. */
internal fun toshiakiDroppedCandidates(kept: Set<String>, before: Set<String>, now: Set<String>): Set<String> =
    (kept + (before - now)) - now

/**
 * The cache-server health check running in the app's scope, and the server it asks: one at a time; a check of another
 * server is stopped when a new one starts. Used on the main thread only.
 */
internal class ToshiakiCacheHealthRun {
    private var job: Job? = null
    private var url: String? = null

    fun isChecking(target: String): Boolean = job?.isActive == true && url == target

    fun start(target: String, launch: () -> Job) {
        job?.cancel()
        url = target
        job = launch()
    }

    fun stop() {
        job?.cancel()
        job = null
        url = null
    }
}

@Composable
internal fun ToshiakiReferenceTimerEffect(
    cacheStatusProbeJob: ToshiakiCacheHealthRun,
    httpClient: FutachaHttp?,
    appNavigation: ToshiakiAppNavigationState,
    latestCompatPreferencesRef: StateRef<Map<String, String>>,
    storeWork: ToshiakiStoreWork,
    preferencesLoadedRef: StateRef<Boolean>,
    referenceTimerHostActive: Boolean,
    scope: CoroutineScope,
    stateRef: StateRef<ClassicWorkspaceState>,
    store: ClassicStore,
) {
    var isCompatHostForeground by appNavigation.isCompatHostForegroundState
    val latestCompatPreferences by latestCompatPreferencesRef
    var preferencesLoaded by preferencesLoadedRef
    var state by stateRef
    LaunchedEffect(
        httpClient,
        store,
        isCompatHostForeground,
        state.host,
        referenceTimerHostActive,
        preferencesLoaded,
        // A change of the switch or of the address is looked at at once (a check of the earlier server says nothing of
        // the new one, and none runs while the switch is off).
        latestCompatPreferences[TOSHIAKI_CACHE_ENABLED_KEY],
        latestCompatPreferences[TOSHIAKI_CACHE_BASE_URL_KEY],
    ) {
        val client = httpClient ?: return@LaunchedEffect
        if (!isCompatHostForeground || !referenceTimerHostActive || !preferencesLoaded) {
            return@LaunchedEffect
        }
        val now = Clock.System.now().toEpochMilliseconds()
        val check = toshiakiCacheHealthCheckDue(latestCompatPreferences, now)
        if (check == null) {
            // Switched off: a check still running stops (its answer would not be stored anyway).
            if (latestCompatPreferences[TOSHIAKI_CACHE_ENABLED_KEY] != "ON") cacheStatusProbeJob.stop()
            return@LaunchedEffect
        }
        if (cacheStatusProbeJob.isChecking(check.url)) return@LaunchedEffect
        cacheStatusProbeJob.start(check.url) {
            scope.launch {
                storeWork.persist("cache-server status persistence") {
                    // Not stored when the switch or the address changed meanwhile: not a failure.
                    val _ = runToshiakiCacheHealthCheck(store, client, check, now)
                }
            }
        }
    }
}

@Composable
internal fun ToshiakiInitialThreadDeepLinkEffect(
    boardsRef: StateRef<List<ClassicBoard>>,
    boardsLoadedRef: StateRef<Boolean>,
    appDialogs: ToshiakiAppDialogState,
    initialThreadDeepLink: String?,
    initialThreadDeepLinkPreapprovedBoardRegistration: Boolean,
    onThreadDeepLinkConsumed: (String) -> Unit,
    openCanonicalThreadFn: (CanonicalThreadUrl, ClassicBoard, ClassicThreadOrigin, String?, Boolean, ((ToshiakiOpenEnd) -> Unit)?) -> Unit,
    postingInFlight: PostingInFlight?,
) {
    var boards by boardsRef
    var boardsLoaded by boardsLoadedRef
    var deepLinkError by appDialogs.deepLinkErrorState
    var pendingUnregisteredDeepLink by appDialogs.pendingUnregisteredDeepLinkState
    // Called after the effect's waits: the newest composition's step.
    val latestOpenCanonicalThreadFn by rememberUpdatedState(openCanonicalThreadFn)
    fun openCanonicalThread(parsed: CanonicalThreadUrl, board: ClassicBoard, origin: ClassicThreadOrigin = ClassicThreadOrigin.DEEP_LINK, title: String? = null, keepMixReturn: Boolean = false, onEnded: ((ToshiakiOpenEnd) -> Unit)? = null): Unit = latestOpenCanonicalThreadFn(parsed, board, origin, title, keepMixReturn, onEnded)
    val latestOnThreadDeepLinkConsumed by rememberUpdatedState(onThreadDeepLinkConsumed)
    LaunchedEffect(
        initialThreadDeepLink,
        initialThreadDeepLinkPreapprovedBoardRegistration,
        boards,
        boardsLoaded
    ) {
        val raw = initialThreadDeepLink?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (!boardsLoaded) return@LaunchedEffect
        postingInFlight?.awaitIdle()
        val parsed = canonicalizeSiteThreadUrlAsLegacy(raw)
        if (parsed == null) {
            deepLinkError = "スレッドURLを解釈できませんでした"
            latestOnThreadDeepLinkConsumed(raw)
            return@LaunchedEffect
        }
        val board = boards.firstOrNull { it.canonicalUrl == parsed.canonicalBoardUrl }
        if (board != null) {
            // Consumed however it ends: a link overtaken or failed stayed pending, and opened by itself at the next change
            // of the boards, over whatever was shown.
            openCanonicalThread(parsed, board) { _ ->
                latestOnThreadDeepLinkConsumed(raw)
            }
        } else if (initialThreadDeepLinkPreapprovedBoardRegistration) {
            val approvedBoard = ClassicBoard(
                key = compatBoardKey(parsed.canonicalBoardUrl),
                name = parsed.boardPath.substringAfterLast('/'),
                canonicalUrl = parsed.canonicalBoardUrl,
                originalUrl = parsed.canonicalBoardUrl,
                sortOrder = boards.size
            )
            openCanonicalThread(parsed, approvedBoard) { _ ->
                latestOnThreadDeepLinkConsumed(raw)
            }
        } else {
            pendingUnregisteredDeepLink = ToshiakiUnregisteredThreadRequest(raw, parsed)
        }
    }
}

@Composable
internal fun ToshiakiCatalogHost(
    archiveSearchHistory: List<String>,
    boardsRef: StateRef<List<ClassicBoard>>,
    catalogAiSlot: ToshiakiAiScreenCommandSlot,
    appNavigation: ToshiakiAppNavigationState,
    catalogImageLoader: ImageLoader,
    catalogSelectorOpenRef: StateRef<Boolean>,
    catalogStateHolder: SaveableStateHolder,
    checkAllTabsFn: (BoardRepository) -> Unit,
    closeDrawerForNavigation: () -> Unit,
    commonNg: ToshiakiCommonNg?,
    appDialogs: ToshiakiAppDialogState,
    dispatchFn: (ClassicEvent, Boolean) -> Unit,
    drawerState: DrawerState,
    historiesRef: StateRef<List<ClassicHistoryEntry>>,
    host: ClassicHost.Catalog,
    httpClient: FutachaHttp?,
    isAppUnlocked: Boolean,
    ngRulesRef: StateRef<List<ClassicNgRule>>,
    openPreferredDrawerFn: () -> Unit,
    preferencesRef: StateRef<Map<String, String>>,
    repository: BoardRepository?,
    restoreOptimisticTab: (String, List<ClassicTab>) -> Unit,
    scope: CoroutineScope,
    stateRef: StateRef<ClassicWorkspaceState>,
    stateStore: AppStateStore?,
    store: ClassicStore,
    toolbarItemsBySurface: Map<ClassicToolbarSurface, List<ClassicToolbarItem>>,
    toolbarLoadingStyle: String,
) {
    val catalogLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    var boards by boardsRef
    var catalogExplicitOpen by appNavigation.catalogExplicitOpenState
    var catalogSelectorOpen by catalogSelectorOpenRef
    var createdThreadTokens by appNavigation.createdThreadTokensState
    var deepLinkError by appDialogs.deepLinkErrorState
    var freshCatalogRevisions by appNavigation.freshCatalogRevisionsState
    var histories by historiesRef
    var ngRules by ngRulesRef
    var preferences by preferencesRef
    var state by stateRef
    var toolbarRefreshToken by appNavigation.toolbarRefreshTokenState
    fun checkAllTabs(activeRepository: BoardRepository): Unit = checkAllTabsFn(activeRepository)
    fun dispatch(requested: ClassicEvent, keepMixReturn: Boolean = false): Unit = dispatchFn(requested, keepMixReturn)
    fun openPreferredDrawer(): Unit = openPreferredDrawerFn()
    val board = boards.firstOrNull { it.key == host.boardKey }
    if (board == null) {
        LaunchedEffect(host.boardKey) { dispatch(ClassicEvent.OpenHost(ClassicHost.Main)) }
    } else if (toolbarItemsBySurface.isEmpty()) {
        // Do not compose a default toolbar and then replace it
        // after the database read. That one-frame fallback is the
        // icon flash visible when a custom toolbar is configured.
        ToshiakiLoadingIndicator(
            style = toolbarLoadingStyle,
            modifier = Modifier.fillMaxSize().testTag("compat-toolbar-loading"),
            size = 40.dp
        )
    } else {
        fun addCatalogItemAsTab(item: CatalogItem, navigate: Boolean, onAdded: () -> Unit = {}) {
            val parsed = canonicalizeSiteThreadUrlAsLegacy(item.threadUrl)
            if (parsed == null) {
                deepLinkError = "スレッドURLを解釈できませんでした"
                return
            }
            val now = Clock.System.now().toEpochMilliseconds()
            val tab = ClassicTab(
                key = compatTabKey(parsed.canonicalUrl),
                canonicalUrl = parsed.canonicalUrl,
                originalUrl = item.threadUrl,
                boardKey = board.key,
                boardName = board.name,
                threadNo = parsed.threadNo,
                title = item.title.orEmpty().ifBlank { "No.${parsed.threadNo}" },
                thumbnailUrl = item.thumbnailUrl,
                replyCount = item.replyCount,
                insertedAtEpochMillis = now,
                contentUpdatedAtEpochMillis = now
            )
            val entry = ClassicHistoryEntry(
                canonicalUrl = tab.canonicalUrl,
                originalUrl = tab.originalUrl,
                boardKey = tab.boardKey,
                boardName = tab.boardName,
                threadNo = tab.threadNo,
                title = tab.title,
                thumbnailUrl = tab.thumbnailUrl,
                replyCount = tab.replyCount,
                contentUpdatedAtEpochMillis = now
            )
            val previousTabs = state.tabs
            val durableTab = mergeCompatCatalogTab(
                existing = previousTabs.firstOrNull { it.key == tab.key },
                candidate = tab,
                markCatalogCountRead = navigate
            )
            state = state.copy(tabs = previousTabs.prependCompatTab(durableTab))
            // The tab is stored whatever comes next; it opens only while no later move was made (ScreenMoves).
            val move = if (navigate) appNavigation.moves.ask() else null
            scope.launch {
                try {
                    // 「タブに追加する」 keeps the tab the person is on selected (audit2 S17A-02).
                    catalogLastingWork.async { store.openTab(
                        durableTab, entry.takeIf { navigate }, select = move != null && appNavigation.moves.isLatest(move)
                    ) }.await()
                    onAdded()
                    if (move != null) appNavigation.moves.showIfLatest(move) {
                        dispatch(ClassicEvent.OpenThread(tab.key, ClassicThreadOrigin.CATALOG))
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    restoreOptimisticTab(tab.key, previousTabs)
                    deepLinkError = "スレッドを開けませんでした: ${failure.message.orEmpty()}"
                    Logger.e("CompatibilityApp", "Failed to open catalog thread", failure)
                    return@launch
                }
                // The thread is open now: a failed title repair leaves it as it is (L45: it said the thread
                // could not be opened and took its tab out of the list).
                try {
                    // Some img/dat catalog responses expose the
                    // reply count where the subject should be.  Do
                    // not make opening a thread wait for a second
                    // network request; repair the tab and history in
                    // place once the bounded head lookup completes.
                    val titleRepository = repository
                    if (
                        titleRepository != null &&
                        !isCompatFixtureBoard(board) &&
                        shouldResolveCatalogItemTitleFromHead(item.title, item.replyCount)
                    ) {
                        val resolvedTitle = withSilenceLimitOrNull(1_800L) {
                            runSuspendCatchingPreservingCancellation {
                                titleRepository.resolveCatalogDisplayTitle(
                                    board = board.originalUrl,
                                    item = item,
                                    allowFallbackHeadScan = true
                                )
                            }.getOrNull()
                        }?.takeIf(String::isNotBlank)
                        if (resolvedTitle != null && resolvedTitle != tab.title) {
                            // Patch only the title onto the current tab: the merged
                            // favourite/read state must stay, and a tab closed during
                            // the lookup must not come back.
                            state = state.copy(
                                tabs = state.tabs.map { current ->
                                    if (current.key == tab.key) current.copy(title = resolvedTitle) else current
                                }
                            )
                            when (catalogLastingWork.async { store.updateTabIfPresent(tab.key) { current ->
                                current.takeIf { it.title != resolvedTitle }?.copy(title = resolvedTitle)
                            } }.await()) {
                                // The history keeps its own row whether the tab is open or was closed meanwhile.
                                TabUpdate.Written, TabUpdate.Unchanged, TabUpdate.Gone -> Unit
                            }
                            if (navigate) store.upsertHistory(entry.copy(title = resolvedTitle))
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    Logger.w("CompatibilityApp", "Could not repair the opened thread's title: ${failure.message.orEmpty()}")
                }
            }
        }
        catalogStateHolder.SaveableStateProvider("catalog:${board.key}") {
        CompositionLocalProvider(LocalFutachaImageLoader provides catalogImageLoader) {
        ToshiakiCatalogScreen(
            data = ToshiakiCatalogScreenData(
                board = board,
                boards = boards,
                isDrawerOpen = drawerState.currentValue == DrawerValue.Open,
                platformAiCommand = catalogAiSlot.deliverable(isAppUnlocked),
                toolbarRefreshToken = toolbarRefreshToken,
                initialToolbarItems = toolbarItemsBySurface[ClassicToolbarSurface.CATALOG],
                preferences = preferences,
                ngRules = ngRules,
                commonNgRules = commonNg?.filterRules.orEmpty(),
                catalogExtraModesEnabled = stateStore != null,
                tabs = distinctCompatTabs(state.tabs),
                activeTabKey = state.activeTabKey,
                archiveBaseUrl = preferences[TOSHIAKI_CACHE_BASE_URL_KEY],
                archiveSearchHistory = archiveSearchHistory,
                archiveSearchNoticeHidden = preferences[TOSHIAKI_ARCHIVE_SEARCH_NOTICE_HIDDEN_KEY] == "ON",
                localHistory = histories,
                freshSnapshotRevision = freshCatalogRevisions[board.key],
                selectorOpen = catalogSelectorOpen,
                canUndoClose = state.pendingClose != null,
                createdThreadToken = createdThreadTokens[board.key] ?: 0L,
                explicitCatalogOpen = catalogExplicitOpen,
            ),
            actions = ToshiakiCatalogScreenActions(
                onPlatformAiCommandConsumed = { command -> catalogAiSlot.consume(command) },
                onOpenCommonNg = commonNg?.let { ng -> { ng.open(ToshiakiCommonNgTarget.CATALOG) } },
                onFreshSnapshotCommitted = { boardKey, revision ->
                    freshCatalogRevisions = freshCatalogRevisions + (boardKey to revision)
                },
                onToggleSelector = {
                    val next = !catalogSelectorOpen
                    catalogSelectorOpen = next
                    state = reduceCompatibilityWorkspace(
                        state,
                        ClassicEvent.SetSelector(next, state.selectorPresentation)
                    ).state
                },
                onBack = { dispatch(ClassicEvent.Back) },
                onBoardSelected = { selected ->
                    dispatch(ClassicEvent.OpenCatalog(selected.key))
                },
                onOpenDrawer = { openPreferredDrawer() },
                onCloseDrawer = { dispatch(ClassicEvent.CloseDrawer) },
                onOpenWatcher = { dispatch(ClassicEvent.OpenDrawer(ClassicDrawerPage.WATCHER)) },
                onCheckUpdates = { repository?.let { checkAllTabs(it) } },
                onOpenSettings = {
                    closeDrawerForNavigation()
                    dispatch(ClassicEvent.OpenHost(ClassicHost.Settings(origin = host)))
                },
                onOpenDisplayOptions = {
                    dispatch(
                        ClassicEvent.OpenHost(
                            ClassicHost.Settings(path = "catalog", origin = host)
                        )
                    )
                },
                onOpenHelp = { dispatch(ClassicEvent.OpenHost(ClassicHost.Help(host))) },
                onToolbarEdit = {
                    dispatch(
                        ClassicEvent.OpenHost(
                            ClassicHost.ToolbarEditor(ClassicToolbarSurface.CATALOG, host)
                        )
                    )
                },
                onOpenBuild = { dispatch(ClassicEvent.OpenHost(ClassicHost.PostBuild(board.key))) },
                onOpenThread = { item -> addCatalogItemAsTab(item, navigate = true) },
                onAddTab = { item, onAdded -> addCatalogItemAsTab(item, navigate = false, onAdded) },
                onSelectTab = { tab ->
                    dispatch(ClassicEvent.OpenThread(tab.key, ClassicThreadOrigin.CATALOG))
                },
                onCloseTab = { tab ->
                    dispatch(ClassicEvent.CloseTab(tab.key, Clock.System.now().toEpochMilliseconds()))
                },
                onUndoClose = { dispatch(ClassicEvent.UndoClose) },
            ),
            parts = ToshiakiCatalogScreenParts(
                store = store,
                repository = repository,
                httpClient = httpClient,
            ),
        )
        }
        }
    }
}

@Composable
internal fun ToshiakiThreadHost(
    archiveSearchHistory: List<String>,
    boardsRef: StateRef<List<ClassicBoard>>,
    checkAllTabsFn: (BoardRepository) -> Unit,
    closeDrawerForNavigation: () -> Unit,
    commonNg: ToshiakiCommonNg?,
    cookieRepository: CookieRepository?,
    appDialogs: ToshiakiAppDialogState,
    dispatchFn: (ClassicEvent, Boolean) -> Unit,
    appNavigation: ToshiakiAppNavigationState,
    drawerState: DrawerState,
    fileSystem: FileSystem?,
    historiesRef: StateRef<List<ClassicHistoryEntry>>,
    host: ClassicHost.ThreadWorkspace,
    httpClient: FutachaHttp?,
    isAppUnlocked: Boolean,
    latestThreadScrollAnchors: MutableMap<String, ScrollAnchor>,
    storeWork: ToshiakiStoreWork,
    ngRulesRef: StateRef<List<ClassicNgRule>>,
    onArchiveReportEnqueued: (Int) -> Unit,
    openCanonicalThreadFn: (CanonicalThreadUrl, ClassicBoard, ClassicThreadOrigin, String?, Boolean, ((ToshiakiOpenEnd) -> Unit)?) -> Unit,
    openPreferredDrawerFn: () -> Unit,
    pageSaves: ToshiakiPageSaves,
    pendingPostRefreshTabs: MutableSet<String>,
    preferencesRef: StateRef<Map<String, String>>,
    repository: BoardRepository?,
    restoreOptimisticTab: (String, List<ClassicTab>) -> Unit,
    saveNotices: ToshiakiSaveNotices,
    scope: CoroutineScope,
    settleDrawerPreviewFn: (Float, Boolean) -> Unit,
    stateRef: StateRef<ClassicWorkspaceState>,
    stateStore: AppStateStore?,
    store: ClassicStore,
    threadAiSlot: ToshiakiAiScreenCommandSlot,
    threadReturn: ToshiakiThreadReturnTracker,
    threadSelectorOpenRef: StateRef<Boolean>,
    threadStateHolder: SaveableStateHolder,
    toolbarItemsBySurface: Map<ClassicToolbarSurface, List<ClassicToolbarItem>>,
    toolbarLoadingStyle: String,
) {
    var boards by boardsRef
    var deepLinkError by appDialogs.deepLinkErrorState
    var drawerPreviewOffsetPx by appNavigation.drawerPreviewOffsetPxState
    var histories by historiesRef
    var ngRules by ngRulesRef
    var preferences by preferencesRef
    var scrollToBottomRequest by appNavigation.scrollToBottomRequestState
    var state by stateRef
    var threadDrawerOpeningAllowed by appNavigation.threadDrawerOpeningAllowedState
    var threadRefreshToken by appNavigation.threadRefreshTokenState
    var threadSelectorOpen by threadSelectorOpenRef
    var toolbarRefreshToken by appNavigation.toolbarRefreshTokenState
    fun checkAllTabs(activeRepository: BoardRepository): Unit = checkAllTabsFn(activeRepository)
    fun dispatch(requested: ClassicEvent, keepMixReturn: Boolean = false): Unit = dispatchFn(requested, keepMixReturn)
    fun openCanonicalThread(parsed: CanonicalThreadUrl, board: ClassicBoard, origin: ClassicThreadOrigin = ClassicThreadOrigin.DEEP_LINK, title: String? = null, keepMixReturn: Boolean = false, onEnded: ((ToshiakiOpenEnd) -> Unit)? = null): Unit = openCanonicalThreadFn(parsed, board, origin, title, keepMixReturn, onEnded)
    fun openPreferredDrawer(): Unit = openPreferredDrawerFn()
    fun settleDrawerPreview(targetPx: Float, openAfter: Boolean = false): Unit = settleDrawerPreviewFn(targetPx, openAfter)
    val tab = state.tabs.firstOrNull { it.key == state.activeTabKey }
    // Back from this thread's own viewer, gallery, settings, help, editor or post screen: not a visit.
    // Recording it again lifted a history deletion made meanwhile (audit2 S17A-01). Taken here, during
    // composition: inside the effect the SideEffect below has already moved the tracker on.
    val visitRecordSuppressed = remember(tab?.key) {
        tab != null && threadReturn.returnsWithoutOpening(tab.key)
    }
    // Asked as the tab appears (the person's open): a deletion made in the AppState modes since then stays.
    val visitRequest = remember(tab?.key) { stateStore?.askHistoryReopen() }
    LaunchedEffect(tab?.key) {
        tab?.takeUnless { visitRecordSuppressed }?.let { visibleTab ->
            val visit = visibleTab.toVisitedHistoryEntry(Clock.System.now().toEpochMilliseconds())
            storeWork.persist("history visit") {
                // Opened again here: the AppState modes forget its deletion as well (plan 1-5), whatever
                // the times. First: the shared history copy takes the row there as soon as it is written
                // below, and refused it while the tombstone was still there.
                stateStore?.let { modern ->
                    val modernRows = com.valoser.futacha.shared.classic.mergeCompatibilityHistory(
                        emptyList(), listOf(visit), modern.readBoards()
                    ) + listOfNotNull(visit.toModernThreadHistoryEntry())
                    modern.forgetHistoryTombstones(modernRows, requireNotNull(visitRequest))
                }
                store.recordHistoryVisit(visit)
            }
        }
    }
    if (tab == null) {
        LaunchedEffect(state.activeTabKey) { dispatch(ClassicEvent.OpenHost(ClassicHost.Main)) }
    } else if (toolbarItemsBySurface.isEmpty()) {
        ToshiakiLoadingIndicator(
            style = toolbarLoadingStyle,
            modifier = Modifier.fillMaxSize().testTag("compat-toolbar-loading"),
            size = 40.dp
        )
    } else {
        val threadBoard = boards.firstOrNull { it.key == tab.boardKey }
        val threadRepository = if (threadBoard != null && isCompatFixtureBoard(threadBoard)) {
            remember(threadBoard.key) { FakeBoardRepository() }
        } else {
            repository
        }
        // Back from this thread's own viewer, gallery, settings, help or editor: not an opening (7.6).
        val reloadOnOpenSuppressed = remember(tab.key) { threadReturn.returnsFromOwnChild(tab.key) }
        val openingVisit = remember(tab.key) { threadReturn.openingVisit(tab.key) }
        SideEffect { threadReturn.lastThreadTabKey = tab.key }
        threadStateHolder.SaveableStateProvider(tab.key) {
            val quickReply = rememberToshiakiQuickReply(tab.key, preferences, store, storeWork, fileSystem, appNavigation.moves) {
                dispatch(ClassicEvent.OpenHost(ClassicHost.Post(tab.key, host.origin)))
            }
            ToshiakiThreadScreen(
                data = ToshiakiThreadScreenData(
                    tab = tab,
                    tabProtected = preferences.isCompatTabProtected(tab.key),
                    tabs = distinctCompatTabs(state.tabs),
                    isDrawerOpen = drawerState.currentValue == DrawerValue.Open,
                    toolbarRefreshToken = toolbarRefreshToken,
                    initialToolbarItems = toolbarItemsBySurface[ClassicToolbarSurface.THREAD],
                    threadRefreshToken = threadRefreshToken,
                    reloadOnOpenSuppressed = reloadOnOpenSuppressed,
                    openingVisit = openingVisit,
                    archiveBaseUrl = preferences[TOSHIAKI_CACHE_BASE_URL_KEY],
                    archiveSearchHistory = archiveSearchHistory,
                    archiveSearchNoticeHidden = preferences[TOSHIAKI_ARCHIVE_SEARCH_NOTICE_HIDDEN_KEY] == "ON",
                    localHistory = histories,
                    preferences = preferences,
                    ngRules = ngRules,
                    commonNgRules = commonNg?.filterRules.orEmpty(),
                    selectorOpen = threadSelectorOpen,
                    selectorPresentation = state.selectorPresentation,
                    platformAiCommand = threadAiSlot.deliverable(isAppUnlocked),
                    scrollToBottomRequest = scrollToBottomRequest?.takeIf { it.first == tab.key }?.second,
                    canUndoClose = state.pendingClose != null,
                ),
                actions = ToshiakiThreadScreenActions(
                    onDrawerGestureAvailabilityChanged = { threadDrawerOpeningAllowed = it },
                    postRefreshRequested = { tab.key in pendingPostRefreshTabs },
                    onPostRefreshed = { val _ = pendingPostRefreshTabs.remove(tab.key) },
                    onSaveNotice = { saveNotices.offer(it) },
                    onOpenCommonNg = commonNg?.let { ng -> { ng.open(ToshiakiCommonNgTarget.THREAD) } },
                    onPlatformAiCommandConsumed = { consumed -> threadAiSlot.consume(consumed) },
                    onToggleSelector = {
                        val next = !threadSelectorOpen
                        threadSelectorOpen = next
                        state = reduceCompatibilityWorkspace(
                            state,
                            ClassicEvent.SetSelector(next, state.selectorPresentation)
                        ).state
                    },
                    onSelectTab = { selected ->
                        state = state.copy(
                            tabs = state.tabs.map { current ->
                                if (current.key == selected.key) selected else current
                            }
                        )
                        dispatch(ClassicEvent.SelectTab(selected.key))
                    },
                    onPersistScrollAnchor = { tabKey, anchor ->
                        latestThreadScrollAnchors[tabKey] = anchor
                        storeWork.launchUnasked("scroll position persistence") {
                            store.updateScrollAnchor(tabKey, anchor)
                        }
                    },
                    onScrollAnchorObserved = { tabKey, anchor ->
                        latestThreadScrollAnchors[tabKey] = anchor
                    },
                    onCloseTab = { selected ->
                        dispatch(ClassicEvent.CloseTab(selected.key, Clock.System.now().toEpochMilliseconds()))
                    },
                    onOpenDrawer = { openPreferredDrawer() },
                    onCloseDrawer = { dispatch(ClassicEvent.CloseDrawer) },
                    onCheckUpdates = { threadRepository?.let { checkAllTabs(it) } },
                    onOpenSettings = {
                        closeDrawerForNavigation()
                        dispatch(ClassicEvent.OpenHost(ClassicHost.Settings(origin = host)))
                    },
                    onOpenDisplayOptions = {
                        dispatch(
                            ClassicEvent.OpenHost(
                                ClassicHost.Settings(path = "thread", origin = host)
                            )
                        )
                    },
                    onOpenHelp = { dispatch(ClassicEvent.OpenHost(ClassicHost.Help(host))) },
                    onToolbarEdit = {
                        dispatch(
                            ClassicEvent.OpenHost(
                                ClassicHost.ToolbarEditor(ClassicToolbarSurface.THREAD, host)
                            )
                        )
                    },
                    onOpenPost = { dispatch(ClassicEvent.OpenHost(ClassicHost.Post(tab.key, host.origin))) },
                    onOpenPostWithText = { text, placement ->
                    // The draft is stored whatever comes next; the reply screen opens only while no later move was made.
                    val move = appNavigation.moves.ask()
                    storeWork.launchTold("reply draft persistence", "返信画面を開けませんでした") {
                        // Read and written in one change: what the form wrote meanwhile is the base, never an older copy.
                        val now = Clock.System.now().toEpochMilliseconds()
                        val _ = store.editDraft(tab.key) { old ->
                            com.valoser.futacha.shared.classic.classicDraftWithOpeningText(old, tab.key, text, placement, now)
                        }
                        appNavigation.moves.showIfLatest(move) { dispatch(ClassicEvent.OpenHost(ClassicHost.Post(tab.key, host.origin))) }
                    }
                },
                    onQuickReply = quickReply,
                    onOpenGallery = {
                    // 18-20: the toolbar opens the gallery near the post being read.
                    val reading = (latestThreadScrollAnchors[tab.key] ?: tab.scrollAnchor).postNo
                    dispatch(ClassicEvent.OpenHost(ClassicHost.Gallery(tab.key, threadOrigin = host.origin, readingPostNo = reading)))
                },
                    onOpenViewer = { index, postNo ->
                    dispatch(
                        ClassicEvent.OpenHost(
                            ClassicHost.Viewer(
                                tabKey = tab.key,
                                index = index,
                                caller = ClassicViewerCaller.THREAD,
                                postNo = postNo,
                                threadOrigin = host.origin
                            )
                        )
                    )
                },
                    onOpenSingleViewer = { mediaUrl, postNo, sourcePosition ->
                    dispatch(
                        ClassicEvent.OpenHost(
                            ClassicHost.Viewer(
                                tabKey = tab.key,
                                index = 0,
                                caller = ClassicViewerCaller.THREAD,
                                postNo = postNo,
                                directMediaUrl = mediaUrl,
                                directSourcePosition = sourcePosition,
                                threadOrigin = host.origin
                            )
                        )
                    )
                },
                    onOpenInlineUrl = { rawUrl ->
                    when (
                        val route = com.valoser.futacha.shared.classic.resolveCompatInlineUrlRoute(
                            rawUrl,
                            boards.associate { it.canonicalUrl to it.key }
                        )
                    ) {
                        com.valoser.futacha.shared.classic.ClassicInlineUrlRoute.External -> false
                        is com.valoser.futacha.shared.classic.ClassicInlineUrlRoute.UnregisteredThread -> {
                            deepLinkError = "未登録の板です"
                            true
                        }
                        is com.valoser.futacha.shared.classic.ClassicInlineUrlRoute.RegisteredThread -> {
                            boards.firstOrNull { it.key == route.boardKey }?.let { board ->
                                state.tabs.firstOrNull {
                                    it.canonicalUrl == route.thread.canonicalUrl
                                }?.let { existing ->
                                    dispatch(ClassicEvent.OpenThread(existing.key, host.origin), keepMixReturn = true)
                                } ?: openCanonicalThread(route.thread, board, host.origin, keepMixReturn = true)
                            } ?: run {
                                deepLinkError = "未登録の板です"
                            }
                            true
                        }
                    }
                },
                    onUndoClose = { dispatch(ClassicEvent.UndoClose) },
                    onArchiveReportEnqueued = onArchiveReportEnqueued,
                    onOpenArchiveItem = { item ->
                    val sourceUrl = buildCompatArchiveSourceThreadUrl(item)
                    val parsed = sourceUrl?.let(::canonicalizeSiteThreadUrlAsLegacy)
                    if (parsed == null) {
                        deepLinkError = "検索結果URLを解釈できませんでした"
                        return@ToshiakiThreadScreenActions
                    }
                    val matchingBoard = boards.firstOrNull { board ->
                        com.valoser.futacha.shared.network.extractPastSearchScope(board.originalUrl)?.let { archiveScope ->
                            archiveScope.server == item.server && archiveScope.board == item.board
                        } == true
                        // A board whose address says no place of the archive cannot be compared: the thread's own, as searched.
                    } ?: boards.firstOrNull {
                        it.key == tab.boardKey && com.valoser.futacha.shared.network.extractPastSearchScope(it.originalUrl) == null
                    }
                    if (matchingBoard == null) {
                        // Opened as the board on show, a reply would go to that board with another board's thread number.
                        deepLinkError = "未登録の板です"
                        return@ToshiakiThreadScreenActions
                    }
                    val board: com.valoser.futacha.shared.classic.ClassicBoard = matchingBoard
                    val now = Clock.System.now().toEpochMilliseconds()
                    val openedTab = ClassicTab(
                        key = compatTabKey(parsed.canonicalUrl),
                        canonicalUrl = parsed.canonicalUrl,
                        originalUrl = sourceUrl,
                        boardKey = board.key,
                        boardName = board.name,
                        threadNo = parsed.threadNo,
                        title = item.title.orEmpty().ifBlank { "No.${parsed.threadNo}" },
                        thumbnailUrl = item.threadThumbUrl,
                        replyCount = item.replyCount,
                        insertedAtEpochMillis = now,
                        contentUpdatedAtEpochMillis = now
                    )
                    val history = ClassicHistoryEntry(
                        canonicalUrl = openedTab.canonicalUrl,
                        originalUrl = openedTab.originalUrl,
                        boardKey = openedTab.boardKey,
                        boardName = openedTab.boardName,
                        threadNo = openedTab.threadNo,
                        title = openedTab.title,
                        thumbnailUrl = openedTab.thumbnailUrl,
                        replyCount = openedTab.replyCount,
                        contentUpdatedAtEpochMillis = now
                    )
                    val previousTabs = state.tabs
                    val durableTab = mergeCompatReopenedTab(
                        previousTabs.firstOrNull { it.key == openedTab.key }, openedTab
                    )
                    state = state.copy(tabs = previousTabs.prependCompatTab(durableTab))
                    // The tab is stored whatever comes next; it opens only while no later move was made (ScreenMoves).
                    val move = appNavigation.moves.ask()
                    scope.launch {
                        try {
                            storeWork.scope.async { store.openTab(mergeCompatReopenedTab(
                                store.tabs.first().firstOrNull { it.key == openedTab.key }, openedTab
                            ), history, select = appNavigation.moves.isLatest(move)) }.await()
                            appNavigation.moves.showIfLatest(move) {
                                dispatch(ClassicEvent.OpenThread(openedTab.key, ClassicThreadOrigin.CATALOG))
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Throwable) {
                            restoreOptimisticTab(openedTab.key, previousTabs)
                            deepLinkError = "過去ログのスレッドを開けませんでした: ${failure.message.orEmpty()}"
                            Logger.e("CompatibilityApp", "Failed to open archive thread", failure)
                        }
                    }
                },
                    onBack = {
                        // Android 11 may deliver Back after the edge
                        // recognizer has already moved the preview but
                        // before the exclusion rect wins. Treat that
                        // Back as a cancelled drawer drag; navigating
                        // to Catalog here is the original #36 failure.
                        if (drawerState.isClosed && drawerPreviewOffsetPx > 0f) {
                            settleDrawerPreview(0f)
                        } else {
                            dispatch(ClassicEvent.Back)
                        }
                    },
                ),
                parts = ToshiakiThreadScreenParts(
                    stateStore = stateStore,
                    repository = threadRepository,
                    httpClient = httpClient,
                    cookieRepository = cookieRepository,
                    fileSystem = fileSystem,
                    longRunningScope = com.valoser.futacha.shared.ui.rememberLastingWork(),
                    pageSaves = pageSaves,
                    store = store,
                ),
            )
        }
    }
}

@Composable
internal fun ToshiakiPostHost(
    appVersion: String,
    boardsRef: StateRef<List<ClassicBoard>>,
    dispatchFn: (ClassicEvent, Boolean) -> Unit,
    fileSystem: FileSystem?,
    host: ClassicHost.Post,
    httpClient: FutachaHttp?,
    pendingPostRefreshTabs: MutableSet<String>,
    preferencesRef: StateRef<Map<String, String>>,
    repository: BoardRepository?,
    saveNotices: ToshiakiSaveNotices,
    scope: CoroutineScope,
    stateRef: StateRef<ClassicWorkspaceState>,
    stateStore: AppStateStore?,
    store: ClassicStore,
    appNavigation: ToshiakiAppNavigationState,
) {
    var boards by boardsRef
    var preferences by preferencesRef
    var state by stateRef
    var threadRefreshToken by appNavigation.threadRefreshTokenState
    var toolbarRefreshToken by appNavigation.toolbarRefreshTokenState
    fun dispatch(requested: ClassicEvent, keepMixReturn: Boolean = false): Unit = dispatchFn(requested, keepMixReturn)
    val tab = state.tabs.firstOrNull { it.key == host.tabKey }
    val board = tab?.let { active -> boards.firstOrNull { it.key == active.boardKey } }
    if (tab == null || board == null) {
        LaunchedEffect(host.tabKey) { dispatch(ClassicEvent.Back) }
    } else {
            ToshiakiPostScreen(
                tab = tab,
                board = board,
                repository = if (isCompatFixtureBoard(board)) {
                    remember(board.key) { FakeBoardRepository() }
                } else repository,
                httpClient = httpClient,
                store = store,
                stateStore = stateStore,
            toolbarRefreshToken = toolbarRefreshToken,
            onPostSent = {
                pendingPostRefreshTabs.add(tab.key)
                threadRefreshToken += 1L
            },
            preferences = preferences,
            appVersion = appVersion,
            fileSystem = fileSystem,
            onToolbarEdit = {
                dispatch(
                    ClassicEvent.OpenHost(
                        ClassicHost.ToolbarEditor(ClassicToolbarSurface.POST, host)
                    )
                )
            },
            onOpenDrawing = {
                dispatch(ClassicEvent.OpenHost(ClassicHost.PostDrawing(host)))
            },
            onOpenHelp = {
                dispatch(ClassicEvent.OpenHost(ClassicHost.Help(host)))
            },
            // The draft is written as the screen is left, after it is gone (L52).
            lastingScope = com.valoser.futacha.shared.ui.rememberLastingWork(),
            // A send's failure after the screen went stays readable until closed (L157).
            onLastingNotice = { saveNotices.offer(it) },
            onBack = { dispatch(ClassicEvent.Back) }
        )
    }
}

@Composable
internal fun ToshiakiPostBuildHost(
    appVersion: String,
    boardsRef: StateRef<List<ClassicBoard>>,
    appNavigation: ToshiakiAppNavigationState,
    appDialogs: ToshiakiAppDialogState,
    dispatchFn: (ClassicEvent, Boolean) -> Unit,
    fileSystem: FileSystem?,
    host: ClassicHost.PostBuild,
    httpClient: FutachaHttp?,
    preferencesRef: StateRef<Map<String, String>>,
    repository: BoardRepository?,
    restoreOptimisticTab: (String, List<ClassicTab>) -> Unit,
    saveNotices: ToshiakiSaveNotices,
    scope: CoroutineScope,
    stateRef: StateRef<ClassicWorkspaceState>,
    stateStore: AppStateStore?,
    store: ClassicStore,
) {
    val postBuildLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    var boards by boardsRef
    var createdThreadTokens by appNavigation.createdThreadTokensState
    var deepLinkError by appDialogs.deepLinkErrorState
    var preferences by preferencesRef
    var state by stateRef
    var toolbarRefreshToken by appNavigation.toolbarRefreshTokenState
    fun dispatch(requested: ClassicEvent, keepMixReturn: Boolean = false): Unit = dispatchFn(requested, keepMixReturn)
    val board = boards.firstOrNull { it.key == host.boardKey }
    if (board == null) {
        LaunchedEffect(host.boardKey) { dispatch(ClassicEvent.Back) }
    } else {
        val placeholder = remember(board.key) {
            ClassicTab(
                key = "build:${board.key}",
                canonicalUrl = "${board.canonicalUrl}build",
                originalUrl = board.originalUrl,
                boardKey = board.key,
                boardName = board.name,
                threadNo = "",
                title = "スレ立て",
                insertedAtEpochMillis = 0L,
                contentUpdatedAtEpochMillis = 0L
            )
        }
        ToshiakiPostScreen(
            tab = placeholder,
            board = board,
            repository = if (isCompatFixtureBoard(board)) {
                remember(board.key) { FakeBoardRepository() }
            } else repository,
            httpClient = httpClient,
            store = store,
            stateStore = stateStore,
            toolbarRefreshToken = toolbarRefreshToken,
            preferences = preferences,
            appVersion = appVersion,
            fileSystem = fileSystem,
            isBuild = true,
            onToolbarEdit = {
                dispatch(
                    ClassicEvent.OpenHost(
                        ClassicHost.ToolbarEditor(ClassicToolbarSurface.POST, host)
                    )
                )
            },
            onBuildCreated = { rawThreadId ->
                createdThreadTokens = createdThreadTokens + (board.key to ((createdThreadTokens[board.key] ?: 0L) + 1L))
                val created = toshiakiCreatedThreadOf(board.canonicalUrl, rawThreadId)
                if (created == null) {
                    dispatch(ClassicEvent.OpenHost(ClassicHost.Catalog(board.key)))
                } else {
                    val (threadId, threadUrl) = created
                    val now = Clock.System.now().toEpochMilliseconds()
                    val createdTab = ClassicTab(
                        key = compatTabKey(threadUrl),
                        canonicalUrl = threadUrl,
                        originalUrl = threadUrl,
                        boardKey = board.key,
                        boardName = board.name,
                        threadNo = threadId,
                        title = "No.$threadId",
                        insertedAtEpochMillis = now,
                        contentUpdatedAtEpochMillis = now
                    )
                    val entry = ClassicHistoryEntry(
                        canonicalUrl = threadUrl,
                        originalUrl = threadUrl,
                        boardKey = board.key,
                        boardName = board.name,
                        threadNo = threadId,
                        title = createdTab.title,
                        contentUpdatedAtEpochMillis = now
                    )
                    val previousTabs = state.tabs
                    val durableTab = previousTabs.firstOrNull { it.key == createdTab.key }
                        ?.let { createdTab.copy(scrollAnchor = it.scrollAnchor) }
                        ?: createdTab
                    state = state.copy(tabs = previousTabs.prependCompatTab(durableTab))
                    // The thread the person made: its tab is stored whatever comes next, and it (or, when its tab
                    // cannot be stored, the catalog) is shown only while no later move was made (ScreenMoves).
                    val move = appNavigation.moves.ask()
                    scope.launch {
                        try {
                            postBuildLastingWork.async { store.openTab(createdTab, entry, select = appNavigation.moves.isLatest(move)) }.await()
                            appNavigation.moves.showIfLatest(move) {
                                dispatch(ClassicEvent.OpenThread(createdTab.key, ClassicThreadOrigin.CATALOG))
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Throwable) {
                            restoreOptimisticTab(createdTab.key, previousTabs)
                            deepLinkError = "作成したスレッドを開けませんでした: ${failure.message.orEmpty()}"
                            Logger.e("CompatibilityApp", "Failed to open created thread", failure)
                            // The thread already exists on the server: leave the post form
                            // (its text would otherwise invite a duplicate) and show the catalog.
                            appNavigation.moves.showIfLatest(move) { dispatch(ClassicEvent.OpenHost(ClassicHost.Catalog(board.key))) }
                        }
                    }
                }
            },
            onOpenDrawing = {
                dispatch(ClassicEvent.OpenHost(ClassicHost.PostDrawing(host)))
            },
            onOpenHelp = {
                dispatch(ClassicEvent.OpenHost(ClassicHost.Help(host)))
            },
            // The draft is written as the screen is left, after it is gone (L52).
            lastingScope = com.valoser.futacha.shared.ui.rememberLastingWork(),
            // A send's failure after the screen went stays readable until closed (L157).
            onLastingNotice = { saveNotices.offer(it) },
            onBack = { dispatch(ClassicEvent.Back) }
        )
    }
}

@Composable
internal fun ToshiakiGalleryHost(
    apngMarkerCache: ToshiakiApngMarkerCache,
    closeDrawerForNavigation: () -> Unit,
    commonNg: ToshiakiCommonNg?,
    cookieRepository: CookieRepository?,
    dispatchFn: (ClassicEvent, Boolean) -> Unit,
    fileSystem: FileSystem?,
    host: ClassicHost.Gallery,
    httpClient: FutachaHttp?,
    mediaReturnState: ToshiakiMediaReturnState,
    ngRulesRef: StateRef<List<ClassicNgRule>>,
    preferencesRef: StateRef<Map<String, String>>,
    saveNotices: ToshiakiSaveNotices,
    scope: CoroutineScope,
    stateRef: StateRef<ClassicWorkspaceState>,
    store: ClassicStore,
) {
    var ngRules by ngRulesRef
    var preferences by preferencesRef
    var state by stateRef
    fun dispatch(requested: ClassicEvent, keepMixReturn: Boolean = false): Unit = dispatchFn(requested, keepMixReturn)
    val galleryTab = state.tabs.firstOrNull { it.key == host.tabKey }
    if (galleryTab == null) {
        LaunchedEffect(host.tabKey) { dispatch(ClassicEvent.Back) }
    } else {
        ToshiakiGalleryScreen(
            tab = galleryTab,
            initialIndex = host.index,
            initialPostNo = host.postNo,
            readingPostNo = host.readingPostNo,
            centerOnOpen = host.centerOnOpen,
            gridState = mediaReturnState.galleryGridState,
            restoreInitialPosition = !mediaReturnState.galleryInitialPositionApplied,
            onInitialPositionRestored = { mediaReturnState.galleryInitialPositionApplied = true },
            store = store,
            preferences = preferences,
            ngRules = ngRules,
            commonNgRules = commonNg?.filterRules.orEmpty(),
            httpClient = httpClient,
            apngMarkerCache = apngMarkerCache,
            fileSystem = fileSystem,
            cookieRepository = cookieRepository,
            onOpenViewer = { index, postNo ->
                dispatch(
                    ClassicEvent.OpenHost(
                        ClassicHost.Viewer(
                            tabKey = host.tabKey,
                            index = index,
                            caller = ClassicViewerCaller.GALLERY,
                            postNo = postNo,
                            threadOrigin = host.threadOrigin
                        )
                    )
                )
            },
            onOpenSettings = {
                closeDrawerForNavigation()
                dispatch(ClassicEvent.OpenHost(ClassicHost.Settings(path = "viewer", origin = host)))
            },
            onOpenCommonSettings = {
                closeDrawerForNavigation()
                dispatch(ClassicEvent.OpenHost(ClassicHost.Settings(origin = host)))
            },
            onOpenHelp = {
                dispatch(ClassicEvent.OpenHost(ClassicHost.Help(host)))
            },
            saveCoroutineScope = com.valoser.futacha.shared.ui.rememberLastingWork(),
            onSaveNotice = { saveNotices.offer(it) },
            onBack = { dispatch(ClassicEvent.Back) }
        )
    }
}

@Composable
internal fun ToshiakiViewerHost(
    closeDrawerForNavigation: () -> Unit,
    commonNg: ToshiakiCommonNg?,
    cookieRepository: CookieRepository?,
    dispatchFn: (ClassicEvent, Boolean) -> Unit,
    fileSystem: FileSystem?,
    host: ClassicHost.Viewer,
    httpClient: FutachaHttp?,
    latestThreadScrollAnchors: MutableMap<String, ScrollAnchor>,
    storeWork: ToshiakiStoreWork,
    mediaReturnState: ToshiakiMediaReturnState,
    ngRulesRef: StateRef<List<ClassicNgRule>>,
    preferencesRef: StateRef<Map<String, String>>,
    saveNotices: ToshiakiSaveNotices,
    scope: CoroutineScope,
    stateRef: StateRef<ClassicWorkspaceState>,
    store: ClassicStore,
    appNavigation: ToshiakiAppNavigationState,
) {
    var ngRules by ngRulesRef
    var preferences by preferencesRef
    var state by stateRef
    var toolbarRefreshToken by appNavigation.toolbarRefreshTokenState
    fun dispatch(requested: ClassicEvent, keepMixReturn: Boolean = false): Unit = dispatchFn(requested, keepMixReturn)
    val viewerTab = state.tabs.firstOrNull { it.key == host.tabKey }
    if (viewerTab == null) {
        LaunchedEffect(host.tabKey) { dispatch(ClassicEvent.Back) }
    } else {
        ToshiakiViewerScreen(
            tab = viewerTab,
            initialIndex = host.index,
            initialPostNo = host.postNo,
            returnPosition = mediaReturnState.viewerPosition,
            directMediaUrl = host.directMediaUrl,
            directSourcePosition = host.directSourcePosition,
            store = store,
            toolbarRefreshToken = toolbarRefreshToken,
            preferences = preferences,
            ngRules = ngRules,
            commonNgRules = commonNg?.filterRules.orEmpty(),
            httpClient = httpClient,
            fileSystem = fileSystem,
            cookieRepository = cookieRepository,
            saveCoroutineScope = com.valoser.futacha.shared.ui.rememberLastingWork(),
            onSaveNotice = { saveNotices.offer(it) },
            onToolbarEdit = {
                dispatch(
                    ClassicEvent.OpenHost(
                        ClassicHost.ToolbarEditor(ClassicToolbarSurface.VIEWER, host)
                    )
                )
            },
            onShowSourcePost = { anchor ->
                latestThreadScrollAnchors[host.tabKey] = anchor
                state = state.copy(
                    tabs = state.tabs.map { tab ->
                        if (tab.key == host.tabKey) tab.copy(scrollAnchor = anchor) else tab
                    }
                )
                storeWork.launchUnasked("viewer source-post persistence") {
                    store.updateScrollAnchor(host.tabKey, anchor)
                }
                dispatch(
                    ClassicEvent.OpenThread(
                        host.tabKey,
                        host.threadOrigin
                    )
                )
            },
            onOpenGallery = { index, postNo ->
                dispatch(
                    ClassicEvent.OpenHost(
                        ClassicHost.Gallery(host.tabKey, index, postNo, host.threadOrigin)
                    )
                )
            },
            onOpenSettings = {
                closeDrawerForNavigation()
                dispatch(ClassicEvent.OpenHost(ClassicHost.Settings(path = "viewer", origin = host)))
            },
            onOpenCommonSettings = {
                closeDrawerForNavigation()
                dispatch(ClassicEvent.OpenHost(ClassicHost.Settings(origin = host)))
            },
            onOpenHelp = {
                dispatch(ClassicEvent.OpenHost(ClassicHost.Help(host)))
            },
            onBack = {
                // 18-20: the gallery comes back at the image the viewer last showed.
                val returnTo = toshiakiViewerGalleryReturn(
                    host = host,
                    currentIndex = mediaReturnState.viewerPosition.index,
                    currentIdentity = mediaReturnState.viewerPosition.mediaIdentity
                )
                if (returnTo != null && state.drawerPage == null && state.search == null) {
                    dispatch(ClassicEvent.OpenHost(returnTo))
                } else {
                    dispatch(ClassicEvent.Back)
                }
            }
        )
    }
}

@Composable
internal fun ToshiakiSavedThreadsHost(
    appDialogs: ToshiakiAppDialogState,
    dispatchFn: (ClassicEvent, Boolean) -> Unit,
    fileSystem: FileSystem?,
    httpClient: FutachaHttp?,
    openMhtThreadFn: (com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtOpened) -> Unit,
    openSavedThreadFn: (SavedThread) -> Unit,
    savedThreadRepository: SavedThreadRepository?,
) {
    var deepLinkError by appDialogs.deepLinkErrorState
    fun dispatch(requested: ClassicEvent, keepMixReturn: Boolean = false): Unit = dispatchFn(requested, keepMixReturn)
    fun openMhtThread(opened: com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtOpened): Unit = openMhtThreadFn(opened)
    fun openSavedThread(saved: SavedThread): Unit = openSavedThreadFn(saved)
    val savedRepository = savedThreadRepository
    if (savedRepository == null) {
        LaunchedEffect(Unit) {
            deepLinkError = "保存済みスレッドを利用できません"
            dispatch(ClassicEvent.Back)
        }
    } else {
        com.valoser.futacha.shared.ui.board.saved.SavedThreadsScreen(
            repository = savedRepository,
            recoverUnindexedThreads = true,
            onThreadClick = { openSavedThread(it) },
            extraContent = fileSystem?.let { fs ->
                {
                    val mhtLibrary = remember(fs, httpClient) {
                        com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtLibrary(fs, httpClient)
                    }
                    com.valoser.futacha.shared.ui.board.FutachaMhtSection(
                        library = mhtLibrary,
                        onOpened = { openMhtThread(it) },
                        // The tab's posts point at the pictures: they are kept in the folder that stays while the tab uses them.
                        keepMediaForTab = true
                    )
                }
            },
            onBack = { dispatch(ClassicEvent.Back) }
        )
    }
}
