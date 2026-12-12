package com.valoser.futacha.shared.ui.board.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.SaveDirectorySelection
import com.valoser.futacha.shared.ui.board.buildSaveDestinationHintValue
import com.valoser.futacha.shared.ui.board.buildSaveDestinationModeLabelValue
import com.valoser.futacha.shared.ui.board.resolveDefaultAndroidSaveWarningText
import com.valoser.futacha.shared.ui.board.resolveFallbackManualSavePathValue
internal data class GlobalSettingsDerivedState(
    val behaviorText: GlobalSettingsBehaviorText,
    val saveText: GlobalSettingsSaveText,
    val resolvedManualPath: String,
    val saveDestinationModeLabel: String,
    val saveDestinationHint: String,
    val defaultAndroidSaveWarningText: String?,
    val settingsEntries: List<GlobalSettingsEntry>,
    val preferredFileManagerState: PreferredFileManagerSummaryState,
    val saveDirectoryPickerState: SaveDirectoryPickerState,
    val storageSummaryState: GlobalSettingsStorageSummaryState
)

@Composable
internal fun rememberGlobalSettingsDerivedState(
    manualSaveDirectory: String,
    manualSaveLocation: SaveLocation?,
    resolvedManualSaveDirectory: String?,
    saveDirectorySelection: SaveDirectorySelection,
    hasCookieManager: Boolean,
    preferredFileManagerLabel: String?,
    hasPickerLauncher: Boolean,
    historyCount: Int,
    autoSavedCount: Int?,
    autoSavedSize: Long?,
    historyJsonByteSize: Long?,
    showHistoryDiagnostics: Boolean
): GlobalSettingsDerivedState {
    val behaviorText = remember {
        resolveGlobalSettingsBehaviorText()
    }
    val saveText = remember {
        resolveGlobalSettingsSaveText()
    }
    val resolvedManualPath = remember(manualSaveDirectory, resolvedManualSaveDirectory) {
        resolvedManualSaveDirectory ?: resolveFallbackManualSavePathValue(manualSaveDirectory)
    }
    val saveDestinationModeLabel = remember(saveDirectorySelection) {
        buildSaveDestinationModeLabelValue(saveDirectorySelection)
    }
    val saveDestinationHint = remember(saveDirectorySelection) {
        buildSaveDestinationHintValue(saveDirectorySelection)
    }
    val defaultAndroidSaveWarningText = remember(
        manualSaveDirectory,
        manualSaveLocation,
        saveDirectorySelection
    ) {
        resolveDefaultAndroidSaveWarningText(
            manualSaveDirectory = manualSaveDirectory,
            manualSaveLocation = manualSaveLocation,
            saveDirectorySelection = saveDirectorySelection
        )
    }
    val settingsEntries = remember(hasCookieManager) {
        buildList {
            if (shouldShowCookieSettingsEntry(hasCookieManager)) {
                add(cookieSettingsEntry)
            }
            addAll(globalSettingsEntries)
        }
    }
    val preferredFileManagerState = remember(preferredFileManagerLabel) {
        resolvePreferredFileManagerSummaryState(preferredFileManagerLabel)
    }
    val saveDirectoryPickerState = remember(hasPickerLauncher) {
        resolveSaveDirectoryPickerState(
            hasPickerLauncher = hasPickerLauncher
        )
    }
    val storageSummaryState = remember(
        historyCount,
        autoSavedCount,
        autoSavedSize,
        historyJsonByteSize,
        showHistoryDiagnostics
    ) {
        resolveGlobalSettingsStorageSummaryState(
            historyCount = historyCount,
            autoSavedCount = autoSavedCount,
            autoSavedSize = autoSavedSize,
            historyJsonByteSize = historyJsonByteSize,
            showHistoryDiagnostics = showHistoryDiagnostics
        )
    }
    return GlobalSettingsDerivedState(
        behaviorText = behaviorText,
        saveText = saveText,
        resolvedManualPath = resolvedManualPath,
        saveDestinationModeLabel = saveDestinationModeLabel,
        saveDestinationHint = saveDestinationHint,
        defaultAndroidSaveWarningText = defaultAndroidSaveWarningText,
        settingsEntries = settingsEntries,
        preferredFileManagerState = preferredFileManagerState,
        saveDirectoryPickerState = saveDirectoryPickerState,
        storageSummaryState = storageSummaryState
    )
}
