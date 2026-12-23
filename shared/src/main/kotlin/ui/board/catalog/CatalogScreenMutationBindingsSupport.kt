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
                        if (!stateStore.setCatalogMode(keys, mode)) showMutationMessage(com.valoser.futacha.shared.state.SETTING_NOT_SAVED_NOTICE)
                    } finally {
                        onCatalogModeWriteFinished()
                    }
                }
            }
        },
        addCatalogNgWordEntry = { value ->
            val mutation = addCatalogNgWord(currentCatalogNgWords(), value)
            // Told after the write, as it went: it said 「追加しました」 before, also when the write was refused or failed.
            if (mutation.shouldPersist) {
                persistenceBindings.persistCatalogNgWords.persistListEdit(mutation.updatedWords, edit = { latest ->
                    addCatalogNgWord(latest, value).updatedWords
                }) { outcome -> showMutationMessage(outcome.message(mutation.message)) }
            } else {
                showMutationMessage(mutation.message)
            }
        },
        removeCatalogNgWordEntry = { entry ->
            val mutation = removeCatalogNgWord(currentCatalogNgWords(), entry)
            // Told after the write, as it went: it said 「追加しました」 before, also when the write was refused or failed.
            if (mutation.shouldPersist) {
                persistenceBindings.persistCatalogNgWords.persistListEdit(mutation.updatedWords, edit = { latest ->
                    removeCatalogNgWord(latest, entry).updatedWords
                }) { outcome -> showMutationMessage(outcome.message(mutation.message)) }
            } else {
                showMutationMessage(mutation.message)
            }
        },
        handleCatalogNgFilteringToggle = {
            val toggleState = toggleCatalogNgFiltering(currentCatalogNgFilteringEnabled())
            setCatalogNgFilteringEnabled(toggleState.isEnabled)
            showMutationMessage(toggleState.message)
        },
        addGlobalWatchWordEntry = { value ->
            val mutation = addWatchWord(currentGlobalWatchWords(), value)
            // Told after the write, as it went: it said 「追加しました」 before, also when the write was refused or failed.
            if (mutation.shouldPersist) {
                persistenceBindings.persistGlobalWatchWords.persistListEdit(mutation.updatedWords, edit = { latest ->
                    addWatchWord(latest, value).updatedWords
                }) { outcome -> showMutationMessage(outcome.message(mutation.message)) }
            } else {
                showMutationMessage(mutation.message)
            }
        },
        removeGlobalWatchWordEntry = { entry ->
            val mutation = removeWatchWord(currentGlobalWatchWords(), entry)
            // Told after the write, as it went: it said 「追加しました」 before, also when the write was refused or failed.
            if (mutation.shouldPersist) {
                persistenceBindings.persistGlobalWatchWords.persistListEdit(mutation.updatedWords, edit = { latest ->
                    removeWatchWord(latest, entry).updatedWords
                }) { outcome -> showMutationMessage(outcome.message(mutation.message)) }
            } else {
                showMutationMessage(mutation.message)
            }
        },
        addBoardWatchWordEntry = { value ->
            val mutation = addWatchWord(currentBoardWatchWords(), value)
            // Told after the write, as it went: it said 「追加しました」 before, also when the write was refused or failed.
            if (mutation.shouldPersist) {
                persistenceBindings.persistBoardWatchWords.persistListEdit(mutation.updatedWords, edit = { latest ->
                    addWatchWord(latest, value).updatedWords
                }) { outcome -> showMutationMessage(outcome.message(mutation.message)) }
            } else {
                showMutationMessage(mutation.message)
            }
        },
        removeBoardWatchWordEntry = { entry ->
            val mutation = removeWatchWord(currentBoardWatchWords(), entry)
            // Told after the write, as it went: it said 「追加しました」 before, also when the write was refused or failed.
            if (mutation.shouldPersist) {
                persistenceBindings.persistBoardWatchWords.persistListEdit(mutation.updatedWords, edit = { latest ->
                    removeWatchWord(latest, entry).updatedWords
                }) { outcome -> showMutationMessage(outcome.message(mutation.message)) }
            } else {
                showMutationMessage(mutation.message)
            }
        },
        clearBoardWatchWordsOverride = {
            persistenceBindings.clearBoardWatchWordsOverride { outcome ->
                showMutationMessage(outcome.message("この板の監視ワードを共通設定に戻しました"))
            }
        },
        updateCatalogDisplayStyle = { style ->
            if (stateStore != null) {
                coroutineScope.launch {
                    if (!stateStore.setCatalogDisplayStyle(style)) showMutationMessage(com.valoser.futacha.shared.state.SETTING_NOT_SAVED_NOTICE)
                }
            } else {
                setLocalCatalogDisplayStyle(style)
            }
        },
        updateCatalogGridColumns = { columns ->
            val clamped = columns.coerceIn(MIN_CATALOG_GRID_COLUMNS, MAX_CATALOG_GRID_COLUMNS)
            if (stateStore != null) {
                coroutineScope.launch {
                    if (!stateStore.setCatalogGridColumns(clamped)) showMutationMessage(com.valoser.futacha.shared.state.SETTING_NOT_SAVED_NOTICE)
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
