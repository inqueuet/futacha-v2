package com.valoser.futacha.shared.ui.toshiaki
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicDroppedCatalogItem
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import com.valoser.futacha.shared.classic.ClassicCatalogPreference
import com.valoser.futacha.shared.classic.ClassicCatalogItemState
import com.valoser.futacha.shared.model.CatalogItem

/** The search dialogs and the dropped-threads list open over the catalog shown. A new one for each board, like the `remember(board.key)` states it replaced. */
internal class ToshiakiCatalogDialogState {
    val serverSearchOpenState = mutableStateOf(false)
    var serverSearchOpen by serverSearchOpenState
    val droppedDialogItemsState = mutableStateOf<List<ClassicDroppedCatalogItem>?>(null)
    var droppedDialogItems by droppedDialogItemsState
    /** The dropped-threads list was opened from 「隔離」 of the orders: only the isolated ones. */
    val droppedIsolatedOnlyState = mutableStateOf(false)
    val droppedCatalogItemsState = mutableStateOf<List<ClassicDroppedCatalogItem>>(emptyList())
    var droppedCatalogItems by droppedCatalogItemsState
    val droppedCatalogItemsLoadedState = mutableStateOf(false)
    var droppedCatalogItemsLoaded by droppedCatalogItemsLoadedState
    val suppressedDroppedThreadIdsState = mutableStateOf<Set<String>>(emptySet())
    var suppressedDroppedThreadIds by suppressedDroppedThreadIdsState
    val pendingDroppedUndoIdsState = mutableStateOf<Set<String>>(emptySet())
    var pendingDroppedUndoIds by pendingDroppedUndoIdsState
    val cacheSearchOpenState = mutableStateOf(false)
    var cacheSearchOpen by cacheSearchOpenState
    val archiveSearchOpenState = mutableStateOf(false)
    var archiveSearchOpen by archiveSearchOpenState
}

/** The catalog shown and how it was loaded: its items, their states, the loading and layout switches, the sort settings. A new one for each board, like the `remember(board.key)` states it replaced. */
internal class ToshiakiCatalogLoadState(
    preferenceInitial: ClassicCatalogPreference,
) {
    private val shownItems = mutableStateOf<List<CatalogItem>>(emptyList())
    /** The list on screen. Written only by [showIfAsked], for the order the person has asked for now. */
    val itemsState: androidx.compose.runtime.State<List<CatalogItem>> = shownItems
    val items: List<CatalogItem> get() = shownItems.value

    /** The order the person has asked for now (the sort, and an extra order or none); set by the screen. */
    internal var askedOrder: () -> ToshiakiCatalogOrder? = { null }

    /** The extra order a load that begins now is to fetch, as asked for at this moment. */
    fun extraModeAskedForNow(): ToshiakiCatalogExtraMode? = askedOrder()?.extraMode

    /**
     * Shows [items], loaded for [order], only while [order] is still the one asked for, and then runs [alongside] (the
     * fields shown with the list). Every load (the cache, a refresh, its committed snapshot, an earlier generation)
     * ends here, so a load for an order the person has since left never replaces the list of the order now chosen,
     * whichever ends last. Answers whether it was shown.
     */
    fun showIfAsked(order: ToshiakiCatalogOrder, items: List<CatalogItem>, alongside: () -> Unit = {}): Boolean {
        if (askedOrder() != order) return false
        shownItems.value = items
        alongside()
        return true
    }
    val catalogReplyDeltasState = mutableStateOf<Map<String, Int>>(emptyMap())
    var catalogReplyDeltas by catalogReplyDeltasState
    val itemsExtraModeState = mutableStateOf<ToshiakiCatalogExtraMode?>(null)
    var itemsExtraMode by itemsExtraModeState
    val resolvedCatalogTitlesState = mutableStateOf<Map<String, String>>(emptyMap())
    var resolvedCatalogTitles by resolvedCatalogTitlesState
    val catalogItemStatesState = mutableStateOf<Map<String, ClassicCatalogItemState>>(emptyMap())
    var catalogItemStates by catalogItemStatesState
    val loadingState = mutableStateOf(true)
    var loading by loadingState
    val catalogContentReadyState = mutableStateOf(false)
    var catalogContentReady by catalogContentReadyState
    val showLoadingIndicatorState = mutableStateOf(true)
    var showLoadingIndicator by showLoadingIndicatorState
    val layoutSwitchLoadingState = mutableStateOf(false)
    var layoutSwitchLoading by layoutSwitchLoadingState
    val layoutSwitchGenerationState = mutableIntStateOf(0)
    var layoutSwitchGeneration by layoutSwitchGenerationState
    val lastUpdatedAtEpochMillisState = mutableStateOf<Long?>(null)
    var lastUpdatedAtEpochMillis by lastUpdatedAtEpochMillisState
    val lastSnapshotRevisionState = mutableLongStateOf(0L)
    var lastSnapshotRevision by lastSnapshotRevisionState
    val catalogHistoryGenerationState = mutableIntStateOf(0)
    var catalogHistoryGeneration by catalogHistoryGenerationState
    val catalogRefreshGenerationState = mutableIntStateOf(0)
    var catalogRefreshGeneration by catalogRefreshGenerationState
    val errorState = com.valoser.futacha.shared.ui.TimedShowState<String>()
    var error by errorState
    val preferenceState = mutableStateOf(preferenceInitial)
    var preference by preferenceState
    val preferenceLoadedState = mutableStateOf(false)
    var preferenceLoaded by preferenceLoadedState

    /**
     * Stores [next] as the board's settings. Refused (it throws, and the caller tells it) until the stored ones have been
     * read: before that [next] is a copy of the defaults with one change, and stored it wiped the person's other choices.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun storePreference(store: com.valoser.futacha.shared.classic.ClassicStore, next: ClassicCatalogPreference) {
        check(preferenceLoaded) { "カタログ設定を読み込めていないため、変更を保存しませんでした" }
        store.saveCatalogPreference(next)
    }

    /** Reading what the board opens with failed: the loader ends (unless a load runs), so a reload is possible. */
    fun openingFailed(loadRuns: Boolean) {
        if (loadRuns) return
        loading = false
        showLoadingIndicator = false
    }
    val catalogImagePhashesState = mutableStateOf<Map<String, String>>(emptyMap())
    var catalogImagePhashes by catalogImagePhashesState
    val catalogImageNgProgressState = mutableStateOf<Pair<Int, Int>?>(null)
}

/** The order a catalog list is in: a sort, and an extra order ("そ順"/"監視") or none for the board's own. */
internal data class ToshiakiCatalogOrder(
    val sort: com.valoser.futacha.shared.classic.ClassicCatalogSort,
    val extraMode: ToshiakiCatalogExtraMode?,
)
