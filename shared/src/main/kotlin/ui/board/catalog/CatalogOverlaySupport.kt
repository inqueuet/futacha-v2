package com.valoser.futacha.shared.ui.board.catalog

internal data class CatalogOverlayState(
    val showModeDialog: Boolean = false,
    val showDisplayStyleDialog: Boolean = false,
    val showCreateThreadDialog: Boolean = false,
    val showSettingsMenu: Boolean = false,
    val showPastThreadSearchNoticeDialog: Boolean = false,
    val showPastThreadSearchDialog: Boolean = false,
    val isGlobalSettingsVisible: Boolean = false,
    val isCookieRecoveryGuideVisible: Boolean = false,
    val isCookieManagementVisible: Boolean = false,
    val isNgManagementVisible: Boolean = false,
    val isWatchWordsVisible: Boolean = false,
    val isPastSearchSheetVisible: Boolean = false
) {
    companion object {
        /**
         * Which of the catalog's dialogs is open, kept across the process ending: the text of a new thread, saved, came
         * back without its dialog. The past-search results are read again, so their sheet comes back as its question.
         */
        val Saver: com.valoser.futacha.shared.util.BoundedSaver<CatalogOverlayState> = com.valoser.futacha.shared.util.boundedListSaver(
            save = { state ->
                listOf(
                    state.showModeDialog, state.showDisplayStyleDialog, state.showCreateThreadDialog, state.showSettingsMenu,
                    state.showPastThreadSearchNoticeDialog, state.showPastThreadSearchDialog || state.isPastSearchSheetVisible,
                    state.isGlobalSettingsVisible, state.isCookieRecoveryGuideVisible, state.isCookieManagementVisible,
                    state.isNgManagementVisible, state.isWatchWordsVisible,
                )
            },
            restore = { saved ->
                fun open(at: Int) = saved.getOrNull(at) as? Boolean ?: false
                CatalogOverlayState(
                    showModeDialog = open(0), showDisplayStyleDialog = open(1), showCreateThreadDialog = open(2),
                    showSettingsMenu = open(3), showPastThreadSearchNoticeDialog = open(4), showPastThreadSearchDialog = open(5),
                    isGlobalSettingsVisible = open(6), isCookieRecoveryGuideVisible = open(7), isCookieManagementVisible = open(8),
                    isNgManagementVisible = open(9), isWatchWordsVisible = open(10),
                )
            },
        )
    }
}

private fun CatalogOverlayState.withModeDialogVisible(isVisible: Boolean): CatalogOverlayState {
    return copy(showModeDialog = isVisible)
}

private fun CatalogOverlayState.withDisplayStyleDialogVisible(isVisible: Boolean): CatalogOverlayState {
    return copy(showDisplayStyleDialog = isVisible)
}

private fun CatalogOverlayState.withCreateThreadDialogVisible(isVisible: Boolean): CatalogOverlayState {
    return copy(showCreateThreadDialog = isVisible)
}

private fun CatalogOverlayState.withSettingsMenuVisible(isVisible: Boolean): CatalogOverlayState {
    return copy(showSettingsMenu = isVisible)
}

private fun CatalogOverlayState.withPastThreadSearchDialogVisible(isVisible: Boolean): CatalogOverlayState {
    return copy(showPastThreadSearchDialog = isVisible)
}

private fun CatalogOverlayState.withPastThreadSearchNoticeDialogVisible(isVisible: Boolean): CatalogOverlayState {
    return copy(showPastThreadSearchNoticeDialog = isVisible)
}

private fun CatalogOverlayState.withGlobalSettingsVisible(isVisible: Boolean): CatalogOverlayState {
    return if (isVisible) {
        copy(
            isGlobalSettingsVisible = true,
            isCookieRecoveryGuideVisible = false,
            isCookieManagementVisible = false
        )
    } else {
        copy(isGlobalSettingsVisible = false)
    }
}

private fun CatalogOverlayState.withCookieRecoveryGuideVisible(isVisible: Boolean): CatalogOverlayState {
    return if (isVisible) {
        copy(
            isGlobalSettingsVisible = false,
            isCookieRecoveryGuideVisible = true,
            isCookieManagementVisible = false
        )
    } else {
        copy(isCookieRecoveryGuideVisible = false)
    }
}

private fun CatalogOverlayState.withCookieManagementVisible(isVisible: Boolean): CatalogOverlayState {
    return if (isVisible) {
        copy(
            isGlobalSettingsVisible = false,
            isCookieRecoveryGuideVisible = false,
            isCookieManagementVisible = true
        )
    } else {
        copy(isCookieManagementVisible = false)
    }
}

private fun CatalogOverlayState.withNgManagementVisible(isVisible: Boolean): CatalogOverlayState {
    return copy(isNgManagementVisible = isVisible)
}

private fun CatalogOverlayState.withWatchWordsVisible(isVisible: Boolean): CatalogOverlayState {
    return copy(isWatchWordsVisible = isVisible)
}

private fun CatalogOverlayState.withPastSearchSheetVisible(isVisible: Boolean): CatalogOverlayState {
    return copy(isPastSearchSheetVisible = isVisible)
}

internal fun setCatalogModeDialogVisible(
    state: CatalogOverlayState,
    isVisible: Boolean
): CatalogOverlayState = state.withModeDialogVisible(isVisible)

internal fun setCatalogDisplayStyleDialogVisible(
    state: CatalogOverlayState,
    isVisible: Boolean
): CatalogOverlayState = state.withDisplayStyleDialogVisible(isVisible)

internal fun setCatalogCreateThreadDialogVisible(
    state: CatalogOverlayState,
    isVisible: Boolean
): CatalogOverlayState = state.withCreateThreadDialogVisible(isVisible)

internal fun setCatalogSettingsMenuVisible(
    state: CatalogOverlayState,
    isVisible: Boolean
): CatalogOverlayState = state.withSettingsMenuVisible(isVisible)

internal fun setCatalogPastThreadSearchDialogVisible(
    state: CatalogOverlayState,
    isVisible: Boolean
): CatalogOverlayState = state.withPastThreadSearchDialogVisible(isVisible)

internal fun setCatalogPastThreadSearchNoticeDialogVisible(
    state: CatalogOverlayState,
    isVisible: Boolean
): CatalogOverlayState = state.withPastThreadSearchNoticeDialogVisible(isVisible)

internal fun setCatalogGlobalSettingsVisible(
    state: CatalogOverlayState,
    isVisible: Boolean
): CatalogOverlayState = state.withGlobalSettingsVisible(isVisible)

internal fun setCatalogCookieRecoveryGuideVisible(
    state: CatalogOverlayState,
    isVisible: Boolean
): CatalogOverlayState = state.withCookieRecoveryGuideVisible(isVisible)

internal fun setCatalogCookieManagementVisible(
    state: CatalogOverlayState,
    isVisible: Boolean
): CatalogOverlayState = state.withCookieManagementVisible(isVisible)

internal fun setCatalogNgManagementVisible(
    state: CatalogOverlayState,
    isVisible: Boolean
): CatalogOverlayState = state.withNgManagementVisible(isVisible)

internal fun setCatalogWatchWordsVisible(
    state: CatalogOverlayState,
    isVisible: Boolean
): CatalogOverlayState = state.withWatchWordsVisible(isVisible)

internal fun setCatalogPastSearchSheetVisible(
    state: CatalogOverlayState,
    isVisible: Boolean
): CatalogOverlayState = state.withPastSearchSheetVisible(isVisible)

internal fun resetCatalogPastSearchOverlayState(state: CatalogOverlayState): CatalogOverlayState {
    return state
        .withPastThreadSearchNoticeDialogVisible(false)
        .withPastThreadSearchDialogVisible(false)
        .withPastSearchSheetVisible(false)
}
