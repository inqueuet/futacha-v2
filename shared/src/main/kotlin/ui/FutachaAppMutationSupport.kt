package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.model.AppIconVariant
import com.valoser.futacha.shared.model.CatalogNavEntryConfig
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.ThemeMode
import com.valoser.futacha.shared.model.ThemePalette
import com.valoser.futacha.shared.model.ThreadBodyTextSize
import com.valoser.futacha.shared.model.ThreadDisplayMode
import com.valoser.futacha.shared.model.ThreadGalleryTapAction
import com.valoser.futacha.shared.model.ThreadGalleryThumbnailMode
import com.valoser.futacha.shared.model.ThreadMenuEntryConfig
import com.valoser.futacha.shared.model.ThreadPostImageSize
import com.valoser.futacha.shared.ui.board.ALPHA_AI_COMMAND_ENABLED
import com.valoser.futacha.shared.ui.board.ALPHA_AI_POST_FILTER_ENABLED
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.SaveDirectorySelection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

internal data class FutachaPreferenceMutationInputs(
    val setUpdateCheckEnabled: suspend (Boolean) -> Unit = {},
    val setBackgroundRefreshEnabled: suspend (Boolean) -> Unit,
    val setWatchAlertEnabled: suspend (Boolean) -> Unit = {},
    val setLightweightModeEnabled: suspend (Boolean) -> Unit,
    val setThreadSummaryModeEnabled: suspend (Boolean) -> Unit = {},
    val setAiPostFilterEnabled: suspend (Boolean) -> Unit = {},
    val setAiCommandEnabled: suspend (Boolean) -> Unit = {},
    val setAppLockPassword: suspend (String) -> Boolean = { true },
    val clearAppLockPassword: suspend () -> Boolean = { true },
    val setManualSaveDirectory: suspend (String) -> Unit,
    val setAttachmentPickerPreference: suspend (AttachmentPickerPreference) -> Unit,
    val setSaveDirectorySelection: suspend (SaveDirectorySelection) -> Unit,
    val setThreadGalleryTapAction: suspend (ThreadGalleryTapAction) -> Unit = {},
    val setThreadGalleryThumbnailMode: suspend (ThreadGalleryThumbnailMode) -> Unit = {},
    val setThemeMode: suspend (ThemeMode) -> Unit = {},
    val setThemePalette: suspend (ThemePalette) -> Unit = {},
    val setAppIconVariant: suspend (AppIconVariant) -> Unit = {},
    val setThreadDisplayMode: suspend (ThreadDisplayMode) -> Unit = {},
    val setThreadBodyTextSize: suspend (ThreadBodyTextSize) -> Unit = {},
    val setThreadPostImageSize: suspend (ThreadPostImageSize) -> Unit = {},
    val setCompactThreadHeaderEnabled: suspend (Boolean) -> Unit = {},
    val setCatalogFetchRows: suspend (Int) -> Unit = {},
    val setManualSaveLocation: suspend (SaveLocation) -> Unit,
    val setPreferredFileManager: suspend (String?, String?) -> Unit,
    val setThreadMenuEntries: suspend (List<ThreadMenuEntryConfig>) -> Unit,
    val setCatalogNavEntries: suspend (List<CatalogNavEntryConfig>) -> Unit
)

internal data class FutachaPreferenceMutationCallbacks(
    val onUpdateCheckChanged: (Boolean) -> Unit,
    val onBackgroundRefreshChanged: (Boolean) -> Unit,
    val onWatchAlertChanged: (Boolean) -> Unit,
    val onLightweightModeChanged: (Boolean) -> Unit,
    val onThreadSummaryModeChanged: (Boolean) -> Unit,
    val onAiPostFilterChanged: (Boolean) -> Unit,
    val onAiCommandChanged: (Boolean) -> Unit,
    /** True when the password was saved; the lock screen says so when it was not. */
    val onAppLockPasswordChanged: suspend (String) -> Boolean,
    val onAppLockCleared: suspend () -> Boolean,
    val onManualSaveDirectoryChanged: (String) -> Unit,
    val onAttachmentPickerPreferenceChanged: (AttachmentPickerPreference) -> Unit,
    val onSaveDirectorySelectionChanged: (SaveDirectorySelection) -> Unit,
    val onThreadGalleryTapActionChanged: (ThreadGalleryTapAction) -> Unit,
    val onThreadGalleryThumbnailModeChanged: (ThreadGalleryThumbnailMode) -> Unit,
    val onThemeModeChanged: (ThemeMode) -> Unit,
    val onThemePaletteChanged: (ThemePalette) -> Unit,
    val onAppIconVariantChanged: (AppIconVariant) -> Unit,
    val onThreadDisplayModeChanged: (ThreadDisplayMode) -> Unit,
    val onThreadBodyTextSizeChanged: (ThreadBodyTextSize) -> Unit,
    val onThreadPostImageSizeChanged: (ThreadPostImageSize) -> Unit,
    val onCompactThreadHeaderChanged: (Boolean) -> Unit,
    val onCatalogFetchRowsChanged: (Int) -> Unit,
    val onManualSaveLocationChanged: (SaveLocation) -> Unit,
    val onFileManagerSelected: (packageName: String, label: String) -> Unit,
    val onClearPreferredFileManager: () -> Unit,
    val onThreadMenuEntriesChanged: (List<ThreadMenuEntryConfig>) -> Unit,
    val onCatalogNavEntriesChanged: (List<CatalogNavEntryConfig>) -> Unit
)

internal fun launchFutachaCallbackMutation(
    coroutineScope: CoroutineScope,
    start: CoroutineStart = CoroutineStart.DEFAULT,
    block: suspend () -> Unit
) {
    coroutineScope.launch(start = start) { block() }
}

internal fun buildFutachaPreferenceMutationCallbacks(
    coroutineScope: CoroutineScope,
    inputs: FutachaPreferenceMutationInputs
): FutachaPreferenceMutationCallbacks {
    return FutachaPreferenceMutationCallbacks(
        onUpdateCheckChanged = { enabled ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setUpdateCheckEnabled(enabled)
            }
        },
        onBackgroundRefreshChanged = { enabled ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setBackgroundRefreshEnabled(enabled)
            }
        },
        onWatchAlertChanged = { enabled ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setWatchAlertEnabled(enabled)
            }
        },
        onLightweightModeChanged = { enabled ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setLightweightModeEnabled(enabled)
            }
        },
        onThreadSummaryModeChanged = { enabled ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setThreadSummaryModeEnabled(enabled)
            }
        },
        onAiPostFilterChanged = { enabled ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setAiPostFilterEnabled(enabled && ALPHA_AI_POST_FILTER_ENABLED)
            }
        },
        onAiCommandChanged = { enabled ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setAiCommandEnabled(enabled && ALPHA_AI_COMMAND_ENABLED)
            }
        },
        onAppLockPasswordChanged = { password ->
            awaitFutachaBoardSave(coroutineScope) { inputs.setAppLockPassword(password) }
        },
        onAppLockCleared = {
            awaitFutachaBoardSave(coroutineScope) { inputs.clearAppLockPassword() }
        },
        onManualSaveDirectoryChanged = { directory ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setManualSaveDirectory(directory)
            }
        },
        onAttachmentPickerPreferenceChanged = { preference ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setAttachmentPickerPreference(preference)
            }
        },
        onSaveDirectorySelectionChanged = { selection ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setSaveDirectorySelection(selection)
            }
        },
        onThreadGalleryTapActionChanged = { action ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setThreadGalleryTapAction(action)
            }
        },
        onThreadGalleryThumbnailModeChanged = { mode ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setThreadGalleryThumbnailMode(mode)
            }
        },
        onThemeModeChanged = { mode ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setThemeMode(mode)
            }
        },
        onThemePaletteChanged = { palette ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setThemePalette(palette)
            }
        },
        onAppIconVariantChanged = { variant ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setAppIconVariant(variant)
            }
        },
        onThreadDisplayModeChanged = { mode ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setThreadDisplayMode(mode)
            }
        },
        onThreadBodyTextSizeChanged = { size ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setThreadBodyTextSize(size)
            }
        },
        onThreadPostImageSizeChanged = { size ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setThreadPostImageSize(size)
            }
        },
        onCompactThreadHeaderChanged = { enabled ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setCompactThreadHeaderEnabled(enabled)
            }
        },
        onCatalogFetchRowsChanged = { rows ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setCatalogFetchRows(rows)
            }
        },
        onManualSaveLocationChanged = { location ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setManualSaveLocation(location)
            }
        },
        onFileManagerSelected = { packageName, label ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setPreferredFileManager(packageName, label)
            }
        },
        onClearPreferredFileManager = {
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setPreferredFileManager(null, null)
            }
        },
        onThreadMenuEntriesChanged = { entries ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setThreadMenuEntries(entries)
            }
        },
        onCatalogNavEntriesChanged = { entries ->
            launchFutachaCallbackMutation(coroutineScope) {
                inputs.setCatalogNavEntries(entries)
            }
        }
    )
}

