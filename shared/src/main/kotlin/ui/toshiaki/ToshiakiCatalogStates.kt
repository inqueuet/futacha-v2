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
    val itemsState = mutableStateOf<List<CatalogItem>>(emptyList())
    var items by itemsState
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
    val catalogImagePhashesState = mutableStateOf<Map<String, String>>(emptyMap())
    var catalogImagePhashes by catalogImagePhashesState
    val catalogImageNgProgressState = mutableStateOf<Pair<Int, Int>?>(null)
}
