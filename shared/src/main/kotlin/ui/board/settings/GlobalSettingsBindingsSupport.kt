package com.valoser.futacha.shared.ui.board.settings

import com.valoser.futacha.shared.model.CatalogNavEntryConfig
import com.valoser.futacha.shared.model.CatalogNavEntryId
import com.valoser.futacha.shared.model.CatalogNavEntryPlacement
import com.valoser.futacha.shared.model.ThreadMenuEntryConfig
import com.valoser.futacha.shared.model.ThreadMenuEntryId
import com.valoser.futacha.shared.model.ThreadMenuEntryPlacement
import com.valoser.futacha.shared.model.defaultCatalogNavEntries
import com.valoser.futacha.shared.model.defaultThreadMenuEntries
import com.valoser.futacha.shared.util.DEFAULT_MANUAL_SAVE_ROOT
import com.valoser.futacha.shared.util.SaveDirectorySelection
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import com.valoser.futacha.shared.ui.board.normalizeManualSaveInputValue
internal data class GlobalSettingsCatalogMenuCallbacks(
    val resetEntries: () -> Unit,
    val moveEntry: (CatalogNavEntryId, Int) -> Unit,
    val setPlacement: (CatalogNavEntryId, CatalogNavEntryPlacement) -> Unit
)

internal data class GlobalSettingsCallbackBundle(
    val saveCallbacks: GlobalSettingsSaveCallbacks,
    val catalogMenuCallbacks: GlobalSettingsCatalogMenuCallbacks,
    val threadMenuCallbacks: GlobalSettingsThreadMenuCallbacks,
    val linkCallbacks: GlobalSettingsLinkCallbacks,
    val cacheCallbacks: GlobalSettingsCacheCallbacks
)

internal data class GlobalSettingsCallbackBundleInputs(
    val currentManualSaveInput: () -> String,
    val setManualSaveInput: (String) -> Unit,
    val setIsFileManagerPickerVisible: (Boolean) -> Unit,
    val onManualSaveDirectoryChanged: (String) -> Unit,
    val onSaveDirectorySelectionChanged: (SaveDirectorySelection) -> Unit,
    val onFileManagerSelected: ((packageName: String, label: String) -> Unit)?,
    val catalogEntries: com.valoser.futacha.shared.ui.board.EditsOverStored<List<CatalogNavEntryConfig>>,
    val writeCatalogEntries: com.valoser.futacha.shared.ui.board.MenuEntriesWrite<CatalogNavEntryConfig>,
    val threadEntries: com.valoser.futacha.shared.ui.board.EditsOverStored<List<ThreadMenuEntryConfig>>,
    val writeThreadEntries: com.valoser.futacha.shared.ui.board.MenuEntriesWrite<ThreadMenuEntryConfig>,
    val onOpenCookieManager: (() -> Unit)?,
    val urlLauncher: (String) -> Unit,
    val onBack: () -> Unit,
    val coroutineScope: CoroutineScope,
    val showSnackbar: suspend (String) -> Unit,
    val clearImageCache: suspend () -> Unit,
    val clearTemporaryCache: suspend () -> Unit,
    val refreshAutoSavedStats: suspend () -> Unit,
    /** Remembered by the screen, so callbacks rebuilt on recomposition see the cleanup already running (L32). */
    val cleanupState: GlobalSettingsCleanupState = GlobalSettingsCleanupState()
)

internal data class GlobalSettingsCatalogMenuInputs(
    /** The list shown and the steps asked on it; its stored value comes from the store's flow. */
    val entries: com.valoser.futacha.shared.ui.board.EditsOverStored<List<CatalogNavEntryConfig>>,
    val write: com.valoser.futacha.shared.ui.board.MenuEntriesWrite<CatalogNavEntryConfig>
)

internal fun buildGlobalSettingsCatalogMenuCallbacks(
    inputs: GlobalSettingsCatalogMenuInputs
): GlobalSettingsCatalogMenuCallbacks {
    // Each step is made on the list shown (the last step asked), and the store's answer ends it.
    fun updateCatalogEntries(change: (List<CatalogNavEntryConfig>) -> List<CatalogNavEntryConfig>) {
        val next = inputs.entries.step { shown -> resolveCatalogMenuConfigState(change(shown)).allEntries } ?: return
        inputs.write.write(next) { taken -> inputs.entries.written(next, taken) }
    }

    return GlobalSettingsCatalogMenuCallbacks(
        resetEntries = {
            updateCatalogEntries { defaultCatalogNavEntries() }
        },
        moveEntry = { id, delta ->
            updateCatalogEntries { moveCatalogMenuEntry(it, id, delta) }
        },
        setPlacement = { id, placement ->
            updateCatalogEntries { setCatalogMenuEntryPlacement(it, id, placement) }
        }
    )
}

internal fun buildGlobalSettingsCallbackBundle(
    inputs: GlobalSettingsCallbackBundleInputs
): GlobalSettingsCallbackBundle {
    val saveCallbacks = buildGlobalSettingsSaveCallbacks(
        inputs = GlobalSettingsSaveInputs(
            currentManualSaveInput = inputs.currentManualSaveInput,
            setManualSaveInput = inputs.setManualSaveInput,
            setIsFileManagerPickerVisible = inputs.setIsFileManagerPickerVisible,
            onManualSaveDirectoryChanged = inputs.onManualSaveDirectoryChanged,
            onSaveDirectorySelectionChanged = inputs.onSaveDirectorySelectionChanged,
            onFileManagerSelected = inputs.onFileManagerSelected
        )
    )
    val catalogMenuCallbacks = buildGlobalSettingsCatalogMenuCallbacks(
        inputs = GlobalSettingsCatalogMenuInputs(
            entries = inputs.catalogEntries,
            write = inputs.writeCatalogEntries
        )
    )
    val threadMenuCallbacks = buildGlobalSettingsThreadMenuCallbacks(
        inputs = GlobalSettingsThreadMenuInputs(
            entries = inputs.threadEntries,
            write = inputs.writeThreadEntries
        )
    )
    val linkCallbacks = buildGlobalSettingsLinkCallbacks(
        inputs = GlobalSettingsLinkInputs(
            onOpenCookieManager = inputs.onOpenCookieManager,
            urlLauncher = inputs.urlLauncher,
            onBack = inputs.onBack
        )
    )
    val cacheCallbacks = buildGlobalSettingsCacheCallbacks(
        inputs = GlobalSettingsCacheInputs(
            coroutineScope = inputs.coroutineScope,
            showSnackbar = inputs.showSnackbar,
            clearImageCache = inputs.clearImageCache,
            clearTemporaryCache = inputs.clearTemporaryCache,
            refreshAutoSavedStats = inputs.refreshAutoSavedStats,
            cleanupState = inputs.cleanupState
        )
    )
    return GlobalSettingsCallbackBundle(
        saveCallbacks = saveCallbacks,
        catalogMenuCallbacks = catalogMenuCallbacks,
        threadMenuCallbacks = threadMenuCallbacks,
        linkCallbacks = linkCallbacks,
        cacheCallbacks = cacheCallbacks
    )
}

internal data class GlobalSettingsThreadMenuCallbacks(
    val resetEntries: () -> Unit,
    val moveWithinPlacement: (ThreadMenuEntryId, Int, ThreadMenuEntryPlacement) -> Unit,
    val setPlacement: (ThreadMenuEntryId, ThreadMenuEntryPlacement) -> Unit
)

internal data class GlobalSettingsThreadMenuInputs(
    /** The list shown and the steps asked on it; its stored value comes from the store's flow. */
    val entries: com.valoser.futacha.shared.ui.board.EditsOverStored<List<ThreadMenuEntryConfig>>,
    val write: com.valoser.futacha.shared.ui.board.MenuEntriesWrite<ThreadMenuEntryConfig>
)

internal fun buildGlobalSettingsThreadMenuCallbacks(
    inputs: GlobalSettingsThreadMenuInputs
): GlobalSettingsThreadMenuCallbacks {
    // Each step is made on the list shown (the last step asked), and the store's answer ends it.
    fun updateMenuEntries(change: (List<ThreadMenuEntryConfig>) -> List<ThreadMenuEntryConfig>) {
        val next = inputs.entries.step { shown -> resolveThreadMenuConfigState(change(shown)).allEntries } ?: return
        inputs.write.write(next) { taken -> inputs.entries.written(next, taken) }
    }

    return GlobalSettingsThreadMenuCallbacks(
        resetEntries = {
            updateMenuEntries { defaultThreadMenuEntries() }
        },
        moveWithinPlacement = { id, delta, placement ->
            updateMenuEntries { moveThreadMenuEntryWithinPlacement(it, id, delta, placement) }
        },
        setPlacement = { id, placement ->
            updateMenuEntries { setThreadMenuEntryPlacement(it, id, placement) }
        }
    )
}

internal data class GlobalSettingsLinkCallbacks(
    val onEntrySelected: (GlobalSettingsAction) -> Unit
)

internal data class GlobalSettingsLinkInputs(
    val onOpenCookieManager: (() -> Unit)?,
    val urlLauncher: (String) -> Unit,
    val onBack: () -> Unit
)

internal fun buildGlobalSettingsLinkCallbacks(
    inputs: GlobalSettingsLinkInputs
): GlobalSettingsLinkCallbacks {
    return GlobalSettingsLinkCallbacks(
        onEntrySelected = { action ->
            val selection = resolveGlobalSettingsEntrySelection(action)
            if (selection.shouldOpenCookieManager) {
                inputs.onOpenCookieManager?.invoke()
            }
            selection.externalUrl?.let(inputs.urlLauncher)
            if (selection.shouldCloseScreen) {
                inputs.onBack()
            }
        }
    )
}

internal data class GlobalSettingsCacheCallbacks(
    val clearImageCache: () -> Unit,
    val clearTemporaryCache: () -> Unit,
    val refreshStorageStats: () -> Unit,
    val isCleanupInProgress: () -> Boolean = { false }
)

internal data class GlobalSettingsSaveCallbacks(
    val onOpenFileManagerPicker: () -> Unit,
    val onDismissFileManagerPicker: () -> Unit,
    val onFileManagerSelected: (String, String) -> Unit,
    val onManualSaveInputChanged: (String) -> Unit,
    val onResetManualSaveDirectory: () -> Unit,
    val onUpdateManualSaveDirectory: () -> Unit,
    val onFallbackToManualInput: () -> Unit
)

internal data class GlobalSettingsCacheInputs(
    val coroutineScope: CoroutineScope,
    val showSnackbar: suspend (String) -> Unit,
    val clearImageCache: suspend () -> Unit,
    val clearTemporaryCache: suspend () -> Unit,
    val refreshAutoSavedStats: suspend () -> Unit,
    val cleanupState: GlobalSettingsCleanupState = GlobalSettingsCleanupState()
)

/**
 * The cleanup that is running. It is Compose state kept by the screen (L32: it was a local of the callbacks, which are
 * rebuilt on every recomposition, so a second tap ran the cleanup and its notice twice, and the buttons never
 * recomposed to disabled).
 */
internal class GlobalSettingsCleanupState {
    private val running = androidx.compose.runtime.mutableStateOf<Job?>(null)
    var job: Job?
        get() = running.value
        set(value) { running.value = value }
}

internal fun buildGlobalSettingsCacheCallbacks(
    inputs: GlobalSettingsCacheInputs
): GlobalSettingsCacheCallbacks {
    val state = inputs.cleanupState

    fun launchCleanup(
        target: GlobalSettingsCacheCleanupTarget,
        action: suspend () -> Unit
    ) {
        if (state.job?.isActive == true) return
        val job = inputs.coroutineScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val result = runSuspendCatchingPreservingCancellation {
                withTimeout(GLOBAL_SETTINGS_CACHE_CLEANUP_TIMEOUT_MILLIS) {
                    action()
                }
            }
            inputs.showSnackbar(
                buildGlobalSettingsCacheCleanupMessage(
                    target = target,
                    result = result
                )
            )
        }
        // Recorded before it starts, cleared when it ends (the buttons read it).
        state.job = job
        job.invokeOnCompletion { if (state.job === job) state.job = null }
        job.start()
    }

    return GlobalSettingsCacheCallbacks(
        clearImageCache = {
            launchCleanup(GlobalSettingsCacheCleanupTarget.IMAGE_CACHE, inputs.clearImageCache)
        },
        clearTemporaryCache = {
            launchCleanup(GlobalSettingsCacheCleanupTarget.TEMPORARY_CACHE, inputs.clearTemporaryCache)
        },
        refreshStorageStats = {
            inputs.coroutineScope.launch { inputs.refreshAutoSavedStats() }
        },
        isCleanupInProgress = { state.job?.isActive == true }
    )
}

private const val GLOBAL_SETTINGS_CACHE_CLEANUP_TIMEOUT_MILLIS = 10_000L

internal data class GlobalSettingsSaveInputs(
    val currentManualSaveInput: () -> String,
    val setManualSaveInput: (String) -> Unit,
    val setIsFileManagerPickerVisible: (Boolean) -> Unit,
    val onManualSaveDirectoryChanged: (String) -> Unit,
    val onSaveDirectorySelectionChanged: (SaveDirectorySelection) -> Unit,
    val onFileManagerSelected: ((packageName: String, label: String) -> Unit)?
)

internal fun buildGlobalSettingsSaveCallbacks(
    inputs: GlobalSettingsSaveInputs
): GlobalSettingsSaveCallbacks {
    return GlobalSettingsSaveCallbacks(
        onOpenFileManagerPicker = {
            inputs.setIsFileManagerPickerVisible(true)
        },
        onDismissFileManagerPicker = {
            inputs.setIsFileManagerPickerVisible(false)
        },
        onFileManagerSelected = { packageName, label ->
            inputs.setIsFileManagerPickerVisible(false)
            inputs.onFileManagerSelected?.invoke(packageName, label)
        },
        onManualSaveInputChanged = {
            inputs.setManualSaveInput(it)
        },
        onResetManualSaveDirectory = {
            inputs.setManualSaveInput(DEFAULT_MANUAL_SAVE_ROOT)
            inputs.onManualSaveDirectoryChanged(DEFAULT_MANUAL_SAVE_ROOT)
        },
        onUpdateManualSaveDirectory = {
            val normalized = normalizeManualSaveInputValue(inputs.currentManualSaveInput())
            inputs.setManualSaveInput(normalized)
            inputs.onManualSaveDirectoryChanged(normalized)
        },
        onFallbackToManualInput = {
            inputs.setManualSaveInput(DEFAULT_MANUAL_SAVE_ROOT)
            inputs.onManualSaveDirectoryChanged(DEFAULT_MANUAL_SAVE_ROOT)
            inputs.onSaveDirectorySelectionChanged(SaveDirectorySelection.MANUAL_INPUT)
        }
    )
}
