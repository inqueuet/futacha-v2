package com.valoser.futacha.shared.ui.board.catalog

import com.valoser.futacha.shared.state.boardSetting
import com.valoser.futacha.shared.state.boardSettingKeys
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.network.ArchiveSearchScope
internal data class CatalogPastSearchResetState(
    val runtimeState: CatalogPastSearchRuntimeState,
    val overlayState: CatalogOverlayState
)

internal fun resolveCatalogModeSyncValue(
    boardId: String?,
    persistedCatalogModes: Map<String, CatalogMode>,
    boardUrl: String? = null
): CatalogMode? {
    val normalizedBoardId = boardId?.trim().orEmpty()
    if (normalizedBoardId.isBlank()) return null
    // Under the board's shared key, else the board id earlier versions used (D-B1).
    return boardSettingKeys(normalizedBoardId, boardUrl)?.let(persistedCatalogModes::boardSetting)
}

internal fun resolveCatalogPastSearchResetState(
    scope: ArchiveSearchScope?,
    overlayState: CatalogOverlayState
): CatalogPastSearchResetState {
    return CatalogPastSearchResetState(
        runtimeState = resetCatalogPastSearchRuntimeState(scope),
        overlayState = resetCatalogPastSearchOverlayState(overlayState)
    )
}

internal fun resolveCatalogDebouncedSearchQuery(query: String): String {
    return query.trim()
}

internal fun resolveCatalogSearchDebounceMillis(query: String): Long {
    return if (query.isEmpty()) 0L else 200L
}

