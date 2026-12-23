package com.valoser.futacha.shared.ui.board.settings

import com.valoser.futacha.shared.util.withinTimeFromTheCall
import com.valoser.futacha.shared.util.BoundedSavedText
import com.valoser.futacha.shared.state.room.StoreFactory
import com.valoser.futacha.shared.ui.image.clearFutachaImageCaches

import coil3.compose.LocalPlatformContext
import androidx.compose.runtime.getValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.model.CatalogNavEntryConfig
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadMenuEntryConfig
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.state.encodeAppStateHistory
import com.valoser.futacha.shared.state.historyJsonByteSize
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.Json
import com.valoser.futacha.shared.ui.board.ScreenPreferencesCallbacks
import com.valoser.futacha.shared.ui.board.ScreenPreferencesState
import com.valoser.futacha.shared.ui.board.autoSavedThreadRepository
import com.valoser.futacha.shared.ui.board.fileSystem
import com.valoser.futacha.shared.ui.board.preferencesCallbacks
import com.valoser.futacha.shared.ui.board.preferencesState
private const val GLOBAL_SETTINGS_AUTO_SAVE_STATS_FETCH_TIMEOUT_MS = 4_000L

private val globalSettingsHistoryJson = Json {
    ignoreUnknownKeys = true
}

internal data class GlobalSettingsMutableStateBundle(
    val isFileManagerPickerVisible: MutableState<Boolean>,
    val autoSavedCount: MutableState<Int?>,
    val autoSavedSize: MutableState<Long?>,
    val manualSaveInput: MutableState<String>,
    val threadMenuEntries: com.valoser.futacha.shared.ui.board.EditsOverStored<List<ThreadMenuEntryConfig>>,
    val catalogNavEntries: com.valoser.futacha.shared.ui.board.EditsOverStored<List<CatalogNavEntryConfig>>
)

@Composable
internal fun rememberGlobalSettingsMutableStateBundle(
    manualSaveDirectory: String,
    threadMenuEntries: List<ThreadMenuEntryConfig>,
    catalogNavEntries: List<CatalogNavEntryConfig>
): GlobalSettingsMutableStateBundle {
    return GlobalSettingsMutableStateBundle(
        isFileManagerPickerVisible = rememberSaveable { mutableStateOf(false) },
        autoSavedCount = remember { mutableStateOf(null) },
        autoSavedSize = remember { mutableStateOf(null) },
        manualSaveInput = rememberSaveable(manualSaveDirectory, stateSaver = BoundedSavedText) {
            mutableStateOf(manualSaveDirectory)
        },
        threadMenuEntries = rememberEditsOverStored(resolveThreadMenuConfigState(threadMenuEntries).allEntries),
        catalogNavEntries = rememberEditsOverStored(resolveCatalogMenuConfigState(catalogNavEntries).allEntries)
    )
}

/**
 * Steps asked on a list the store echoes back. Before, the list shown was made again from each stored value, and a step
 * made after an earlier step's echo dropped the step between.
 */
@Composable
private fun <T : Any> rememberEditsOverStored(stored: T): com.valoser.futacha.shared.ui.board.EditsOverStored<T> {
    val edits = remember { com.valoser.futacha.shared.ui.board.EditsOverStored(stored) }
    LaunchedEffect(stored) { edits.storedNow(stored) }
    return edits
}

internal data class GlobalSettingsRuntimeBundle(
    val snackbarHostState: SnackbarHostState,
    val coroutineScope: CoroutineScope,
    val availableSaveDirectorySelections: List<com.valoser.futacha.shared.util.SaveDirectorySelection>
)

internal data class GlobalSettingsScreenRuntime(
    val scaffoldBindings: GlobalSettingsScaffoldBindings,
    val isFileManagerPickerVisible: Boolean,
    val onDismissFileManagerPicker: () -> Unit,
    val onFileManagerSelected: (String, String) -> Unit
)

@Composable
internal fun rememberGlobalSettingsRuntimeBundle(): GlobalSettingsRuntimeBundle {
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val availableSaveDirectorySelections = remember {
        com.valoser.futacha.shared.util.SaveDirectorySelection.entries.toList()
    }
    return GlobalSettingsRuntimeBundle(
        snackbarHostState = snackbarHostState,
        coroutineScope = coroutineScope,
        availableSaveDirectorySelections = availableSaveDirectorySelections
    )
}

@Composable
internal fun rememberGlobalSettingsAutoSavedRepository(
    fileSystem: FileSystem?,
    autoSavedThreadRepository: SavedThreadRepository?
): SavedThreadRepository? {
    return remember(fileSystem, autoSavedThreadRepository) {
        autoSavedThreadRepository ?: fileSystem?.let {
            StoreFactory.savedThreadRepository(it, baseDirectory = AUTO_SAVE_DIRECTORY)
        }
    }
}

@Composable
internal fun rememberGlobalSettingsScreenRuntime(
    onBack: () -> Unit,
    preferencesState: ScreenPreferencesState,
    preferencesCallbacks: ScreenPreferencesCallbacks,
    onOpenCookieManager: (() -> Unit)?,
    historyEntries: List<ThreadHistoryEntry>,
    fileSystem: FileSystem?,
    autoSavedThreadRepository: SavedThreadRepository?,
    openFileManagerPickerRequest: Int = 0,
    onFileManagerPickerRequestTaken: () -> Unit = {}
): GlobalSettingsScreenRuntime {
    val urlLauncher = rememberUrlLauncher()
    val runtimeBundle = rememberGlobalSettingsRuntimeBundle()
    val mutableStateBundle = rememberGlobalSettingsMutableStateBundle(
        manualSaveDirectory = preferencesState.manualSaveDirectory,
        threadMenuEntries = preferencesState.threadMenuEntries,
        catalogNavEntries = preferencesState.catalogNavEntries
    )
    val snackbarHostState = runtimeBundle.snackbarHostState
    val coroutineScope = runtimeBundle.coroutineScope
    val imageLoader = LocalFutachaImageLoader.current
    val platformContext = LocalPlatformContext.current
    val historyCount = historyEntries.size
    var historyJsonSize by remember { mutableStateOf<Long?>(null) }
    var shouldShowHistoryDiagnostics by remember { mutableStateOf(false) }
    var isFileManagerPickerVisible by mutableStateBundle.isFileManagerPickerVisible
    var autoSavedCount by mutableStateBundle.autoSavedCount
    var autoSavedSize by mutableStateBundle.autoSavedSize
    var manualSaveInput by mutableStateBundle.manualSaveInput

    LaunchedEffect(openFileManagerPickerRequest) {
        if (openFileManagerPickerRequest > 0) {
            isFileManagerPickerVisible = true
            // Used up: composed again after the app lock, the same request opened the picker once more.
            onFileManagerPickerRequestTaken()
        }
    }

    val effectiveAutoSavedRepository = rememberGlobalSettingsAutoSavedRepository(
        fileSystem = fileSystem,
        autoSavedThreadRepository = autoSavedThreadRepository
    )
    val applyAutoSavedStatsUpdate: (GlobalSettingsAutoSavedStatsUpdate) -> Unit = { update ->
        applyGlobalSettingsAutoSavedStatsUpdate(
            update = update,
            setAutoSavedCount = { autoSavedCount = it },
            setAutoSavedSize = { autoSavedSize = it }
        )
    }
    val refreshAutoSavedStatsWithDiagnostics: suspend () -> Unit = {
        val update = loadGlobalSettingsAutoSavedStatsUpdate(effectiveAutoSavedRepository)
        if (update.shouldApply) {
            shouldShowHistoryDiagnostics = false
            historyJsonSize = null
            applyAutoSavedStatsUpdate(update)
        } else {
            shouldShowHistoryDiagnostics = true
            historyJsonSize = null
            val encoded = encodeAppStateHistory(historyEntries, globalSettingsHistoryJson)
            historyJsonSize = kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) { historyJsonByteSize(encoded) }
        }
    }
    LaunchedEffect(effectiveAutoSavedRepository) {
        refreshAutoSavedStatsWithDiagnostics()
    }

    val effectiveSaveDirectorySelection = preferencesState.saveDirectorySelection
    val derivedState = rememberGlobalSettingsDerivedState(
        manualSaveDirectory = preferencesState.manualSaveDirectory,
        manualSaveLocation = preferencesState.manualSaveLocation,
        resolvedManualSaveDirectory = preferencesState.resolvedManualSaveDirectory,
        saveDirectorySelection = effectiveSaveDirectorySelection,
        hasCookieManager = onOpenCookieManager != null,
        preferredFileManagerLabel = preferencesState.preferredFileManagerLabel,
        hasPickerLauncher = preferencesCallbacks.onOpenSaveDirectoryPicker != null,
        historyCount = historyCount,
        autoSavedCount = autoSavedCount,
        autoSavedSize = autoSavedSize,
        historyJsonByteSize = historyJsonSize,
        showHistoryDiagnostics = shouldShowHistoryDiagnostics
    )
    val cleanupState = remember { GlobalSettingsCleanupState() }
    val notices = com.valoser.futacha.shared.ui.board.rememberFutachaNotices(snackbarHostState)
    val callbackBundle = buildGlobalSettingsCallbackBundle(
        inputs = GlobalSettingsCallbackBundleInputs(
            currentManualSaveInput = { manualSaveInput },
            setManualSaveInput = { manualSaveInput = it },
            setIsFileManagerPickerVisible = { isFileManagerPickerVisible = it },
            onManualSaveDirectoryChanged = preferencesCallbacks.onManualSaveDirectoryChanged,
            onSaveDirectorySelectionChanged = preferencesCallbacks.onSaveDirectorySelectionChanged,
            onFileManagerSelected = preferencesCallbacks.onFileManagerSelected,
            catalogEntries = mutableStateBundle.catalogNavEntries,
            writeCatalogEntries = preferencesCallbacks.onCatalogNavEntriesChanged,
            threadEntries = mutableStateBundle.threadMenuEntries,
            writeThreadEntries = preferencesCallbacks.onThreadMenuEntriesChanged,
            onOpenCookieManager = onOpenCookieManager,
            urlLauncher = urlLauncher,
            onBack = onBack,
            coroutineScope = coroutineScope,
            showSnackbar = notices,
            clearImageCache = {
                clearFutachaImageCaches(imageLoader)
            },
            clearTemporaryCache = {
                clearFutachaImageCaches(imageLoader, clearMemory = false)
            },
            refreshAutoSavedStats = {
                refreshAutoSavedStatsWithDiagnostics()
            },
            cleanupState = cleanupState
        )
    )
    val scaffoldBindings = buildGlobalSettingsScaffoldBindings(
        inputs = GlobalSettingsScaffoldBindingInputs(
            preferencesState = preferencesState,
            preferencesCallbacks = preferencesCallbacks,
            derivedState = derivedState,
            localCatalogNavEntries = mutableStateBundle.catalogNavEntries.shown,
            catalogMenuCallbacks = callbackBundle.catalogMenuCallbacks,
            localThreadMenuEntries = mutableStateBundle.threadMenuEntries.shown,
            threadMenuCallbacks = callbackBundle.threadMenuCallbacks,
            availableSaveDirectorySelections = runtimeBundle.availableSaveDirectorySelections,
            effectiveSaveDirectorySelection = effectiveSaveDirectorySelection,
            manualSaveInput = manualSaveInput,
            saveCallbacks = callbackBundle.saveCallbacks,
            cacheCallbacks = callbackBundle.cacheCallbacks,
            linkCallbacks = callbackBundle.linkCallbacks,
            snackbarHostState = snackbarHostState,
            onBack = onBack
        )
    )

    return GlobalSettingsScreenRuntime(
        scaffoldBindings = scaffoldBindings,
        isFileManagerPickerVisible = isFileManagerPickerVisible,
        onDismissFileManagerPicker = callbackBundle.saveCallbacks.onDismissFileManagerPicker,
        onFileManagerSelected = callbackBundle.saveCallbacks.onFileManagerSelected
    )
}

internal data class GlobalSettingsAutoSavedStatsUpdate(
    val autoSavedCount: Int?,
    val autoSavedSize: Long?,
    val shouldApply: Boolean
)

internal fun resolveGlobalSettingsAutoSavedStatsUpdate(
    hasRepository: Boolean,
    stats: SavedThreadRepository.SavedThreadStats?
): GlobalSettingsAutoSavedStatsUpdate {
    if (!hasRepository) {
        return GlobalSettingsAutoSavedStatsUpdate(
            autoSavedCount = null,
            autoSavedSize = null,
            shouldApply = true
        )
    }
    return if (stats != null) {
        GlobalSettingsAutoSavedStatsUpdate(
            autoSavedCount = stats.threadCount,
            autoSavedSize = stats.totalSize,
            shouldApply = true
        )
    } else {
        GlobalSettingsAutoSavedStatsUpdate(
            autoSavedCount = null,
            autoSavedSize = null,
            shouldApply = false
        )
    }
}

internal suspend fun loadGlobalSettingsAutoSavedStatsUpdate(
    repository: SavedThreadRepository?
): GlobalSettingsAutoSavedStatsUpdate {
    if (repository == null) {
        return resolveGlobalSettingsAutoSavedStatsUpdate(
            hasRepository = false,
            stats = null
        )
    }
    val stats = runSuspendCatchingPreservingCancellation {
        withinTimeFromTheCall(AppDispatchers.io, GLOBAL_SETTINGS_AUTO_SAVE_STATS_FETCH_TIMEOUT_MS) {
            repository.getStats()
        }
    }.getOrNull()
    return resolveGlobalSettingsAutoSavedStatsUpdate(
        hasRepository = true,
        stats = stats
    )
}

internal fun applyGlobalSettingsAutoSavedStatsUpdate(
    update: GlobalSettingsAutoSavedStatsUpdate,
    setAutoSavedCount: (Int?) -> Unit,
    setAutoSavedSize: (Long?) -> Unit
) {
    if (!update.shouldApply) return
    setAutoSavedCount(update.autoSavedCount)
    setAutoSavedSize(update.autoSavedSize)
}
