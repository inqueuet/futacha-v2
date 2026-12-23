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
import kotlinx.coroutines.launch

internal data class FutachaPreferenceMutationInputs(
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setUpdateCheckEnabled: suspend (Boolean) -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setBackgroundRefreshEnabled: suspend (Boolean) -> Boolean,
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setWatchAlertEnabled: suspend (Boolean) -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setLightweightModeEnabled: suspend (Boolean) -> Boolean,
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setThreadSummaryModeEnabled: suspend (Boolean) -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setAiPostFilterEnabled: suspend (Boolean) -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setAiCommandEnabled: suspend (Boolean) -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setAppLockPassword: suspend (String) -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val clearAppLockPassword: suspend () -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setManualSaveDirectory: suspend (String) -> Boolean,
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setAttachmentPickerPreference: suspend (AttachmentPickerPreference) -> Boolean,
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setSaveDirectorySelection: suspend (SaveDirectorySelection) -> Boolean,
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setThreadGalleryTapAction: suspend (ThreadGalleryTapAction) -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setThreadGalleryThumbnailMode: suspend (ThreadGalleryThumbnailMode) -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setThemeMode: suspend (ThemeMode) -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setThemePalette: suspend (ThemePalette) -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setAppIconVariant: suspend (AppIconVariant) -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setThreadDisplayMode: suspend (ThreadDisplayMode) -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setThreadBodyTextSize: suspend (ThreadBodyTextSize) -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setThreadPostImageSize: suspend (ThreadPostImageSize) -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setCompactThreadHeaderEnabled: suspend (Boolean) -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setCatalogFetchRows: suspend (Int) -> Boolean = { true },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setManualSaveLocation: suspend (SaveLocation) -> Boolean,
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setPreferredFileManager: suspend (String?, String?) -> Boolean,
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setThreadMenuEntries: suspend (List<ThreadMenuEntryConfig>) -> Boolean,
    @com.valoser.futacha.shared.util.OutlivesTheScreen val setCatalogNavEntries: suspend (List<CatalogNavEntryConfig>) -> Boolean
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
    /** The same for the folder picked for a save, which waits for the answer. */
    val onSaveFolderPicked: suspend (SaveLocation) -> Boolean,
    val onFileManagerSelected: (packageName: String, label: String) -> Unit,
    val onClearPreferredFileManager: () -> Unit,
    val onThreadMenuEntriesChanged: com.valoser.futacha.shared.ui.board.MenuEntriesWrite<ThreadMenuEntryConfig>,
    val onCatalogNavEntriesChanged: com.valoser.futacha.shared.ui.board.MenuEntriesWrite<CatalogNavEntryConfig>
)

/**
 * Runs a change of a setting on lasting work: leaving the screen or the mode does not stop it before it is stored. A
 * change that was not stored (answered false, or failed) is told through [onNotSaved].
 */
internal fun launchFutachaSettingSave(
    coroutineScope: com.valoser.futacha.shared.ui.LastingWork,
    onNotSaved: () -> Unit,
    @com.valoser.futacha.shared.util.OutlivesTheScreen save: suspend () -> Boolean
) {
    val _ = coroutineScope.launch {
        val saved = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { save() }
            .onFailure { failure -> com.valoser.futacha.shared.util.Logger.e("FutachaAppMutation", "A setting was not stored", failure) }
            .getOrDefault(false)
        if (!saved) onNotSaved()
    }
}

/**
 * A menu list's write on lasting work, answered once: whether the store took it. A write that fails, throws or is
 * cancelled (also before it started) answers "not taken", so the settings show the stored list again.
 */
internal fun <T> menuEntriesWrite(
    work: com.valoser.futacha.shared.ui.LastingWork,
    @com.valoser.futacha.shared.util.OutlivesTheScreen store: suspend (List<T>) -> Boolean
): com.valoser.futacha.shared.ui.board.MenuEntriesWrite<T> =
    com.valoser.futacha.shared.ui.board.MenuEntriesWrite { entries, written ->
        val told = java.util.concurrent.atomic.AtomicBoolean(false)
        fun tell(taken: Boolean) {
            if (told.compareAndSet(false, true)) written(taken)
        }
        val _ = work.launchAlwaysCleaning(cleanUp = { tell(false) }) {
            tell(
                com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { store(entries) }
                    .onFailure { failure -> com.valoser.futacha.shared.util.Logger.w("FutachaAppMutation", "A menu list was not written: ${failure.message}") }
                    .getOrDefault(false)
            )
        }
    }

internal fun buildFutachaPreferenceMutationCallbacks(
    coroutineScope: com.valoser.futacha.shared.ui.LastingWork,
    inputs: FutachaPreferenceMutationInputs,
    onNotSaved: () -> Unit
): FutachaPreferenceMutationCallbacks {
    return FutachaPreferenceMutationCallbacks(
        onUpdateCheckChanged = { enabled ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setUpdateCheckEnabled(enabled)
            }
        },
        onBackgroundRefreshChanged = { enabled ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setBackgroundRefreshEnabled(enabled)
            }
        },
        onWatchAlertChanged = { enabled ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setWatchAlertEnabled(enabled)
            }
        },
        onLightweightModeChanged = { enabled ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setLightweightModeEnabled(enabled)
            }
        },
        onThreadSummaryModeChanged = { enabled ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setThreadSummaryModeEnabled(enabled)
            }
        },
        onAiPostFilterChanged = { enabled ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setAiPostFilterEnabled(enabled && ALPHA_AI_POST_FILTER_ENABLED)
            }
        },
        onAiCommandChanged = { enabled ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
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
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setManualSaveDirectory(directory)
            }
        },
        onAttachmentPickerPreferenceChanged = { preference ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setAttachmentPickerPreference(preference)
            }
        },
        onSaveDirectorySelectionChanged = { selection ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setSaveDirectorySelection(selection)
            }
        },
        onThreadGalleryTapActionChanged = { action ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setThreadGalleryTapAction(action)
            }
        },
        onThreadGalleryThumbnailModeChanged = { mode ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setThreadGalleryThumbnailMode(mode)
            }
        },
        onThemeModeChanged = { mode ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setThemeMode(mode)
            }
        },
        onThemePaletteChanged = { palette ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setThemePalette(palette)
            }
        },
        onAppIconVariantChanged = { variant ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setAppIconVariant(variant)
            }
        },
        onThreadDisplayModeChanged = { mode ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setThreadDisplayMode(mode)
            }
        },
        onThreadBodyTextSizeChanged = { size ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setThreadBodyTextSize(size)
            }
        },
        onThreadPostImageSizeChanged = { size ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setThreadPostImageSize(size)
            }
        },
        onCompactThreadHeaderChanged = { enabled ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setCompactThreadHeaderEnabled(enabled)
            }
        },
        onCatalogFetchRowsChanged = { rows ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setCatalogFetchRows(rows)
            }
        },
        onManualSaveLocationChanged = { location ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setManualSaveLocation(location)
            }
        },
        onSaveFolderPicked = { location ->
            val saved = awaitFutachaBoardSave(coroutineScope) {
                com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { inputs.setManualSaveLocation(location) }
                    .onFailure { failure -> com.valoser.futacha.shared.util.Logger.e("FutachaAppMutation", "The picked save folder was not stored", failure) }
                    .getOrDefault(false)
            }
            if (!saved) onNotSaved()
            saved
        },
        onFileManagerSelected = { packageName, label ->
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setPreferredFileManager(packageName, label)
            }
        },
        onClearPreferredFileManager = {
            launchFutachaSettingSave(coroutineScope, onNotSaved) {
                inputs.setPreferredFileManager(null, null)
            }
        },
        onThreadMenuEntriesChanged = menuEntriesWrite(coroutineScope, inputs.setThreadMenuEntries),
        onCatalogNavEntriesChanged = menuEntriesWrite(coroutineScope, inputs.setCatalogNavEntries)
    )
}

