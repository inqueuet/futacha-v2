@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicCatalogSnapshot
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.buildCompatCatalogReplyDeltas
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicWatcherRepository
import com.valoser.futacha.shared.classic.classicWatchWordsForBoard
import com.valoser.futacha.shared.classic.collectCompatWatchMatches
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.CancellationException
import kotlin.time.Clock
import com.valoser.futacha.shared.classic.classicCatalogFetchSettings
import com.valoser.futacha.shared.util.StateRef

internal suspend fun refreshToshiakiCatalog(
    sort: ClassicCatalogSort, manual: Boolean,
    board: ClassicBoard,
    catalogLoad: ToshiakiCatalogLoadState,
    catalogDroppedTrackingEnabled: Boolean,
    catalogLimit: Int,
    catalogRules: List<ClassicNgRule>,
    createdThreadToken: Long,
    catalogDialogs: ToshiakiCatalogDialogState,
    effectiveRepository: BoardRepository?,
    latestCatalogBoardKeyRef: StateRef<String>,
    latestViewedHistoryRef: StateRef<List<ClassicHistoryEntry>>,
    catalogStoreWork: ToshiakiStoreWork,
    localHistory: List<ClassicHistoryEntry>,
    onFreshSnapshotCommitted: (String, Long) -> Unit,
    preferences: Map<String, String>,
    queuedRefresh: Array<Pair<ClassicCatalogSort, Any?>?>,
    refreshMutex: Mutex,
    runningRefresh: Array<Pair<ClassicCatalogSort, Any?>?>,
    store: ClassicStore,
    transientMessageRef: StateRef<String?>,
    viewedFirstEnabled: Boolean,
    viewedFirstIdRef: StateRef<String?>,
    viewedFirstTagRef: StateRef<String?>,
    watchWords: List<String>,
    refreshFn: suspend (ClassicCatalogSort, Boolean) -> Unit,
) {
    var catalogContentReady by catalogLoad.catalogContentReadyState
    // The extra order as asked for now, from the load state: one handed in by the screen that began a load was that
    // screen's own, and the reload promised for a newer choice was fetched in the older order.
    val catalogExtraMode = catalogLoad.extraModeAskedForNow()
    var error by catalogLoad.errorState
    val latestCatalogBoardKey by latestCatalogBoardKeyRef
    var loading by catalogLoad.loadingState
    var showLoadingIndicator by catalogLoad.showLoadingIndicatorState
    var transientMessage by transientMessageRef
    var preference by catalogLoad.preferenceState
    suspend fun refresh(sort: ClassicCatalogSort = preference.sort, manual: Boolean = false): Unit = refreshFn(sort, manual)

    if (!refreshMutex.tryLock()) {
        if (runningRefresh[0] != (sort to catalogExtraMode)) {
            // Another order: fetched as soon as the running load ends.
            queuedRefresh[0] = sort to catalogExtraMode
            transientMessage = "読み込み中です。終わったら選んだ並び順で読み直します"
        } else {
            // Back to the order being loaded: that load is shown, and nothing else is read after it.
            queuedRefresh[0] = null
            transientMessage = "読み込み中です"
        }
        return
    }
    runningRefresh[0] = sort to catalogExtraMode
    try {
        val activeRepository = effectiveRepository
        if (activeRepository == null) {
            error = "通信機能を初期化できませんでした"
            return
        }
        loading = true
        // The order this refresh fetches in: the screen may switch while it runs.
        val fetchedExtraMode = catalogExtraMode
        // The compatibility reference app keeps its centered loader above the
        // existing catalog while a refresh is running. Hiding it merely
        // because a cached snapshot is visible is what made #69 appear
        // unfixed on Android 11.
        showLoadingIndicator = true
        val refreshResult = try {
            val refreshResult = withSilenceLimitOrNull(TOSHIAKI_CATALOG_REFRESH_TIMEOUT_MILLIS) {
                fetchCompatCatalogItems(
                    repository = activeRepository,
                    boardUrl = board.originalUrl,
                    baseMode = sort.toCatalogMode(),
                    extraMode = fetchedExtraMode,
                    settings = classicCatalogFetchSettings(catalogLimit),
                    watchWords = { toshiakiCatalogWatchModeWords(watchWords, catalogRules) }
                )
            }?.let { Result.success(it) }
                ?: Result.failure<List<CatalogItem>>(ToshiakiCatalogRefreshTimeoutException())
            refreshResult
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Result.failure(failure)
        }
        try {
            refreshResult.onSuccess { rawItems ->
                applyToshiakiCatalogRefresh(
                    rawItems = rawItems, sort = sort, manual = manual, board = board, catalogLoad = catalogLoad,
                    catalogDroppedTrackingEnabled = catalogDroppedTrackingEnabled, catalogLimit = catalogLimit,
                    createdThreadToken = createdThreadToken, catalogDialogs = catalogDialogs,
                    activeRepository = activeRepository, fetchedExtraMode = fetchedExtraMode,
                    latestViewedHistoryRef = latestViewedHistoryRef,
                    catalogStoreWork = catalogStoreWork, localHistory = localHistory,
                    onFreshSnapshotCommitted = onFreshSnapshotCommitted, preferences = preferences,
                    queuedRefresh = queuedRefresh, store = store, viewedFirstEnabled = viewedFirstEnabled,
                    viewedFirstIdRef = viewedFirstIdRef, viewedFirstTagRef = viewedFirstTagRef,
                )
            }.onFailure { failure ->
                error = if (failure is ToshiakiCatalogRefreshTimeoutException) {
                    "カタログの更新がタイムアウトしました。再度お試しください"
                } else {
                    failure.toCompatUserMessage("カタログを取得できませんでした")
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            error = failure.toCompatUserMessage("カタログの更新に失敗しました")
        }
    } finally {
        catalogContentReady = true
        loading = false
        showLoadingIndicator = false
        runningRefresh[0] = null
        refreshMutex.unlock()
    }
    queuedRefresh[0]?.let { (queued, _) ->
        queuedRefresh[0] = null
        if (latestCatalogBoardKey == board.key) refresh(queued)
    }

}

// A fetched catalog put on the screen and in the store, in a function of its own: a coroutine's body grows with each
// suspension and the variables it keeps, and the refresh's one body had passed 50,000 code units (ART stops past
// 65,535; tools/check-dex-method-sizes.py holds every method well below).
private suspend fun applyToshiakiCatalogRefresh(
    rawItems: List<CatalogItem>,
    sort: ClassicCatalogSort, manual: Boolean,
    board: ClassicBoard,
    catalogLoad: ToshiakiCatalogLoadState,
    catalogDroppedTrackingEnabled: Boolean,
    catalogLimit: Int,
    createdThreadToken: Long,
    catalogDialogs: ToshiakiCatalogDialogState,
    activeRepository: BoardRepository,
    fetchedExtraMode: ToshiakiCatalogExtraMode?,
    latestViewedHistoryRef: StateRef<List<ClassicHistoryEntry>>,
    catalogStoreWork: ToshiakiStoreWork,
    localHistory: List<ClassicHistoryEntry>,
    onFreshSnapshotCommitted: (String, Long) -> Unit,
    preferences: Map<String, String>,
    queuedRefresh: Array<Pair<ClassicCatalogSort, Any?>?>,
    store: ClassicStore,
    viewedFirstEnabled: Boolean,
    viewedFirstIdRef: StateRef<String?>,
    viewedFirstTagRef: StateRef<String?>,
) {
    var catalogHistoryGeneration by catalogLoad.catalogHistoryGenerationState
    var catalogItemStates by catalogLoad.catalogItemStatesState
    var catalogRefreshGeneration by catalogLoad.catalogRefreshGenerationState
    var catalogReplyDeltas by catalogLoad.catalogReplyDeltasState
    var droppedCatalogItems by catalogDialogs.droppedCatalogItemsState
    var droppedCatalogItemsLoaded by catalogDialogs.droppedCatalogItemsLoadedState
    var error by catalogLoad.errorState
    val items by catalogLoad.itemsState
    var itemsExtraMode by catalogLoad.itemsExtraModeState
    var lastSnapshotRevision by catalogLoad.lastSnapshotRevisionState
    var lastUpdatedAtEpochMillis by catalogLoad.lastUpdatedAtEpochMillisState
    val latestViewedHistory by latestViewedHistoryRef
    var pendingDroppedUndoIds by catalogDialogs.pendingDroppedUndoIdsState
    var suppressedDroppedThreadIds by catalogDialogs.suppressedDroppedThreadIdsState
    var viewedFirstId by viewedFirstIdRef
    var viewedFirstTag by viewedFirstTagRef
            val loadedItems = rawItems.map { item ->
                if (isCompatFixtureBoard(board)) {
                    item.copy(threadUrl = toshiakiFixtureThreadUrl(board, item))
                } else {
                    item
                }
            }
            val fetchedAt = Clock.System.now().toEpochMilliseconds()
            val revision = maxOf(fetchedAt, lastSnapshotRevision + 1L)
            val previousSnapshot = store.loadCatalogSnapshot(board.key, sort)
            val replyDeltaBaseline = toshiakiCatalogReplyDeltaBaseline(
                fetchedExtraMode = fetchedExtraMode,
                shownExtraMode = itemsExtraMode,
                shownItems = items,
                boardSnapshotItems = previousSnapshot?.items.orEmpty()
            )
            // Up to thousands of rows: diff, NFKC watch matching and the
            // generation diff below run on the parsing dispatcher.
            val nextReplyDeltas = withContext(AppDispatchers.parsing) {
                buildCompatCatalogReplyDeltas(
                    current = loadedItems,
                    previous = replyDeltaBaseline
                )
            }
            // Another order chosen meanwhile is what the screen shows now: this result is stored, not shown over it
            // (re-audit L11: the old order replaced the new one). Decided by the order asked for now, also when that
            // order was shown from its cache with no load queued.
            val order = ToshiakiCatalogOrder(sort, fetchedExtraMode)
            catalogLoad.showIfAsked(order, loadedItems) {
                catalogReplyDeltas = nextReplyDeltas
                if (manual && viewedFirstEnabled) {
                    viewedFirstId = latestViewedHistory.filter { it.boardKey == board.key }
                        .maxByOrNull { it.lastVisitedEpochMillis }?.threadNo
                    viewedFirstTag = toshiakiViewedFirstTag(sort, fetchedExtraMode, createdThreadToken)
                }
                itemsExtraMode = fetchedExtraMode
                catalogHistoryGeneration = 0
                // The timestamp in the legacy toolbar describes the cached
                // snapshot being shown. A successful network refresh replaces
                // that snapshot, so clear the cache marker until the next
                // cached open (#46).
                lastUpdatedAtEpochMillis = null
            }
            val watchWordsAtRefresh = classicWatchWordsForBoard(preferences, board.key)
            val historyAtRefresh = localHistory
            val watchMatches = withContext(AppDispatchers.parsing) {
                collectCompatWatchMatches(
                    board = board,
                    items = loadedItems,
                    watchWords = watchWordsAtRefresh,
                    existingHistory = historyAtRefresh,
                    nowEpochMillis = fetchedAt
                )
            }
            // One write for the whole catalog, decoded off the main thread:
            // recording one by one re-read all 500 result slots per match.
            if (watchMatches.isNotEmpty()) {
                catalogStoreWork.launchTold("watch history persistence", "監視履歴の保存に失敗しました") {
                    withContext(AppDispatchers.io) { ClassicWatcherRepository(store).recordAll(watchMatches) }
                }
            }
            // A list of "そ順"/"監視" is shown only: it neither replaces the
            // board's snapshot of its own order nor drives the dropped
            // threads (which would mark every unmatched thread as gone).
            val commit = commitCompatCatalogRefresh(
                    store = store,
                    snapshot = ClassicCatalogSnapshot(
                        boardKey = board.key,
                        sort = sort,
                        revision = revision,
                        fetchedAtEpochMillis = fetchedAt,
                        items = loadedItems
                    ),
                    extraMode = fetchedExtraMode,
                    previousSnapshot = previousSnapshot,
                    trackDropped = catalogDroppedTrackingEnabled,
                    requestedThreadCount = catalogLimit,
                    probeMaxItems = TOSHIAKI_DROPPED_PROBE_MAX_ITEMS,
                    probeTimeoutMillis = TOSHIAKI_DROPPED_PROBE_TOTAL_TIMEOUT_MILLIS,
                    probe = { activeRepository.probeThread(it.threadUrl) }
                )
            if (commit == CatalogRefreshCommit.SAVED) {
                lastSnapshotRevision = revision
                onFreshSnapshotCommitted(board.key, revision)
                store.loadCatalogSnapshot(board.key, sort)?.let { committed ->
                    catalogLoad.showIfAsked(order, committed.items) { catalogItemStates = committed.itemStates }
                }
            }
            if (catalogDroppedTrackingEnabled && fetchedExtraMode == null) {
                val refreshedDropped = store.loadDroppedCatalogItems(board.key)
                val refreshedIds = refreshedDropped.mapTo(mutableSetOf()) { it.item.id }
                val newlyDroppedIds = if (droppedCatalogItemsLoaded) {
                    refreshedIds - droppedCatalogItems.mapTo(mutableSetOf()) { it.item.id }
                } else {
                    emptySet()
                }
                droppedCatalogItems = refreshedDropped
                droppedCatalogItemsLoaded = true
                suppressedDroppedThreadIds = suppressedDroppedThreadIds.intersect(refreshedIds)
                if (newlyDroppedIds.isNotEmpty()) pendingDroppedUndoIds = newlyDroppedIds
            }
            // Keep the request size alongside the snapshot. A cached
            // catalog from an older setting must not be presented as if
            // it satisfied the newly selected size (#17). An extra order
            // saved no snapshot, so it records no size either; nor does one that could not be written (the smaller list
            // stood, and the next open took it for the size chosen).
            val countHolds = when (commit) {
                CatalogRefreshCommit.SAVED, CatalogRefreshCommit.STALE -> true
                CatalogRefreshCommit.FAILED, CatalogRefreshCommit.NOT_THE_BOARDS -> false
            }
            if (countHolds) catalogStoreWork.launchTold("catalog fetch count persistence") {
                store.savePreference(
                    toshiakiCatalogLastFetchCountKey(board.key, sort),
                    catalogLimit.toString()
                )
            }
            error = null
            catalogRefreshGeneration++
}
