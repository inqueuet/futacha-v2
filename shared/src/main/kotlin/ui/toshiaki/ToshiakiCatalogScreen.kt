@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import com.valoser.futacha.shared.ui.rememberUnmeteredNetwork
import com.valoser.futacha.shared.util.launchAlwaysCleaning
import com.valoser.futacha.shared.ui.EndsAfter
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.ui.TabStripScale
import com.valoser.futacha.shared.ui.keptWhileEqual
import com.valoser.futacha.shared.util.BoundedSavedNullableText
import com.valoser.futacha.shared.util.CuttableSavedText
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicCatalogLayout
import com.valoser.futacha.shared.classic.ClassicCatalogPreference
import com.valoser.futacha.shared.classic.ClassicCatalogItemState
import com.valoser.futacha.shared.classic.ClassicCatalogDroppedClass
import com.valoser.futacha.shared.classic.ClassicDroppedCatalogItem
import com.valoser.futacha.shared.classic.appendCompatDroppedCatalogItems
import com.valoser.futacha.shared.classic.calculateCompatCatalogProjection
import com.valoser.futacha.shared.classic.ToshiakiCatalogProjectionRequest
import com.valoser.futacha.shared.classic.truncateCompatCatalogSourceTitle
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_MEMO_CHARS
import com.valoser.futacha.shared.classic.classicThreadImageNgScopeKey
import com.valoser.futacha.shared.classic.classicCatalogMatchedWords
import com.valoser.futacha.shared.classic.classicCatalogRulesForBoard
import com.valoser.futacha.shared.classic.buildCompatCatalogRuleIndex
import com.valoser.futacha.shared.classic.classicWarmNgRegexWords
import com.valoser.futacha.shared.classic.classicCatalogReplyDeltaKey
import com.valoser.futacha.shared.classic.ClassicCatalogReplyIndicator
import com.valoser.futacha.shared.classic.resolveCompatCatalogReplyIndicator
import com.valoser.futacha.shared.classic.ClassicImagePhash
import com.valoser.futacha.shared.classic.classicImagePhashCachePreferenceKey
import com.valoser.futacha.shared.classic.ClassicOtherMenuRoute
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.SelectorPresentation
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy
import com.valoser.futacha.shared.classic.reconcileCompatToolbar
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.classic.classicNgRuleId
import com.valoser.futacha.shared.classic.hasCompatTabToolbarUpdate
import com.valoser.futacha.shared.classic.classicWatchWordsForBoard
import com.valoser.futacha.shared.classic.message
import com.valoser.futacha.shared.classic.classicCatalogCachedAtForSession
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.normalizeCatalogSearchText
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.network.http.FutachaHttp
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import kotlin.time.Clock
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.util.StateRef
import com.valoser.futacha.shared.util.takeCharacters



/**
 * Per-cell catalog values computed at most once for each displayed catalog.
 * Recomputing the reply indicator (URL canonicalisation) and the NFKC watch
 * word match for every visible cell on every catalog recomposition, and
 * passing a fresh list each time, made all visible cells recompose on any
 * catalog screen change.
 */
internal class ToshiakiCatalogCellDecorations(
    tabs: List<ClassicTab>,
    private val replyDeltas: Map<String, Int>,
    private val watchWords: List<String>,
    private val extractRules: List<ClassicNgRule>,
    /** The whole titles by thread id: the shown ones are cut to the display length, the words match the whole (seq53). */
    private val fullTitles: Map<String, String> = emptyMap()
) {
    private val openTabsByUrl = tabs.associateBy(ClassicTab::canonicalUrl)
    // Keyed by the item itself: a malformed catalog can repeat an id.
    private val replyIndicators = HashMap<CatalogItem, ClassicCatalogReplyIndicator?>()
    private val matchedWords = HashMap<CatalogItem, List<String>>()

    fun replyIndicator(item: CatalogItem): ClassicCatalogReplyIndicator? =
        replyIndicators.getOrPut(item) {
            val canonical = canonicalizeSiteThreadUrlAsLegacy(item.threadUrl)?.canonicalUrl
            val tab = canonical?.let(openTabsByUrl::get)
            resolveCompatCatalogReplyIndicator(
                currentReplyCount = item.replyCount,
                checkedReplyCount = tab?.checkedReplyCount,
                previousCatalogDelta = replyDeltas[item.classicCatalogReplyDeltaKey()]
            )
        }

    fun matchedWatchWords(item: CatalogItem): List<String> =
        matchedWords.getOrPut(item) {
            val full = fullTitles[item.id]
            classicCatalogMatchedWords(item = if (full != null && full != item.title) item.copy(title = full) else item,
                watchWords = watchWords, rules = extractRules)
        }
}

@Composable
internal fun ToshiakiCatalogImageNgProgressLabel(
    progressState: State<Pair<Int, Int>?>,
    modifier: Modifier
) {
    val progress = progressState.value?.takeIf { it.second > 0 } ?: return
    Text(
        ClassicImagePhash.progressLabel(progress.first, progress.second),
        modifier = modifier
            .padding(top = 8.dp)
            .background(Color(0xCC000000), RoundedCornerShape(3.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag("compat-catalog-image-ng-progress"),
        color = Color.White,
        fontSize = 12.sp
    )
}

@Composable
internal fun rememberCompatCatalogCellDecorations(
    displayedItems: List<CatalogItem>,
    tabs: List<ClassicTab>,
    replyDeltas: Map<String, Int>,
    watchWords: List<String>,
    extractRules: List<ClassicNgRule>,
    fullTitles: Map<String, String> = emptyMap()
): ToshiakiCatalogCellDecorations = remember(displayedItems, tabs, replyDeltas, watchWords, extractRules, fullTitles) {
    ToshiakiCatalogCellDecorations(tabs, replyDeltas, watchWords, extractRules, fullTitles)
}

@Composable
internal fun ToshiakiCatalogScreen(
    data: ToshiakiCatalogScreenData,
    actions: ToshiakiCatalogScreenActions,
    parts: ToshiakiCatalogScreenParts,
) {
    ToshiakiCatalogScreenContent(
        board = data.board,
        boards = data.boards,
        store = parts.store,
        isDrawerOpen = data.isDrawerOpen,
        platformAiCommand = data.platformAiCommand,
        onPlatformAiCommandConsumed = actions.onPlatformAiCommandConsumed,
        toolbarRefreshToken = data.toolbarRefreshToken,
        initialToolbarItems = data.initialToolbarItems,
        preferences = data.preferences,
        ngRules = data.ngRules,
        commonNgRules = data.commonNgRules,
        onOpenCommonNg = actions.onOpenCommonNg,
        catalogExtraModesEnabled = data.catalogExtraModesEnabled,
        tabs = data.tabs,
        activeTabKey = data.activeTabKey,
        repository = parts.repository,
        httpClient = parts.httpClient,
        archiveBaseUrl = data.archiveBaseUrl,
        archiveSearchHistory = data.archiveSearchHistory,
        archiveSearchNoticeHidden = data.archiveSearchNoticeHidden,
        localHistory = data.localHistory,
        freshSnapshotRevision = data.freshSnapshotRevision,
        onFreshSnapshotCommitted = actions.onFreshSnapshotCommitted,
        selectorOpen = data.selectorOpen,
        onToggleSelector = actions.onToggleSelector,
        onBack = actions.onBack,
        onBoardSelected = actions.onBoardSelected,
        onOpenDrawer = actions.onOpenDrawer,
        onCloseDrawer = actions.onCloseDrawer,
        onOpenWatcher = actions.onOpenWatcher,
        onCheckUpdates = actions.onCheckUpdates,
        onOpenSettings = actions.onOpenSettings,
        onOpenDisplayOptions = actions.onOpenDisplayOptions,
        onOpenHelp = actions.onOpenHelp,
        onToolbarEdit = actions.onToolbarEdit,
        onOpenBuild = actions.onOpenBuild,
        onOpenThread = actions.onOpenThread,
        onAddTab = actions.onAddTab,
        onSelectTab = actions.onSelectTab,
        onCloseTab = actions.onCloseTab,
        canUndoClose = data.canUndoClose,
        onUndoClose = actions.onUndoClose,
        createdThreadToken = data.createdThreadToken,
        explicitCatalogOpen = data.explicitCatalogOpen,
    )
}

/** [ToshiakiCatalogScreen]'s screen, its arguments taken out of the holders (the body is as it was before 7-2). */
@Composable
private fun ToshiakiCatalogScreenContent(
    board: ClassicBoard,
    boards: List<ClassicBoard>,
    store: ClassicStore,
    isDrawerOpen: Boolean = false,
    platformAiCommand: FutachaAiCommand? = null,
    onPlatformAiCommandConsumed: (FutachaAiCommand) -> Unit = {},
    toolbarRefreshToken: Long = 0L,
    initialToolbarItems: List<ClassicToolbarItem>? = null,
    preferences: Map<String, String>,
    ngRules: List<ClassicNgRule>,
    /** The common NG lists as filter-only rules (empty unless applied); never listed or counted. */
    commonNgRules: List<ClassicNgRule> = emptyList(),
    /** Opens the common NG lists; null (no shared store) leaves the NG menu as it is. */
    onOpenCommonNg: (() -> Unit)? = null,
    /** Offers "そ順" / "監視" after the six orders (see ToshiakiCatalogExtraMode.kt); off leaves the dialog as it is. */
    catalogExtraModesEnabled: Boolean = false,
    tabs: List<ClassicTab>,
    activeTabKey: String?,
    repository: BoardRepository?,
    httpClient: FutachaHttp?,
    archiveBaseUrl: String?,
    archiveSearchHistory: List<String>,
    archiveSearchNoticeHidden: Boolean,
    localHistory: List<ClassicHistoryEntry>,
    freshSnapshotRevision: Long?,
    onFreshSnapshotCommitted: (String, Long) -> Unit,
    selectorOpen: Boolean,
    onToggleSelector: () -> Unit,
    onBack: () -> Unit,
    onBoardSelected: (ClassicBoard) -> Unit,
    onOpenDrawer: () -> Unit,
    onCloseDrawer: () -> Unit,
    onOpenWatcher: () -> Unit,
    onCheckUpdates: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDisplayOptions: () -> Unit,
    onOpenHelp: () -> Unit,
    onToolbarEdit: () -> Unit,
    onOpenBuild: () -> Unit,
    onOpenThread: (CatalogItem) -> Unit,
    onAddTab: (item: CatalogItem, onAdded: () -> Unit) -> Unit,
    onSelectTab: (ClassicTab) -> Unit,
    onCloseTab: (ClassicTab) -> Unit,
    canUndoClose: Boolean,
    onUndoClose: () -> Unit,
    /** Counts the threads created on this board (L37). */
    createdThreadToken: Long = 0L,
    explicitCatalogOpen: Boolean = false
) {
    val scope = rememberCoroutineScope()
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val catalogDialogs = remember(board.key) { ToshiakiCatalogDialogState() }
    var serverSearchOpen by catalogDialogs.serverSearchOpenState
    val serverSearchAvailable = httpClient != null && com.valoser.futacha.shared.network.serverPostSearchTitle(board.originalUrl) != null
    if (serverSearchOpen && httpClient != null) com.valoser.futacha.shared.ui.board.FutabaServerSearchDialog(
        httpClient, board.originalUrl, { serverSearchOpen = false }, { serverSearchOpen = false; onOpenThread(it) }
    )
    val effectiveRepository = remember(board.key, repository) {
        if (isCompatFixtureBoard(board)) FakeBoardRepository() else repository
    }
    val viewedFirstKey = com.valoser.futacha.shared.ui.board.thread.viewedThreadFirstKey(board.originalUrl)
    val viewedFirstEnabled = preferences[viewedFirstKey] == "ON"
    var viewedFirstId by rememberSaveable(board.key, stateSaver = BoundedSavedNullableText) { mutableStateOf<String?>(null) }
    // The order and the created-thread count the placement was made under; another order or a created thread drops it
    // (L37: it stayed first after the order changed, and above a thread just created).
    var viewedFirstTag by rememberSaveable(board.key, stateSaver = BoundedSavedNullableText) { mutableStateOf<String?>(null) }
    LaunchedEffect(viewedFirstEnabled) { if (!viewedFirstEnabled) viewedFirstId = null }
    val latestViewedHistory by rememberUpdatedState(localHistory)
    val catalogLoad = remember(board.key) {
        ToshiakiCatalogLoadState(
            preferenceInitial = ClassicCatalogPreference(board.key),
        )
    }
    val items by catalogLoad.itemsState
    var catalogReplyDeltas by catalogLoad.catalogReplyDeltasState
    // The extra order ("そ順"/"監視") the shown list was fetched in; null for the board's own order (a snapshot).
    var itemsExtraMode by catalogLoad.itemsExtraModeState
    var resolvedCatalogTitles by catalogLoad.resolvedCatalogTitlesState
    var catalogItemStates by catalogLoad.catalogItemStatesState
    var loading by catalogLoad.loadingState
    var catalogContentReady by catalogLoad.catalogContentReadyState
    val refreshMutex = remember(board.key) { Mutex() }
    // The order the running refresh fetches, and one asked for meanwhile (audit L33: a different order chosen during a
    // load was dropped with "読み込み中です", so the heading showed the new order over the old list).
    val runningRefresh = remember(board.key) { arrayOfNulls<Pair<ClassicCatalogSort, Any?>>(1) }
    // The order and the extra order ("そ順"/"監視") asked for while a load runs (L41: only the order was kept, so a
    // load of the board's own order was shown under "そ順" chosen meanwhile, and the other way round).
    val queuedRefresh = remember(board.key) { arrayOfNulls<Pair<ClassicCatalogSort, Any?>>(1) }
    // The board shown now: a load of the board left behind does not start the order queued there (re-audit L12).
    val latestCatalogBoardKey by rememberUpdatedState(board.key)
    var showLoadingIndicator by catalogLoad.showLoadingIndicatorState
    var layoutSwitchLoading by catalogLoad.layoutSwitchLoadingState
    var layoutSwitchGeneration by catalogLoad.layoutSwitchGenerationState
    var lastUpdatedAtEpochMillis by catalogLoad.lastUpdatedAtEpochMillisState
    var lastSnapshotRevision by catalogLoad.lastSnapshotRevisionState
    var catalogHistoryGeneration by catalogLoad.catalogHistoryGenerationState
    var catalogRefreshGeneration by catalogLoad.catalogRefreshGenerationState
    var error by catalogLoad.errorState
    var searchActive by rememberSaveable(board.key) { mutableStateOf(false) }
    var searchQuery by rememberSaveable(board.key, stateSaver = CuttableSavedText) { mutableStateOf("") }
    var sortDialogOpen by remember { mutableStateOf(false) }
    // State, so a refresh started right after the choice reads it before the stored value comes back.
    var catalogExtraMode by remember(board.key, catalogExtraModesEnabled, preferences[toshiakiCatalogExtraModeKey(board.key)]) {
        mutableStateOf(if (catalogExtraModesEnabled) toshiakiCatalogExtraMode(preferences, board.key) else null)
    }
    // The order asked for now: only a load for it may show its list (ToshiakiCatalogLoadState.showIfAsked).
    catalogLoad.askedOrder = { ToshiakiCatalogOrder(catalogLoad.preference.sort, catalogExtraMode) }
    var contextItem by remember { mutableStateOf<CatalogItem?>(null) }
    var wordPick by remember { mutableStateOf<Pair<CatalogItem, PickedWordList>?>(null) }
    var catalogImageNgRegistrationItem by remember { mutableStateOf<CatalogItem?>(null) }
    var droppedDialogItems by catalogDialogs.droppedDialogItemsState
    var droppedIsolatedOnly by catalogDialogs.droppedIsolatedOnlyState
    var droppedCatalogItems by catalogDialogs.droppedCatalogItemsState
    var droppedCatalogItemsLoaded by catalogDialogs.droppedCatalogItemsLoadedState
    var suppressedDroppedThreadIds by catalogDialogs.suppressedDroppedThreadIdsState
    var pendingDroppedUndoIds by catalogDialogs.pendingDroppedUndoIdsState
    var pendingDelete by remember { mutableStateOf<ToshiakiCatalogDeleteRequest?>(null) }
    var deleting by remember { mutableStateOf(false) }
    val transientMessageState = remember { com.valoser.futacha.shared.ui.TimedShowState<String>() }
    var transientMessage by transientMessageState
    // A store write a person asked for runs on lasting work, so leaving the catalog never stops it half way
    // (ToshiakiStoreWork). A load belongs to the screen: it runs on the screen's own scope and ends with it.
    val catalogStoreWork = remember(lastingWork) {
        ToshiakiStoreWork(lastingWork, "CompatibilityCatalog", defaultMessage = "設定の保存に失敗しました") { words -> transientMessage = words }
    }
    fun launchCatalogLoadSafely(operation: String, userMessage: String, block: suspend () -> Unit) {
        scope.launch {
            runSuspendCatchingPreservingCancellation { block() }.onFailure { failure ->
                Logger.e("CompatibilityCatalog", "$operation failed", failure)
                transientMessage = "$userMessage: ${failure.message.orEmpty()}"
            }
        }
    }
    var preference by catalogLoad.preferenceState
    val catalogLayout = preferences.toshiakiCatalogLayout(preference.layout)
    var preferenceLoaded by catalogLoad.preferenceLoadedState
    var toolbarItems by remember(initialToolbarItems) {
        mutableStateOf(
            initialToolbarItems
                ?: reconcileCompatToolbar(ClassicToolbarSurface.CATALOG, emptyList())
        )
    }
    var otherMenuRoute by remember { mutableStateOf<ClassicOtherMenuRoute?>(null) }
    var managedNgKind by remember { mutableStateOf<ClassicNgKind?>(null) }
    var catalogRuleRequest by remember { mutableStateOf<ToshiakiCatalogRuleRequest?>(null) }
    var catalogImagePhashes by catalogLoad.catalogImagePhashesState
    // Read only by ToshiakiCatalogImageNgProgressLabel: the value changes once
    // per hashed image, and reading it here recomposed the whole catalog.
    val catalogImageNgProgressState = catalogLoad.catalogImageNgProgressState
    var catalogImageNgProgress by catalogImageNgProgressState
    var watchWordsDialogOpen by remember { mutableStateOf(false) }
    var cacheSearchOpen by catalogDialogs.cacheSearchOpenState
    var boardSelectorOpen by remember { mutableStateOf(false) }
    val catalogListState = rememberLazyListState()
    val catalogPhashImageLoader = LocalFutachaCatalogImageLoader.current
    val catalogGridState = rememberLazyGridState()
    val openUrl = rememberUrlLauncher()
    val catalogNgEnabled = preferences["compat.catalog.NG機能"] != "OFF"
    val catalogRules = remember(ngRules, board.key) {
        classicCatalogRulesForBoard(ngRules, board.key)
    }
    val catalogImageNgPhashThreshold = preferences.classicPreferenceValue(
        "thread", "threadImageNgPhashThreshold", "画像NG類似度閾値"
    )?.filter(Char::isDigit)?.toIntOrNull()
        ?.coerceIn(ClassicImagePhash.MIN_THRESHOLD, ClassicImagePhash.MAX_THRESHOLD)
        ?: ClassicImagePhash.DEFAULT_THRESHOLD
    val catalogImagePhashRules = remember(catalogRules) {
        catalogRules.filter { it.kind == ClassicNgKind.CATALOG_IMAGE_PHASH }
    }
    val catalogExtractRules = remember(catalogRules) {
        catalogRules.filter { it.kind == ClassicNgKind.CATALOG_EXTRACT }
    }
    val catalogRuleIndex = remember(catalogRules, commonNgRules) {
        buildCompatCatalogRuleIndex(catalogRules + commonNgRules)
    }
    LaunchedEffect(catalogRuleIndex) {
        // The one-time probes of the regular expressions run here, not while a cell is drawn.
        if (catalogRuleIndex.hiddenRegexes.isNotEmpty() || catalogRuleIndex.extractRegexes.isNotEmpty()) {
            withContext(AppDispatchers.parsing) {
                classicWarmNgRegexWords(catalogRuleIndex.hiddenRegexes + catalogRuleIndex.extractRegexes)
            }
        }
    }
    val catalogPrivacyEnabled = preferences.toshiakiPrivacyEnabled()
    val watchWords = remember(preferences, board.key) { classicWatchWordsForBoard(preferences, board.key) }
    val priorityThreshold = preferences
        .classicPreferenceValue("catalog", "delayFewReplies", "レス数で優先ソート")
        ?.filter(Char::isDigit)?.toIntOrNull()?.coerceIn(0, 30) ?: 0
    val catalogSourceTitleLength = preferences.classicPreferenceValue(
        "catalog", "catalogTitleLength", "スレッド文の長さ"
    )?.filter(Char::isDigit)?.toIntOrNull()?.coerceIn(10, 30) ?: 20
    ToshiakiCatalogPhashEffect(
        board = board,
        catalogLoad = catalogLoad,
        catalogImagePhashRules = catalogImagePhashRules,
        catalogPhashImageLoader = catalogPhashImageLoader,
        effectiveRepository = effectiveRepository,
        httpClient = httpClient,
        store = store,
    )
    val catalogFullTitles = remember(items, resolvedCatalogTitles) {
        com.valoser.futacha.shared.classic.toshiakiCatalogFullTitles(items, resolvedCatalogTitles)
    }
    val catalogProjectionRequest = remember(
        items,
        resolvedCatalogTitles,
        searchQuery,
        preference,
        priorityThreshold,
        catalogNgEnabled,
        watchWords,
        catalogImagePhashRules,
        catalogImagePhashes,
        catalogImageNgPhashThreshold,
        catalogRuleIndex,
        catalogSourceTitleLength
    ) {
        ToshiakiCatalogProjectionRequest(
            items = items,
            resolvedTitles = resolvedCatalogTitles,
            searchQuery = searchQuery,
            preference = preference,
            priorityThreshold = priorityThreshold,
            catalogNgEnabled = catalogNgEnabled,
            watchWords = watchWords,
            catalogImagePhashRules = catalogImagePhashRules,
            catalogImagePhashes = catalogImagePhashes,
            catalogImageNgPhashThreshold = catalogImageNgPhashThreshold,
            catalogRuleIndex = catalogRuleIndex,
            catalogSourceTitleLength = catalogSourceTitleLength
        )
    }
    val projectedVisibleItems by key(board.key) {
        produceState(
            initialValue = emptyList<CatalogItem>(),
            key1 = catalogProjectionRequest
        ) {
            value = calculateCompatCatalogProjection(catalogProjectionRequest)
        }
    }
    val currentViewedFirstTag = toshiakiViewedFirstTag(preference.sort, catalogExtraMode, createdThreadToken)
    // Only once the board's stored order is known: until then the screen holds the default one.
    LaunchedEffect(currentViewedFirstTag, preferenceLoaded) {
        if (toshiakiViewedFirstIsStale(preferenceLoaded, viewedFirstTag, currentViewedFirstTag)) {
            viewedFirstId = null
            viewedFirstTag = null
        }
    }
    val visibleItems = com.valoser.futacha.shared.ui.board.thread.catalogWithViewedThreadFirst(
        projectedVisibleItems, viewedFirstId.takeIf { viewedFirstEnabled && viewedFirstTag == currentViewedFirstTag })


    // Some boards (notably img.2chan.net) expose only the reply-count badge
    // in the catalog cell. Resolve the subject from the thread head for the
    // first visible batch, just like the modern catalog does. The bounded,
    // concurrent batch prevents a 3000-thread catalog from turning into a
    // request storm while ensuring the initial screen no longer displays the
    // reply count as the title (#32).
    LaunchedEffect(items, effectiveRepository, board.originalUrl) {
        val activeRepository = effectiveRepository ?: return@LaunchedEffect
        val candidates = toshiakiCatalogTitleLookupCandidates(items, resolvedCatalogTitles)
        if (candidates.isEmpty() || isCompatFixtureBoard(board)) return@LaunchedEffect
        val resolved = coroutineScope {
            val semaphore = Semaphore(2)
            candidates.map { item ->
                async {
                    val title = semaphore.withPermit {
                        withSilenceLimitOrNull(1_800L) {
                            runSuspendCatchingPreservingCancellation {
                                activeRepository.resolveCatalogDisplayTitle(
                                    board = board.originalUrl,
                                    item = item,
                                    allowFallbackHeadScan = true
                                )
                            }.getOrNull()
                        }
                    }
                    item.id to title?.takeIf(String::isNotBlank)
                }
            }.awaitAll().mapNotNull { (id, title) -> title?.let { id to it } }.toMap()
        }
        if (resolved.isNotEmpty()) {
            resolvedCatalogTitles = resolvedCatalogTitles + resolved
        }
    }
    val catalogLimit = preferences.classicPreferenceValue("catalog", "catalogThreadSize", "スレッド数")
        ?.filter(Char::isDigit)?.toIntOrNull()?.coerceIn(50, 3_000) ?: 300
    val portraitColumns = preferences.classicPreferenceValue("catalog", "catalogGridViewPortraitClmNum", "縦持ちの列数")
        ?.toIntOrNull()?.coerceIn(2, 16) ?: 5
    val landscapeColumns = preferences.classicPreferenceValue("catalog", "catalogGridViewLandscapeClmNum", "横持ちの列数")
        ?.toIntOrNull()?.coerceIn(2, 16) ?: 7
    val gridTitleLength = preferences.classicPreferenceValue("catalog", "catalogGridViewTitleLength", "タイトルの長さ")
        ?.filter(Char::isDigit)?.toIntOrNull()?.coerceIn(0, 30) ?: 4
    val gridFontSize = preferences.classicPreferenceValue("catalog", "catalogGridViewTitleFontSize", "フォントサイズ")
        ?.toIntOrNull()?.coerceIn(6, 16) ?: 14
    val listTitleLength = preferences.classicPreferenceValue("catalog", "catalogListViewTitleLength")
        ?.filter(Char::isDigit)?.toIntOrNull()?.coerceIn(0, 30) ?: 4
    val listFontSize = preferences.classicPreferenceValue("catalog", "catalogListViewTitleFontSize")
        ?.toIntOrNull()?.coerceIn(6, 16) ?: 14
    val cropCatalogThumbnails = preferences.classicPreferenceValue("catalog", "catalogThumbCrop", "画像のトリミング表示") == "ON"
    val catalogPullRefreshEnabled = preferences.classicPreferenceValue(
        "catalog", "catalogPullToRefresh", "スクロール更新"
    ) != "OFF"
    val catalogFastScrollEnabled = preferences.classicPreferenceValue(
        "catalog", "catalogFastScroll", "高速スクロールバー"
    ) == "ON"
    val catalogScrollIndicator = toshiakiShowsScrollIndicator(
        preferences.classicPreferenceValue("catalog", TOSHIAKI_CATALOG_SCROLL_BAR_KEY) == "ON",
        catalogFastScrollEnabled
    )
    val catalogLowQuality = shouldUseCompatCatalogLowQuality(
        alwaysLowQuality = preferences.classicPreferenceValue(
            "catalog", "catalogEco", "低画質サムネイル"
        ) == "ON",
        meteredOnlyLowQuality = preferences.classicPreferenceValue(
            "catalog", "catalogMobileEco", "携帯回線時に低画質"
        ) == "ON",
        isUnmeteredConnection = rememberUnmeteredNetwork()
    )
    val designLoading = preferences.classicPreferenceValue(
        "design", "designLoading", "ローディング"
    ) ?: "デフォルト"
    val catalogVolumeKeyAction = preferences.classicPreferenceValue(
        "control", "controlCatalogVolumeKey", "カタログのボリュームキー"
    )?.let { toshiakiPreferenceDisplayValue("controlCatalogVolumeKey", it) } ?: "何もしない"
    val catalogDroppedTrackingEnabled = preferences.classicPreferenceValue(
        "catalog", "catalogFindThreadDeleted", "スレ落ち・隔離を判定"
    ) == "ON"
    val catalogAppendDroppedEnabled = catalogDroppedTrackingEnabled &&
        preferences.classicPreferenceValue(
            "catalog", "catalogAppendDropped", "消えたスレを末尾に表示"
        ) == "ON"
    val catalogReloadScrollTopEnabled = preferences.classicPreferenceValue(
        "catalog", "catalogReloadScrollTop", "リロード後に先頭へ戻る"
    ) == "ON"
    LaunchedEffect(board.key, catalogDroppedTrackingEnabled) {
        if (!catalogDroppedTrackingEnabled) {
            droppedCatalogItems = emptyList()
            suppressedDroppedThreadIds = emptySet()
            pendingDroppedUndoIds = emptySet()
            droppedCatalogItemsLoaded = true
            return@LaunchedEffect
        }
        try {
            droppedCatalogItems = store.loadDroppedCatalogItems(board.key)
            droppedCatalogItemsLoaded = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Logger.e("CompatibilityCatalog", "Failed to load isolated catalog items", failure)
            transientMessage = failure.toCompatUserMessage("落ちたスレを読み込めませんでした")
        }
    }
    // The titles and the NG of the dropped threads do not depend on the search: made once, not at every key typed
    // (re-audit L18).
    val ngCheckedDroppedCatalogItems = remember(
        droppedCatalogItems,
        catalogNgEnabled,
        catalogRuleIndex,
        resolvedCatalogTitles
    ) {
        droppedCatalogItems.map { dropped ->
            val resolvedTitle = resolvedCatalogTitles[dropped.item.id]
                ?.takeIf(String::isNotBlank)
                ?: dropped.item.title
            // The whole title: a rule or a search for a word after the cut missed the thread once it had dropped.
            dropped.copy(item = dropped.item.copy(title = resolvedTitle))
        }.filterNot { dropped ->
            catalogNgEnabled && catalogRuleIndex.hides(dropped.item)
        }
    }
    val filteredDroppedCatalogItems = remember(ngCheckedDroppedCatalogItems, searchQuery, catalogSourceTitleLength) {
        val normalizedQuery = normalizeCatalogSearchText(searchQuery)
        ngCheckedDroppedCatalogItems.filter { dropped ->
            normalizedQuery.isBlank() ||
                normalizeCatalogSearchText(dropped.item.title.orEmpty()).contains(normalizedQuery) ||
                dropped.item.id.contains(searchQuery, ignoreCase = true)
        }.map { dropped ->
            dropped.copy(item = dropped.item.copy(title = truncateCompatCatalogSourceTitle(dropped.item.title, catalogSourceTitleLength)))
        }
    }
    val displayedCatalogItems = keptWhileEqual(remember(
        visibleItems,
        filteredDroppedCatalogItems,
        catalogAppendDroppedEnabled,
        catalogContentReady,
        suppressedDroppedThreadIds,
        catalogLimit,
        itemsExtraMode
    ) {
        appendCompatDroppedCatalogItems(
            current = visibleItems
                .distinctBy { item -> item.id.ifBlank { item.threadUrl } }
                .take(catalogLimit),
            dropped = filteredDroppedCatalogItems,
            enabled = catalogAppendDroppedEnabled,
            contentReady = catalogContentReady,
            suppressedThreadIds = suppressedDroppedThreadIds,
            extraOrder = itemsExtraMode != null
        )
    })
    val droppedClassByThreadId = remember(filteredDroppedCatalogItems, items) {
        val liveIds = items.mapTo(mutableSetOf()) { it.id }
        filteredDroppedCatalogItems
            .filterNot { it.item.id in liveIds }
            .associate { it.item.id to it.classification }
    }
    val showReplyCountOnThumbnail = preferences.classicPreferenceValue(
        "catalog", "catalogGridViewResCountOnThumb", "画像の上にレス数を重ねる"
    ) != "OFF"
    val catalogLongTapAction = preferences.classicPreferenceValue(
        "control", "controlCatalogLongTap", "カタログのロングタップ"
    )?.let { toshiakiPreferenceDisplayValue("controlCatalogLongTap", it) } ?: "選択メニュー"
    val selectorLongTapAction = preferences.classicPreferenceValue(
        "control", "controlTabSelectorLongTap", "タブ一覧のロングタップ"
    )?.let { toshiakiPreferenceDisplayValue("controlTabSelectorLongTap", it) } ?: "選択メニュー"
    val selectorScale = TabStripScale.of(preferences.classicPreferenceValue("design", TOSHIAKI_TAB_SELECTOR_SCALE_KEY))
    val selectorPresentation = if (
        preferences.classicPreferenceValue(
            "design", "designTabSelectorLocation", "タブ一覧の表示位置"
        )?.let { toshiakiPreferenceDisplayValue("designTabSelectorLocation", it) } ==
            "ツールバーの上に重ねる"
    ) SelectorPresentation.OVER else SelectorPresentation.ABOVE
    val privacyAlpha = parseCompatPercent(
        preferences.classicPreferenceValue("catalog", "commonPrivacyAlpha", "プライバシー透明度")
    )
    val catalogPrivacyBlurMode = ToshiakiPrivacyBlur.of(preferences.classicPreferenceValue("thread", TOSHIAKI_PRIVACY_BLUR_KEY, "プライバシーのぼかし"))
    SideEffect { ToshiakiPrivacyBlurState.mode = catalogPrivacyBlurMode }
    fun catalogNgRules(item: CatalogItem, thread: Boolean, word: Boolean, image: Boolean): List<ToshiakiCatalogNgEntry> {
        return buildList {
            if (thread) {
                val url = item.threadUrl.trim().ifBlank { item.id.trim() }
                if (url.isNotBlank()) {
                    add(ToshiakiCatalogNgEntry(url.normalizeCompatNgValue(), ClassicNgKind.CATALOG_REFUSE, takeCharacters(item.title, 4)))
                }
            }
            if (word && item.title.orEmpty().isNotBlank()) {
                val displayedWord = item.title.orEmpty().cutText(100)
                add(ToshiakiCatalogNgEntry(displayedWord.normalizeCompatNgValue(), ClassicNgKind.CATALOG_IGNORE, displayedWord))
            }
            if (image) listOfNotNull(item.fullImageUrl, item.thumbnailUrl).firstOrNull()?.let {
                add(ToshiakiCatalogNgEntry(it.normalizeCompatNgValue(), ClassicNgKind.CATALOG_IMAGE, item.title.orEmpty()))
            }
        }
    }
    fun addNgRules(item: CatalogItem, thread: Boolean, word: Boolean, image: Boolean) {
        val now = Clock.System.now().toEpochMilliseconds()
        val rules = catalogNgRules(item, thread, word, image)
        catalogStoreWork.launchTold("catalog NG persistence", "NGの保存に失敗しました") {
            writeToshiakiCatalogNgRules(store, board.key, rules, now)
            transientMessage = if (rules.isEmpty()) "登録できる対象がありません" else "NGに登録しました"
        }
    }
    fun addNgWord(word: String) {
        addNgRules(CatalogItem(id = "", threadUrl = "", title = word, thumbnailUrl = null, fullImageUrl = null, replyCount = 0), thread = false, word = true, image = false)
    }
    fun addCatalogRule(item: CatalogItem, kind: ClassicNgKind, allBoards: Boolean) {
        val raw = when (kind) {
            ClassicNgKind.CATALOG_REFUSE -> item.threadUrl
            else -> item.title.orEmpty()
        }.trim()
        if (raw.isBlank()) {
            transientMessage = "登録できる対象がありません"
            return
        }
        val scopeKey = if (allBoards) "*" else board.key
        val value = raw.normalizeCompatNgValue()
        catalogStoreWork.launchTold("catalog rule persistence", "NGの保存に失敗しました") {
            // Not saved (its board or tab went away meanwhile): thrown, so the screen says it failed instead of 「登録しました」.
            check(store.upsertNgRule(
                ClassicNgRule(
                    id = classicNgRuleId(kind, scopeKey, value),
                    kind = kind,
                    scopeKey = scopeKey,
                    normalizedValue = value,
                    memo = when (kind) {
                        ClassicNgKind.CATALOG_REFUSE -> takeCharacters(item.title, 4)
                        ClassicNgKind.CATALOG_IGNORE,
                        ClassicNgKind.CATALOG_EXTRACT -> raw.cutText(MAX_COMPAT_NG_MEMO_CHARS)
                        else -> ""
                    },
                    createdAtEpochMillis = Clock.System.now().toEpochMilliseconds()
                )
            )) { "the NG rule was not saved" }
            transientMessage = if (allBoards) "全板の${kind.toshiakiCatalogRuleLabel()}に登録しました"
            else "この板の${kind.toshiakiCatalogRuleLabel()}に登録しました"
        }
    }
    fun chooseCatalogRule(item: CatalogItem, kind: ClassicNgKind) {
        catalogRuleRequest = ToshiakiCatalogRuleRequest(item, kind)
    }
    fun addCatalogImagePhashRule(item: CatalogItem, memo: String, localOnly: Boolean) {
        val client = httpClient
        val url = toshiakiCatalogPhashRequestUrl(item)
        if (client == null || url.isNullOrBlank()) {
            transientMessage = "画像pHashを作成できる画像がありません"
            return
        }
        transientMessage = "NG画像登録中"
        catalogStoreWork.launchTold("catalog image NG persistence", "画像NGの保存に失敗しました") {
            fetchCompatImagePhash(client, url, fallbackImageUrl = item.thumbnailUrl,
                cachedImageLoader = catalogPhashImageLoader) { resolveCompatCatalogPhashUrl(item.thumbnailUrl) {
                effectiveRepository?.fetchOpImageUrl(board.originalUrl, item.id)
            } }
                .onSuccess { phash ->
                    // Stored under the catalog's own cache key first, so this cell is hidden at once.
                    // A cache: the cell is hidden by the rule either way; only the hash is computed again.
                    val _ = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
                        store.saveImagePhashes(mapOf(classicImagePhashCachePreferenceKey(url) to phash))
                    }
                    val trimmed = fetchTrimmedPictureHashes(client, phash, listOf(url, item.thumbnailUrl), catalogPhashImageLoader)
                    val scopeKey = classicThreadImageNgScopeKey(board.key, localOnly)
                    // Not saved (its board or tab went away meanwhile): thrown, so the screen says it failed instead of 「登録しました」.
                    check(store.upsertNgRule(
                        ClassicNgRule(
                            id = classicNgRuleId(ClassicNgKind.CATALOG_IMAGE_PHASH, scopeKey, phash),
                            kind = ClassicNgKind.CATALOG_IMAGE_PHASH,
                            scopeKey = scopeKey,
                            normalizedValue = phash,
                            imageUrl = item.thumbnailUrl ?: url,
                            memo = memo.cutText(MAX_COMPAT_NG_MEMO_CHARS),
                            createdAtEpochMillis = Clock.System.now().toEpochMilliseconds(),
                            trimmedHashes = trimmed
                        )
                    )) { "the NG rule was not saved" }
                    transientMessage = "画像pHash NGに登録しました"
                }
                .onFailure { failure -> transientMessage = failure.toCompatUserMessage("画像pHashを作成できませんでした") }
        }
    }
    fun handleCatalogLongTap(item: CatalogItem) {
        when (catalogLongTapAction) {
            "何もしない" -> Unit
            "NGスレッドに登録" -> addNgRules(item, thread = true, word = false, image = false)
            "delを送信する" -> pendingDelete = ToshiakiCatalogDeleteRequest(item)
            "タブに追加する" -> {
                onAddTab(item) { transientMessage = "タブに追加しました" }
            }
            else -> contextItem = item
        }
    }
    suspend fun refresh(sort: ClassicCatalogSort = preference.sort, manual: Boolean = false) {
        refreshToshiakiCatalog(
            sort = sort,
            manual = manual,
            board = board,
            catalogLoad = catalogLoad,
            catalogDroppedTrackingEnabled = catalogDroppedTrackingEnabled,
            catalogLimit = catalogLimit,
            catalogRules = catalogRules,
            createdThreadToken = createdThreadToken,
            catalogDialogs = catalogDialogs,
            effectiveRepository = effectiveRepository,
            latestCatalogBoardKeyRef = StateRef({ latestCatalogBoardKey }),
            latestViewedHistoryRef = StateRef({ latestViewedHistory }),
            catalogStoreWork = catalogStoreWork,
            localHistory = localHistory,
            onFreshSnapshotCommitted = onFreshSnapshotCommitted,
            preferences = preferences,
            queuedRefresh = queuedRefresh,
            refreshMutex = refreshMutex,
            runningRefresh = runningRefresh,
            store = store,
            transientMessageRef = StateRef({ transientMessage }, { transientMessage = it }),
            viewedFirstEnabled = viewedFirstEnabled,
            viewedFirstIdRef = StateRef({ viewedFirstId }, { viewedFirstId = it }),
            viewedFirstTagRef = StateRef({ viewedFirstTag }, { viewedFirstTag = it }),
            watchWords = watchWords,
            refreshFn = { sort, manual -> refresh(sort, manual) },
        )
    }
    suspend fun showCachedThenRefresh(sort: ClassicCatalogSort, forceRefresh: Boolean = false) {
        // The snapshot is the board's own order: in "そ順"/"監視" it is not the
        // list asked for, so the catalog is fetched in that order instead.
        if (catalogExtraMode != null) {
            refresh(sort)
            return
        }
        val cached = store.loadCatalogSnapshot(board.key, sort)
        cached?.let {
            catalogLoad.showIfAsked(ToshiakiCatalogOrder(sort, null), it.items) {
                catalogHistoryGeneration = 0
                catalogReplyDeltas = emptyMap()
                itemsExtraMode = null
                catalogItemStates = it.itemStates
                lastUpdatedAtEpochMillis = classicCatalogCachedAtForSession(
                    snapshotRevision = it.revision,
                    fetchedAtEpochMillis = it.fetchedAtEpochMillis,
                    freshSnapshotRevision = freshSnapshotRevision
                )
                lastSnapshotRevision = it.revision
                catalogContentReady = true
                // A load still running keeps its loader (re-audit L11: it went away while the old order was being fetched).
                if (!refreshMutex.isLocked) {
                    loading = false
                    showLoadingIndicator = false
                }
            }
        }
        // The legacy setting is specifically about opening an already cached
        // catalog.  Always refreshing here made OFF indistinguishable from ON
        // and caused every return to the board to hit the network.
        val reloadOnOpen = preferences.classicPreferenceValue(
            "catalog", "catalogOpenWithReload", "カタログを開いた時リロードを行う"
        ) == "ON"
        val entryOnly = preferences.classicPreferenceValue("catalog", TOSHIAKI_CATALOG_ENTRY_REFRESH_KEY) == "ON"
        if (toshiakiCatalogShouldReload(cached != null, reloadOnOpen, entryOnly, explicitCatalogOpen, forceRefresh)) {
            refresh(sort)
        }
    }
    suspend fun showPreviousCatalogGeneration() {
        if (loading) {
            transientMessage = "読み込み中です"
            return
        }
        // "そ順"/"監視" keep no earlier lists: the board's own order shown under their heading was not what was asked for
        // (re-audit L14).
        toshiakiCatalogRollbackRefusal(catalogExtraMode)?.let {
            transientMessage = it
            return
        }
        val nextGeneration = catalogHistoryGeneration + 1
        if (nextGeneration > TOSHIAKI_CATALOG_MAX_ROLLBACK_GENERATIONS) {
            transientMessage = "これ以上戻せません"
            return
        }
        val order = ToshiakiCatalogOrder(preference.sort, null)
        val snapshot = store.loadCatalogSnapshot(board.key, order.sort, nextGeneration)
        if (snapshot == null) {
            transientMessage = "これ以上戻せません"
            return
        }
        // Another order chosen while the earlier list was read: that order's list stays.
        catalogLoad.showIfAsked(order, snapshot.items) {
            catalogHistoryGeneration = nextGeneration
            catalogReplyDeltas = emptyMap()
            itemsExtraMode = null
            catalogItemStates = snapshot.itemStates
            lastUpdatedAtEpochMillis = snapshot.fetchedAtEpochMillis
            error = null
            transientMessage = "カタログをリロード${nextGeneration}回前の状態に戻しました"
        }
    }
    fun persistPreference(next: ClassicCatalogPreference, reload: Boolean = false) {
        preference = next
        catalogStoreWork.launchTold("catalog preference persistence") {
            catalogLoad.storePreference(store, next)
            if (reload) showCachedThenRefresh(next.sort)
        }
    }
    val latestShowCachedThenRefresh by rememberUpdatedState<suspend (ClassicCatalogSort, Boolean) -> Unit> { sort, forceRefresh ->
        showCachedThenRefresh(sort, forceRefresh)
    }
    LaunchedEffect(
        board.key,
        catalogLimit,
        preferences.classicPreferenceValue(
            "catalog", "catalogOpenWithReload", "カタログを開いた時リロードを行う"
        )
    ) {
        try {
            preference = store.loadCatalogPreference(board.key)
            preferenceLoaded = true
            val lastRequestedCount = store.loadPreference(
                toshiakiCatalogLastFetchCountKey(board.key, preference.sort)
            )?.toIntOrNull()
            latestShowCachedThenRefresh(preference.sort, lastRequestedCount != catalogLimit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Logger.e("CompatibilityCatalog", "Failed to load catalog preferences", failure)
            error = failure.toCompatUserMessage("カタログ設定を読み込めませんでした")
            catalogLoad.openingFailed(loadRuns = refreshMutex.isLocked)
        }
    }
    LaunchedEffect(catalogRefreshGeneration, catalogReloadScrollTopEnabled) {
        val entryToTop = explicitCatalogOpen && preferences.classicPreferenceValue("catalog", TOSHIAKI_CATALOG_ENTRY_REFRESH_KEY) == "ON"
        if (catalogRefreshGeneration == 0 || (!catalogReloadScrollTopEnabled && !entryToTop)) return@LaunchedEffect
        // Run after the new item snapshot has been measured. Calling
        // scrollToItem from the network coroutine can race LazyGrid/LazyColumn
        // layout on Android 11 and leave the old position visible (#27).
        withFrameNanos { }
        if (catalogLayout == ClassicCatalogLayout.GRID) {
            catalogGridState.scrollToItem(0)
        } else {
            catalogListState.scrollToItem(0)
        }
    }
    LaunchedEffect(layoutSwitchGeneration) {
        if (layoutSwitchGeneration == 0) return@LaunchedEffect
        // The reference app recreates CatalogActivity when switching between
        // grid and list, which leaves its centered 50dp loading image visible
        // while the replacement view is built. Keep the Compose layout switch
        // local, but retain the same visible feedback for at least one frame.
        withFrameNanos { }
        delay(TOSHIAKI_CATALOG_LAYOUT_SWITCH_LOADING_MIN_MILLIS)
        layoutSwitchLoading = false
    }
    LaunchedEffect(toolbarRefreshToken, initialToolbarItems) {
        try {
            toolbarItems = initialToolbarItems ?: store.loadToolbar(ClassicToolbarSurface.CATALOG)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Logger.e("CompatibilityCatalog", "Failed to load catalog toolbar", failure)
        }
    }
    val platformAiLock = com.valoser.futacha.shared.ui.LocalFutachaAppLockHolder.current
    val latestOnPlatformAiCommandConsumed by rememberUpdatedState(onPlatformAiCommandConsumed)
    val latestManualRefresh by rememberUpdatedState<suspend () -> Unit> { refresh(manual = true) }
    LaunchedEffect(platformAiCommand, board.key) {
        val command = platformAiCommand ?: return@LaunchedEffect
        // As on the thread screen: never run while locked (E4-1).
        if (platformAiLock?.isUnlocked == false) return@LaunchedEffect
        when (command.action) {
            FutachaAiAction.ScrollCatalogToTop -> {
                if (catalogLayout == ClassicCatalogLayout.GRID) {
                    com.valoser.futacha.shared.util.scrollUnlessHeld { catalogGridState.animateScrollToItem(0) }
                } else {
                    com.valoser.futacha.shared.util.scrollUnlessHeld { catalogListState.animateScrollToItem(0) }
                }
            }
            FutachaAiAction.StartCatalogSearch -> searchActive = true
            FutachaAiAction.SearchCatalog -> {
                searchActive = true
                command.parameter("query", "q", "word", "keyword", "text")?.let { searchQuery = it }
            }
            FutachaAiAction.OpenBoardExternally -> openUrl(board.originalUrl)
            // As the toolbar's reload; after the order is known and a load already running (opening) has ended (L37).
            FutachaAiAction.RefreshCurrentBoard,
            FutachaAiAction.RefreshCatalog -> scope.launch {
                androidx.compose.runtime.snapshotFlow { preferenceLoaded || !loading }.first { it }
                refreshMutex.withLock { }
                latestManualRefresh()
            }
            FutachaAiAction.SetCatalogMode -> resolvePlatformAiCatalogSort(command)?.let { sort ->
                // Already stored by the host: the screen takes the order and reads the catalog again in it.
                catalogExtraMode = null
                preference = preference.copy(sort = sort)
                if (preferenceLoaded) launchCatalogLoadSafely("catalog order change", "カタログを読み込めませんでした") {
                    latestShowCachedThenRefresh(sort, true)
                }
            }
            else -> Unit
        }
        latestOnPlatformAiCommandConsumed(command)
    }
    // An open drawer takes the back first; the app's Back closes it (L63: the search was closed first).
    BackHandler(enabled = searchActive && !isDrawerOpen) {
        searchActive = false
        searchQuery = ""
    }
    with(catalogLoad.errorState) { EndsAfter { 3_000 } }
    with(transientMessageState) { EndsAfter { 2_000 } }
    LaunchedEffect(pendingDroppedUndoIds) {
        if (pendingDroppedUndoIds.isNotEmpty()) {
            delay(7_000)
            pendingDroppedUndoIds = emptySet()
        }
    }
    val catalogCommands = listOf(
        ToshiakiToolbarCommand("post", toshiakiToolbarArtwork(ClassicToolbarSurface.CATALOG, "post"), "スレ立て", onClick = onOpenBuild),
        ToshiakiToolbarCommand("reload", toshiakiToolbarArtwork(ClassicToolbarSurface.CATALOG, "reload"), "リロード") { if (!loading) scope.launch { refresh(manual = true) } },
        ToshiakiToolbarCommand("search", toshiakiToolbarArtwork(ClassicToolbarSurface.CATALOG, "search"), "スレッド検索") { searchActive = true },
        ToshiakiToolbarCommand("sort", toshiakiToolbarArtwork(ClassicToolbarSurface.CATALOG, "sort"), "表示順") { sortDialogOpen = true },
        ToshiakiToolbarCommand("board", toshiakiToolbarArtwork(ClassicToolbarSurface.CATALOG, "board"), "板一覧", onClick = { boardSelectorOpen = true }),
        ToshiakiToolbarCommand(
            "tab",
            toshiakiToolbarArtwork(
                ClassicToolbarSurface.CATALOG,
                "tab",
                selected = hasCompatTabToolbarUpdate(tabs)
            ),
            "タブ",
            showUpdateBadge = hasCompatTabToolbarUpdate(tabs),
            onClick = onToggleSelector
        ),
        ToshiakiToolbarCommand("privacy", toshiakiToolbarArtwork(ClassicToolbarSurface.CATALOG, "privacy"), "プライバシー") {
            catalogStoreWork.launchTold("catalog privacy persistence") {
                store.savePreference(TOSHIAKI_COMMON_PRIVACY_STORAGE_KEY, if (catalogPrivacyEnabled) "OFF" else "ON")
            }
        },
        ToshiakiToolbarCommand(
            "bypass",
            toshiakiToolbarArtwork(
                ClassicToolbarSurface.CATALOG,
                "bypass",
                selected = preferences[TOSHIAKI_CACHE_ENABLED_KEY] != "ON"
            ),
            "通信の軽量化"
        ) {
            val enabled = preferences[TOSHIAKI_CACHE_ENABLED_KEY] == "ON"
            val toggle = nextCompatCacheToggle(enabled)
            catalogStoreWork.launchTold("catalog cache preference persistence") {
                store.savePreference(TOSHIAKI_CACHE_ENABLED_KEY, toggle.storedValue)
                transientMessage = toggle.message
            }
        },
        ToshiakiToolbarCommand("check", toshiakiToolbarArtwork(ClassicToolbarSurface.CATALOG, "check"), "更新の確認") {
            transientMessage = "開いているスレの更新を確認しています"
            onCheckUpdates()
        },
        ToshiakiToolbarCommand("undo", toshiakiToolbarArtwork(ClassicToolbarSurface.CATALOG, "undo"), "リロード前に戻す") {
            launchCatalogLoadSafely("earlier catalog load", "前のカタログを読み込めませんでした") { showPreviousCatalogGeneration() }
        },
        ToshiakiToolbarCommand("dropped", toshiakiToolbarArtwork(ClassicToolbarSurface.CATALOG, "dropped"), "消えたスレ") {
            launchCatalogLoadSafely("dropped catalog load", "消えたスレを読み込めませんでした") {
                val loaded = store.loadDroppedCatalogItems(board.key)
                droppedIsolatedOnly = false
                droppedDialogItems = loaded
            }
        },
        ToshiakiToolbarCommand(
            "quickng",
            toshiakiToolbarArtwork(
                ClassicToolbarSurface.CATALOG,
                "quickng",
                selected = catalogNgEnabled
            ),
            "NG",
            selected = catalogNgEnabled,
            onClick = {
                catalogStoreWork.launchTold("catalog NG preference persistence") {
                    store.savePreference(
                        "compat.catalog.NG機能",
                        if (catalogNgEnabled) "OFF" else "ON"
                    )
                }
            }
        ),
        ToshiakiToolbarCommand("drawer", toshiakiToolbarArtwork(ClassicToolbarSurface.CATALOG, "drawer"), "ドロワーを開く", onClick = onOpenDrawer)
    ).let { rememberSteadyToolbarCommands(it) }
    droppedDialogItems?.let { dropped ->
        BackHandler { droppedDialogItems = null }
        val enableTracking: () -> Unit = {
            catalogStoreWork.launchTold("dropped thread tracking") { store.savePreference(TOSHIAKI_DROPPED_TRACKING_STORAGE_KEY, "ON") }
        }
        ToshiakiDroppedCatalogScreen(
            boardName = board.name,
            entries = dropped,
            onBack = { droppedDialogItems = null },
            onOpenThread = { item ->
                droppedDialogItems = null
                onOpenThread(item)
            },
            onDeleteDieEntries = {
                store.deleteDroppedCatalogItems(board.key, ClassicCatalogDroppedClass.DIE)
                val left = store.loadDroppedCatalogItems(board.key)
                droppedCatalogItems = left
                // Shown again only while the list is still open: closed during the delete, it stays closed.
                droppedDialogItems = toshiakiDroppedListAfterDelete(shown = droppedDialogItems, left = left)
            },
            onAddTab = onAddTab,
            isTabOpen = { item ->
                val key = canonicalizeSiteThreadUrlAsLegacy(item.threadUrl)?.let { compatTabKey(it.canonicalUrl) }
                key != null && tabs.any { it.key == key }
            },
            onSendDel = effectiveRepository?.let { toshiakiCatalogDelSender(it, board.originalUrl) },
            isolatedOnly = droppedIsolatedOnly,
            onEnableTracking = enableTracking.takeIf { !catalogDroppedTrackingEnabled }
        )
        return
    }
    ToshiakiCatalogScaffold(
        activeTabKey = activeTabKey,
        board = board,
        catalogCommands = catalogCommands,
        catalogExtraModeRef = StateRef({ catalogExtraMode }, { catalogExtraMode = it }),
        catalogExtractRules = catalogExtractRules,
        catalogFastScrollEnabled = catalogFastScrollEnabled,
        catalogFullTitles = catalogFullTitles,
        catalogGridState = catalogGridState,
        catalogLoad = catalogLoad,
        catalogImageNgProgressState = catalogImageNgProgressState,
        catalogImageNgProgressShown = preferences.classicPreferenceValue("catalog", TOSHIAKI_CATALOG_IMAGE_NG_PROGRESS_KEY) != "OFF",
        catalogLayout = catalogLayout,
        catalogListState = catalogListState,
        catalogLowQuality = catalogLowQuality,
        catalogPrivacyEnabled = catalogPrivacyEnabled,
        catalogPullRefreshEnabled = catalogPullRefreshEnabled,
        catalogScrollIndicator = catalogScrollIndicator,
        catalogVolumeKeyAction = catalogVolumeKeyAction,
        cropCatalogThumbnails = cropCatalogThumbnails,
        designLoading = designLoading,
        displayedCatalogItems = displayedCatalogItems,
        droppedClassByThreadId = droppedClassByThreadId,
        gridFontSize = gridFontSize,
        gridTitleLength = gridTitleLength,
        handleCatalogLongTap = { handleCatalogLongTap(it) },
        isDrawerOpen = isDrawerOpen,
        landscapeColumns = landscapeColumns,
        listFontSize = listFontSize,
        listTitleLength = listTitleLength,
        onBack = onBack,
        onCheckUpdates = onCheckUpdates,
        onCloseDrawer = onCloseDrawer,
        onCloseTab = onCloseTab,
        onOpenDisplayOptions = onOpenDisplayOptions,
        onOpenDrawer = onOpenDrawer,
        onOpenHelp = onOpenHelp,
        onOpenSettings = onOpenSettings,
        onOpenThread = onOpenThread,
        onSelectTab = onSelectTab,
        onToolbarEdit = onToolbarEdit,
        otherMenuRouteRef = StateRef({ otherMenuRoute }, { otherMenuRoute = it }),
        catalogDialogs = catalogDialogs,
        portraitColumns = portraitColumns,
        preferences = preferences,
        privacyAlpha = privacyAlpha,
        refreshFn = { sort, manual -> refresh(sort, manual) },
        scope = scope,
        searchActiveRef = StateRef({ searchActive }, { searchActive = it }),
        searchQueryRef = StateRef({ searchQuery }, { searchQuery = it }),
        selectorLongTapAction = selectorLongTapAction,
        selectorScale = selectorScale,
        selectorOpen = selectorOpen,
        selectorPresentation = selectorPresentation,
        showReplyCountOnThumbnail = showReplyCountOnThumbnail,
        tabs = tabs,
        toolbarItemsRef = StateRef({ toolbarItems }, { toolbarItems = it }),
        transientMessageRef = StateRef({ transientMessage }, { transientMessage = it }),
        watchWords = watchWords,
    )

    if (sortDialogOpen) {
        ToshiakiCatalogSortDialog(
            selected = preference.sort,
            viewedFirstEnabled = viewedFirstEnabled,
            onToggleViewedFirst = {
                catalogStoreWork.launchTold("viewed thread order persistence") {
                    store.savePreference(viewedFirstKey, if (viewedFirstEnabled) "OFF" else "ON")
                }
            },
            onDismiss = { sortDialogOpen = false },
            onSelected = { selected ->
                sortDialogOpen = false
                if (catalogExtraMode != null) {
                    // Back to one of the six: the extra order is removed and the catalog read again in that order.
                    // The board's snapshot of that order is shown at once, not the list of the extra order.
                    catalogExtraMode = null
                    persistPreference(preference.copy(sort = selected), reload = false)
                    catalogStoreWork.launchTold("catalog extra order removal") {
                        store.savePreferences(mapOf(toshiakiCatalogExtraModeKey(board.key) to null))
                        if (preferenceLoaded) showCachedThenRefresh(selected, forceRefresh = true)
                    }
                } else {
                    persistPreference(preference.copy(sort = selected), reload = preferenceLoaded)
                }
            },
            extraModes = if (catalogExtraModesEnabled) ToshiakiCatalogExtraMode.entries else emptyList(),
            onIsolated = {
                sortDialogOpen = false
                launchCatalogLoadSafely("isolated catalog load", "隔離されたスレを読み込めませんでした") {
                    val loaded = store.loadDroppedCatalogItems(board.key)
                    droppedIsolatedOnly = true
                    droppedDialogItems = loaded
                }
            },
            onExtraSelected = { mode ->
                sortDialogOpen = false
                catalogExtraMode = mode
                catalogStoreWork.launchTold("catalog extra order persistence") {
                    store.savePreference(toshiakiCatalogExtraModeKey(board.key), mode.storedValue)
                    if (preferenceLoaded) refresh()
                }
            }
        )
    }
    ToshiakiCatalogOtherMenuHost(
        catalogDialogs = catalogDialogs,
        board = board,
        canUndoClose = canUndoClose,
        catalogGridState = catalogGridState,
        catalogLayout = catalogLayout,
        catalogListState = catalogListState,
        catalogNgEnabled = catalogNgEnabled,
        catalogPrivacyEnabled = catalogPrivacyEnabled,
        catalogStoreWork = catalogStoreWork,
        catalogLoad = catalogLoad,
        managedNgKindRef = StateRef({ managedNgKind }, { managedNgKind = it }),
        onCheckUpdates = onCheckUpdates,
        onOpenCommonNg = onOpenCommonNg,
        onOpenWatcher = onOpenWatcher,
        onUndoClose = onUndoClose,
        openUrl = openUrl,
        otherMenuRouteRef = StateRef({ otherMenuRoute }, { otherMenuRoute = it }),
        persistPreferenceFn = { next, reload -> persistPreference(next, reload) },
        preferences = preferences,
        scope = scope,
        serverSearchAvailable = serverSearchAvailable,
        store = store,
        toolbarItemsRef = StateRef({ toolbarItems }, { toolbarItems = it }),
        transientMessageRef = StateRef({ transientMessage }, { transientMessage = it }),
    )
    ToshiakiCatalogNgManagerHost(
        board = board,
        catalogImageNgPhashThreshold = catalogImageNgPhashThreshold,
        catalogRules = catalogRules,
        catalogStoreWork = catalogStoreWork,
        managedNgKindRef = StateRef({ managedNgKind }, { managedNgKind = it }),
        ngRules = ngRules,
        store = store,
        transientMessageRef = StateRef({ transientMessage }, { transientMessage = it }),
    )
    if (watchWordsDialogOpen) {
        ToshiakiWatcherManager(
            store = store, repository = repository,
            onDismiss = { watchWordsDialogOpen = false },
            onResultsChanged = { launchCatalogLoadSafely("watch refresh", "巡回後の更新に失敗しました") { refresh(preference.sort) } }
        )
    }
    ToshiakiCatalogArchiveSearchHost(
        archiveBaseUrl = archiveBaseUrl,
        archiveSearchHistory = archiveSearchHistory,
        archiveSearchNoticeHidden = archiveSearchNoticeHidden,
        catalogDialogs = catalogDialogs,
        board = board,
        httpClient = httpClient,
        catalogStoreWork = catalogStoreWork,
        localHistory = localHistory,
        onOpenThread = onOpenThread,
        store = store,
        transientMessageRef = StateRef({ transientMessage }, { transientMessage = it }),
    )
    if (cacheSearchOpen) {
        ToshiakiCatalogCacheSearchDialog(
            httpClient = httpClient,
            store = store,
            boardKey = board.key,
            boardUrl = board.originalUrl,
            localHistory = localHistory,
            initialSearchHistory = normalizeCompatCacheSearchHistory(
                preferences[TOSHIAKI_CACHE_SEARCH_HISTORY_KEY].orEmpty()
            ),
            onSearchHistoryChanged = { values ->
                catalogStoreWork.launchTold("cache search history persistence") {
                    store.savePreference(TOSHIAKI_CACHE_SEARCH_HISTORY_KEY, values.joinToString("\n"))
                }
            },
            onDismiss = { cacheSearchOpen = false },
            onOpenThread = { item ->
                cacheSearchOpen = false
                onOpenThread(item)
            }
        )
    }
    if (boardSelectorOpen) {
        ToshiakiBottomPopup(
            alignment = Alignment.BottomCenter,
            onDismiss = { boardSelectorOpen = false }
        ) {
            boards.forEach { candidate ->
                TextButton(
                    onClick = {
                        boardSelectorOpen = false
                        if (candidate.key != board.key) onBoardSelected(candidate)
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) {
                    Text(
                        candidate.name,
                        modifier = Modifier.fillMaxWidth(),
                        color = toshiakiPopupContent(LocalCompatibilityPalette.current)
                    )
                }
            }
        }
    }
    contextItem?.let { item ->
        val mediaAvailable = item.fullImageUrl != null || item.thumbnailUrl != null
        val choices = toshiakiCatalogContextLabels() + TOSHIAKI_CATALOG_PICK_NG_WORD + TOSHIAKI_CATALOG_PICK_WATCH_WORD
        ToshiakiLegacyChoiceDialog(
            onDismiss = { contextItem = null },
            choices = choices,
            enabled = { choice ->
                when (choice) {
                    "NG画像に登録" -> mediaAvailable
                    "delを送信する", "delとNGスレッドに登録",
                    "delとNGスレッドとNGワードに登録" -> repository != null
                    else -> true
                }
            },
            testTag = "compat-catalog-context-menu",
            onChoice = { choice ->
                when (choice) {
                    "NGスレッドに登録" -> addNgRules(item, thread = true, word = false, image = false)
                    "NGスレッドとNGワードに登録" -> addNgRules(item, thread = true, word = true, image = false)
                    "NG画像に登録" -> catalogImageNgRegistrationItem = item
                    TOSHIAKI_CATALOG_PICK_NG_WORD -> wordPick = item to PickedWordList.NG
                    TOSHIAKI_CATALOG_PICK_WATCH_WORD -> wordPick = item to PickedWordList.WATCH
                    "delを送信する" -> pendingDelete = ToshiakiCatalogDeleteRequest(item)
                    "delとNGスレッドに登録" ->
                        pendingDelete = ToshiakiCatalogDeleteRequest(item, addThreadNg = true)
                    "delとNGスレッドとNGワードに登録" ->
                        pendingDelete = ToshiakiCatalogDeleteRequest(item, addThreadNg = true, addWordNg = true)
                    "タブに追加する" -> {
                        onAddTab(item) { transientMessage = "タブに追加しました" }
                    }
                }
            }
        )
    }
    wordPick?.let { (item, list) ->
        ToshiakiWordPickDialog(
            // The whole title: the cell's own is cut to the shown length, and the words are matched with the whole.
            text = catalogFullTitles[item.id] ?: item.title.orEmpty(),
            list = list,
            onDismiss = { wordPick = null },
            onRegister = { word ->
                wordPick = null
                when (list) {
                    PickedWordList.NG -> addNgWord(word)
                    // This board or every board is asked next, as for the other rules of the catalog.
                    PickedWordList.WATCH -> chooseCatalogRule(item.copy(title = word), ClassicNgKind.CATALOG_EXTRACT)
                }
            }
        )
    }
    catalogImageNgRegistrationItem?.let { item ->
        ToshiakiImageNgRegistrationDialog(
            imageUrl = item.thumbnailUrl ?: item.fullImageUrl.orEmpty(),
            initialMemo = item.title.orEmpty().cutText(MAX_COMPAT_NG_MEMO_CHARS),
            onDismiss = { catalogImageNgRegistrationItem = null },
            onRegister = { memo, localOnly ->
                catalogImageNgRegistrationItem = null
                addCatalogImagePhashRule(item, memo, localOnly)
            }
        )
    }
    pendingDelete?.let { request ->
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { if (!deleting) pendingDelete = null },
            title = { Text("削除依頼 ${request.item.title.orEmpty()}") },
            confirmButton = {
                TextButton(
                    enabled = !deleting,
                    onClick = {
                        val activeRepository = repository ?: return@TextButton
                        deleting = true
                        // Closes however it ended: the words of a failure are told by the screen, behind this window.
                        lastingWork.asScope.launchAlwaysCleaning(cleanUp = { deleting = false; pendingDelete = null }) {
                            runSuspendCatchingPreservingCancellation {
                                activeRepository.requestDeletion(board.originalUrl, request.item.id, request.item.id, "110")
                            }.onSuccess {
                                // The NG asked with the del is written on this same lasting work before 「delを送信しました」:
                                // leaving the catalog never drops it, and a failed write is told with the del.
                                val rules = if (request.addThreadNg || request.addWordNg) {
                                    catalogNgRules(request.item, request.addThreadNg, request.addWordNg, image = false)
                                } else emptyList()
                                transientMessage = runSuspendCatchingPreservingCancellation {
                                    writeToshiakiCatalogNgRules(store, board.key, rules, Clock.System.now().toEpochMilliseconds())
                                }.fold(
                                    onSuccess = { "delを送信しました" },
                                    onFailure = { failure ->
                                        Logger.e("CompatibilityCatalog", "catalog NG with a del failed", failure)
                                        "delを送信しましたが、NGの保存に失敗しました: ${failure.message.orEmpty()}"
                                    }
                                )
                            }.onFailure { throwable ->
                                transientMessage = throwable.toCompatUserMessage("delを送信できませんでした")
                            }
                        }
                    }
                ) { Text(if (deleting) "送信中" else "送信する") }
            },
            dismissButton = { TextButton(enabled = !deleting, onClick = { pendingDelete = null }) { Text("キャンセル") } }
        ) }
    }
    catalogRuleRequest?.let { request ->
        ToshiakiCatalogRuleScopeDialog(
            kind = request.kind,
            onDismiss = { catalogRuleRequest = null },
            onSelect = { allBoards ->
                catalogRuleRequest = null
                addCatalogRule(request.item, request.kind, allBoards)
            }
        )
    }

}

/** One NG rule a catalog cell's menu asks for: its normalized value, its kind and the words it shows. */
internal data class ToshiakiCatalogNgEntry(val value: String, val kind: ClassicNgKind, val shown: String)

/**
 * Writes the catalog NG rules a person asked for, from a cell's menu or with a del. A rule not saved (its board went
 * away meanwhile) throws, so the screen says it failed instead of 「登録しました」.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun writeToshiakiCatalogNgRules(store: ClassicStore, boardKey: String, rules: List<ToshiakiCatalogNgEntry>, now: Long) {
    rules.forEach { (value, kind, shown) ->
        check(store.upsertNgRule(
            ClassicNgRule(
                id = classicNgRuleId(kind, boardKey, value),
                kind = kind,
                scopeKey = boardKey,
                normalizedValue = value,
                imageUrl = value.takeIf { kind == ClassicNgKind.CATALOG_IMAGE },
                memo = shown.cutText(MAX_COMPAT_NG_MEMO_CHARS),
                createdAtEpochMillis = now
            )
        )) { "the NG rule was not saved" }
    }
}

/**
 * The 消えたスレ list after its 落ちスレ were deleted: the rows left while the list is still shown, nothing when it was
 * closed meanwhile (a list closed during the delete is never opened again by it).
 */
internal fun <T> toshiakiDroppedListAfterDelete(shown: List<T>?, left: List<T>): List<T>? = if (shown == null) null else left

private data class ToshiakiCatalogDeleteRequest(
    val item: CatalogItem,
    val addThreadNg: Boolean = false,
    val addWordNg: Boolean = false
)

private data class ToshiakiCatalogRuleRequest(
    val item: CatalogItem,
    val kind: ClassicNgKind
)

/** The del (reason 110) of a thread in [boardUrl]: the screen that takes it runs it on lasting work. */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal fun toshiakiCatalogDelSender(repository: BoardRepository, boardUrl: String): suspend (CatalogItem) -> Unit =
    { item -> repository.requestDeletion(boardUrl, item.id, item.id, "110") }
