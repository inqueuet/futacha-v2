package com.valoser.futacha.shared.ui.board.catalog

import com.valoser.futacha.shared.ui.board.persistListEdit

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import com.valoser.futacha.shared.model.CatalogDisplayStyle
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.state.AppStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.ui.board.stateStore
internal data class CatalogScreenMutationBindings(
    val persistCatalogMode: (CatalogMode) -> Unit,
    val addCatalogNgWordEntry: (String) -> Unit,
    val removeCatalogNgWordEntry: (String) -> Unit,
    val handleCatalogNgFilteringToggle: () -> Unit,
    val addGlobalWatchWordEntry: (String) -> Unit,
    val removeGlobalWatchWordEntry: (String) -> Unit,
    val addBoardWatchWordEntry: (String) -> Unit,
    val removeBoardWatchWordEntry: (String) -> Unit,
    val clearBoardWatchWordsOverride: () -> Unit,
    val updateCatalogDisplayStyle: (CatalogDisplayStyle) -> Unit,
    val updateCatalogGridColumns: (Int) -> Unit,
    val scrollCatalogToTop: () -> Unit
)

internal fun buildCatalogScreenMutationBindings(
    coroutineScope: CoroutineScope,
    stateStore: AppStateStore?,
    currentBoardId: () -> String?,
    currentBoardSettingKeys: () -> com.valoser.futacha.shared.state.BoardSettingKeys?,
    setCatalogMode: (CatalogMode) -> Unit,
    currentCatalogNgWords: () -> List<String>,
    currentGlobalWatchWords: () -> List<String>,
    currentBoardWatchWords: () -> List<String>,
    currentCatalogNgFilteringEnabled: () -> Boolean,
    setCatalogNgFilteringEnabled: (Boolean) -> Unit,
    onFallbackCatalogNgWordsChanged: (List<String>) -> Unit,
    onFallbackWatchWordsChanged: (List<String>) -> Unit,
    showSnackbar: suspend (String) -> Unit,
    setLocalCatalogDisplayStyle: (CatalogDisplayStyle) -> Unit,
    setLocalCatalogGridColumns: (Int) -> Unit,
    currentCatalogDisplayStyle: () -> CatalogDisplayStyle,
    catalogGridState: LazyGridState,
    catalogListState: LazyListState,
    onCatalogModeWriteStarted: () -> Unit = {},
    onCatalogModeWriteFinished: () -> Unit = {}
): CatalogScreenMutationBindings {
    val persistenceBindings = buildCatalogPersistenceBindings(
        coroutineScope = coroutineScope,
        stateStore = stateStore,
        currentBoardSettingKeys = currentBoardSettingKeys,
        onFallbackCatalogNgWordsChanged = onFallbackCatalogNgWordsChanged,
        onFallbackWatchWordsChanged = onFallbackWatchWordsChanged
    )
    fun showMutationMessage(message: String) {
        coroutineScope.launch { showSnackbar(message) }
    }
    return CatalogScreenMutationBindings(
        persistCatalogMode = { mode ->
            setCatalogMode(mode)
            // Written under the board's shared key (D-B1).
            val keys = currentBoardSettingKeys()
            if (currentBoardId() != null && keys != null && stateStore != null) {
                onCatalogModeWriteStarted()
                coroutineScope.launch {
                    try {
                        stateStore.setCatalogMode(keys, mode)
                    } finally {
                        onCatalogModeWriteFinished()
                    }
                }
            }
        },
        addCatalogNgWordEntry = { value ->
            val mutation = addCatalogNgWord(currentCatalogNgWords(), value)
            if (mutation.shouldPersist) {
                persistenceBindings.persistCatalogNgWords.persistListEdit(mutation.updatedWords) { latest ->
                    addCatalogNgWord(latest, value).updatedWords
                }
            }
            showMutationMessage(mutation.message)
        },
        removeCatalogNgWordEntry = { entry ->
            val mutation = removeCatalogNgWord(currentCatalogNgWords(), entry)
            if (mutation.shouldPersist) {
                persistenceBindings.persistCatalogNgWords.persistListEdit(mutation.updatedWords) { latest ->
                    removeCatalogNgWord(latest, entry).updatedWords
                }
            }
            showMutationMessage(mutation.message)
        },
        handleCatalogNgFilteringToggle = {
            val toggleState = toggleCatalogNgFiltering(currentCatalogNgFilteringEnabled())
            setCatalogNgFilteringEnabled(toggleState.isEnabled)
            showMutationMessage(toggleState.message)
        },
        addGlobalWatchWordEntry = { value ->
            val mutation = addWatchWord(currentGlobalWatchWords(), value)
            if (mutation.shouldPersist) {
                persistenceBindings.persistGlobalWatchWords.persistListEdit(mutation.updatedWords) { latest ->
                    addWatchWord(latest, value).updatedWords
                }
            }
            showMutationMessage(mutation.message)
        },
        removeGlobalWatchWordEntry = { entry ->
            val mutation = removeWatchWord(currentGlobalWatchWords(), entry)
            if (mutation.shouldPersist) {
                persistenceBindings.persistGlobalWatchWords.persistListEdit(mutation.updatedWords) { latest ->
                    removeWatchWord(latest, entry).updatedWords
                }
            }
            showMutationMessage(mutation.message)
        },
        addBoardWatchWordEntry = { value ->
            val mutation = addWatchWord(currentBoardWatchWords(), value)
            if (mutation.shouldPersist) {
                persistenceBindings.persistBoardWatchWords.persistListEdit(mutation.updatedWords) { latest ->
                    addWatchWord(latest, value).updatedWords
                }
            }
            showMutationMessage(mutation.message)
        },
        removeBoardWatchWordEntry = { entry ->
            val mutation = removeWatchWord(currentBoardWatchWords(), entry)
            if (mutation.shouldPersist) {
                persistenceBindings.persistBoardWatchWords.persistListEdit(mutation.updatedWords) { latest ->
                    removeWatchWord(latest, entry).updatedWords
                }
            }
            showMutationMessage(mutation.message)
        },
        clearBoardWatchWordsOverride = {
            persistenceBindings.clearBoardWatchWordsOverride()
            showMutationMessage("この板の監視ワードを共通設定に戻しました")
        },
        updateCatalogDisplayStyle = { style ->
            if (stateStore != null) {
                coroutineScope.launch {
                    stateStore.setCatalogDisplayStyle(style)
                }
            } else {
                setLocalCatalogDisplayStyle(style)
            }
        },
        updateCatalogGridColumns = { columns ->
            val clamped = columns.coerceIn(MIN_CATALOG_GRID_COLUMNS, MAX_CATALOG_GRID_COLUMNS)
            if (stateStore != null) {
                coroutineScope.launch {
                    stateStore.setCatalogGridColumns(clamped)
                }
            } else {
                setLocalCatalogGridColumns(clamped)
            }
        },
        scrollCatalogToTop = {
            coroutineScope.launch {
                when (currentCatalogDisplayStyle()) {
                    CatalogDisplayStyle.Grid -> {
                        if (catalogGridState.layoutInfo.totalItemsCount > 0) {
                            catalogGridState.animateScrollToItem(0)
                        }
                    }
                    CatalogDisplayStyle.List -> {
                        if (catalogListState.layoutInfo.totalItemsCount > 0) {
                            catalogListState.animateScrollToItem(0)
                        }
                    }
                }
            }
        }
    )
}
