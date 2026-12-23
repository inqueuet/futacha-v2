package com.valoser.futacha.shared.ui

import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import com.valoser.futacha.shared.model.AppIconVariant
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.DEFAULT_CATALOG_FETCH_ROWS
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.ThemeMode
import com.valoser.futacha.shared.model.ThemePalette
import com.valoser.futacha.shared.model.ThreadBodyTextSize
import com.valoser.futacha.shared.model.ThreadDisplayMode
import com.valoser.futacha.shared.model.ThreadGalleryTapAction
import com.valoser.futacha.shared.model.ThreadGalleryThumbnailMode
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.defaultCatalogNavEntries
import com.valoser.futacha.shared.model.defaultThreadMenuEntries
import com.valoser.futacha.shared.model.ThreadPostImageSize
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.PreferredFileManager
import com.valoser.futacha.shared.util.SaveDirectorySelection
import com.valoser.futacha.shared.version.VersionChecker
import androidx.compose.runtime.remember as composeRemember
import com.valoser.futacha.shared.util.DEFAULT_MANUAL_SAVE_ROOT
import com.valoser.futacha.shared.ai.AiAvailability
import com.valoser.futacha.shared.ui.board.rememberSelectedAiService
import com.valoser.futacha.shared.ui.board.ALPHA_AI_COMMAND_ENABLED
import com.valoser.futacha.shared.ui.board.ALPHA_AI_POST_FILTER_ENABLED
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val FUTACHA_APP_STATE_TAG = "FutachaApp"
private const val AI_AVAILABILITY_REFRESH_INTERVAL_MILLIS = 60_000L
private const val AI_AVAILABILITY_INITIAL_DELAY_MILLIS = 1_500L

internal fun shouldContinuouslyRefreshFutachaAiAvailability(
    isThreadSummaryModeEnabled: Boolean,
    isAiPostFilterEnabled: Boolean,
    isThreadScreenVisible: Boolean
): Boolean {
    return isThreadScreenVisible && (isThreadSummaryModeEnabled || isAiPostFilterEnabled)
}

internal data class FutachaObservedRuntimeState(
    val persistedBoards: List<BoardSummary>,
    val persistedHistory: List<ThreadHistoryEntry>,
    /**
     * False until the store has emitted boards and history. Until then the two lists
     * above are the seed defaults (mock boards), which must not be used to resolve
     * deep links or render/record the first screen.
     */
    val arePersistedListsLoaded: Boolean = true,
    val threadMenuEntries: List<com.valoser.futacha.shared.model.ThreadMenuEntryConfig>,
    val catalogNavEntries: List<com.valoser.futacha.shared.model.CatalogNavEntryConfig>,
    val isUpdateCheckEnabled: Boolean,
    val isBackgroundRefreshEnabled: Boolean,
    val isWatchAlertEnabled: Boolean,
    val isThreadSummaryModeEnabled: Boolean,
    val isAiPostFilterEnabled: Boolean,
    val isAiCommandEnabled: Boolean,
    val appLockPasswordHash: String?,
    val aiAvailability: AiAvailability,
    val manualSaveDirectory: String,
    val manualSaveLocation: SaveLocation,
    val activeSavedThreadsRepository: SavedThreadRepository?,
    val attachmentPickerPreference: AttachmentPickerPreference,
    val saveDirectorySelection: SaveDirectorySelection,
    val threadGalleryTapAction: ThreadGalleryTapAction = ThreadGalleryTapAction.OpenMedia,
    val threadGalleryThumbnailMode: ThreadGalleryThumbnailMode = ThreadGalleryThumbnailMode.CropSquare,
    val themeMode: ThemeMode = ThemeMode.System,
    val themePalette: ThemePalette = ThemePalette.FutabaClassic,
    val appIconVariant: AppIconVariant = AppIconVariant.Current,
    val threadDisplayMode: ThreadDisplayMode = ThreadDisplayMode.Flat,
    val threadBodyTextSize: ThreadBodyTextSize = ThreadBodyTextSize.Standard,
    val threadPostImageSize: ThreadPostImageSize = ThreadPostImageSize.Small,
    val isCompactThreadHeaderEnabled: Boolean = false,
    val catalogFetchRows: Int = DEFAULT_CATALOG_FETCH_ROWS,
    val preferredFileManager: PreferredFileManager?,
    val appVersion: String,
    val resolvedManualSaveDirectory: String?
)

@Composable
internal fun rememberFutachaObservedRuntimeState(
    stateStore: AppStateStore,
    boardList: List<BoardSummary>,
    history: List<ThreadHistoryEntry>,
    versionChecker: VersionChecker?,
    fileSystem: FileSystem?,
    platformContext: android.content.Context?,
    isThreadScreenVisible: Boolean,
    initialThemeMode: ThemeMode,
    initialThemePalette: ThemePalette
): FutachaObservedRuntimeState {
    androidx.compose.runtime.LaunchedEffect(stateStore) {
        kotlinx.coroutines.coroutineScope {
            listOf(stateStore.observedCatalogModes, stateStore.observedCatalogNgWords, stateStore.observedNgHeaders,
                stateStore.observedNgWords, stateStore.observedWatchWords, stateStore.observedBoardWatchWords,
                stateStore.observedLastUsedDeleteKey, stateStore.observedSelfPostIdentifiersByThread,
                stateStore.observedCatalogDisplayStyle, stateStore.observedCatalogGridColumns).forEach { preference ->
                // Collects nothing: it keeps the shared settings started for the screens and workers that read them,
                // in the background too.
                launch { @Suppress("CollectWhileStopped") preference.collect { } }
            }
        }
    }
    // Phase 14 7-4: the display-only settings below (menus, gallery, theme, icon, thread display, catalog rows,
    // attachment picker, save folder choice, file manager) are read with the lifecycle; a change made while the app
    // is in the background shows on return (FutachaObservedRuntimeStateLifecycleTest). Boards, history, the update
    // check, background refresh, watch alert, AI switches, app lock and the save folder stay collectAsState: effects
    // (the workers, notifications, the lock, the folder check) read them while the screen is not shown.
    val observedBoards by stateStore.observedBoards.collectAsState<List<BoardSummary>, List<BoardSummary>?>(initial = null)
    val observedHistory by stateStore.observedHistory.collectAsState<List<ThreadHistoryEntry>, List<ThreadHistoryEntry>?>(initial = null)
    val persistedBoards = observedBoards ?: boardList
    val persistedHistory = observedHistory ?: history
    val arePersistedListsLoaded = observedBoards != null && observedHistory != null
    val threadMenuEntries by stateStore.threadMenuEntries.collectAsStateWithLifecycle(initialValue = defaultThreadMenuEntries())
    val catalogNavEntries by stateStore.catalogNavEntries.collectAsStateWithLifecycle(initialValue = defaultCatalogNavEntries())
    val isUpdateCheckEnabled by stateStore.isUpdateCheckEnabled.collectAsState(initial = true)
    val isBackgroundRefreshEnabled by stateStore.isBackgroundRefreshEnabled.collectAsState(initial = false)
    val isWatchAlertEnabled by stateStore.isWatchAlertEnabled.collectAsState(initial = false)
    val isThreadSummaryModeEnabled by stateStore.isThreadSummaryModeEnabled.collectAsState(initial = false)
    val isAiPostFilterEnabled by stateStore.isAiPostFilterEnabled.collectAsState(initial = false)
    val isAiCommandEnabled by stateStore.isAiCommandEnabled.collectAsState(initial = false)
    val appLockPasswordHash by stateStore.appLockPasswordHash.collectAsState(initial = null)
    val aiService = rememberSelectedAiService(platformContext)
    val shouldContinuouslyRefreshAiAvailability = shouldContinuouslyRefreshFutachaAiAvailability(
        isThreadSummaryModeEnabled = isThreadSummaryModeEnabled,
        isAiPostFilterEnabled = isAiPostFilterEnabled,
        isThreadScreenVisible = isThreadScreenVisible
    )
    // The repeated check binds the AI service: it waits while the app is not shown (it went on in the background).
    val aiScreenShown = com.valoser.futacha.shared.ui.rememberScreenShown()
    val aiAvailability by produceState(
        initialValue = AiAvailability(
            isAvailable = false,
            unavailableReason = "端末AIを確認中です。"
        ),
        key1 = aiService,
        key2 = shouldContinuouslyRefreshAiAvailability
    ) {
        suspend fun refreshAvailability() {
            runSuspendCatchingPreservingCancellation {
                // The Android implementation binds an auxiliary AI service.
                // This is intentionally deferred and moved to IO so service
                // startup cannot stall the first Compose frames or input.
                value = withContext(AppDispatchers.io) {
                    aiService.getAvailability()
                }
            }.getOrElse { error ->
                value = AiAvailability(
                    isAvailable = false,
                    unavailableReason = error.message ?: "端末AIの確認に失敗しました。"
                )
            }
        }

        // Availability is informational until an AI feature is used.  Do not
        // start the optional AICore process from a normal board/catalog launch:
        // merely constructing the state object used to spawn a second Android
        // process 1.5 seconds after startup, which caused a large main-window
        // frame stall on physical devices.  The key changes when an AI feature
        // is enabled on a visible thread, so the producer is restarted then.
        value = AiAvailability(false, "AIを確認中です。")
        if (aiService.isExternalService) refreshAvailability()
        if (!shouldContinuouslyRefreshAiAvailability) {
            return@produceState
        }
        delay(AI_AVAILABILITY_INITIAL_DELAY_MILLIS)
        refreshAvailability()
        while (shouldContinuouslyRefreshAiAvailability) {
            delay(AI_AVAILABILITY_REFRESH_INTERVAL_MILLIS)
            aiScreenShown.awaitShown()
            refreshAvailability()
        }
    }
    val manualSaveDirectory by stateStore.manualSaveDirectory.collectAsState(initial = DEFAULT_MANUAL_SAVE_ROOT)
    val manualSaveLocation = composeRemember(manualSaveDirectory) {
        SaveLocation.fromString(manualSaveDirectory)
    }
    LaunchedEffect(manualSaveLocation, fileSystem) {
        if (shouldResetInaccessibleManualSaveBookmark(fileSystem, manualSaveLocation)) {
            Logger.w(FUTACHA_APP_STATE_TAG, "Manual save bookmark is not accessible. Falling back to default path.")
            // Not stored (logged there): the folder is still found unreachable the next time, and this runs again.
            val reset = stateStore.setManualSaveDirectory(DEFAULT_MANUAL_SAVE_ROOT) &&
                stateStore.setSaveDirectorySelection(SaveDirectorySelection.MANUAL_INPUT)
            if (!reset) Logger.w(FUTACHA_APP_STATE_TAG, "The default save path was not stored")
        }
    }
    val savedThreadsRepositories = remember(fileSystem, manualSaveDirectory, manualSaveLocation) {
        buildFutachaSavedThreadsRepositories(
            FutachaSavedThreadsRepositoryInputs(
                fileSystem = fileSystem,
                manualSaveDirectory = manualSaveDirectory,
                manualSaveLocation = manualSaveLocation
            )
        )
    }
    val activeSavedThreadsRepository by produceState<SavedThreadRepository?>(
        initialValue = savedThreadsRepositories.currentRepository ?: savedThreadsRepositories.legacyRepository,
        key1 = savedThreadsRepositories.currentRepository,
        key2 = savedThreadsRepositories.legacyRepository
    ) {
        value = resolveActiveSavedThreadsRepository(
            FutachaActiveSavedThreadsRepositoryInputs(
                currentRepository = savedThreadsRepositories.currentRepository,
                legacyRepository = savedThreadsRepositories.legacyRepository
            )
        )
    }
    val attachmentPickerPreference by stateStore.attachmentPickerPreference.collectAsStateWithLifecycle(
        initialValue = AttachmentPickerPreference.MEDIA
    )
    val saveDirectorySelection by stateStore.saveDirectorySelection.collectAsStateWithLifecycle(
        initialValue = SaveDirectorySelection.MANUAL_INPUT
    )
    val threadGalleryTapAction by stateStore.threadGalleryTapAction.collectAsStateWithLifecycle(
        initialValue = ThreadGalleryTapAction.OpenMedia
    )
    val threadGalleryThumbnailMode by stateStore.threadGalleryThumbnailMode.collectAsStateWithLifecycle(
        initialValue = ThreadGalleryThumbnailMode.CropSquare
    )
    val themeMode by stateStore.themeMode.collectAsStateWithLifecycle(
        initialValue = initialThemeMode
    )
    val themePalette by stateStore.themePalette.collectAsStateWithLifecycle(
        initialValue = initialThemePalette
    )
    val appIconVariant by stateStore.appIconVariant.collectAsStateWithLifecycle(
        initialValue = AppIconVariant.Current
    )
    val threadDisplayMode by stateStore.threadDisplayMode.collectAsStateWithLifecycle(
        initialValue = ThreadDisplayMode.Flat
    )
    val threadBodyTextSize by stateStore.threadBodyTextSize.collectAsStateWithLifecycle(
        initialValue = ThreadBodyTextSize.Standard
    )
    val threadPostImageSize by stateStore.threadPostImageSize.collectAsStateWithLifecycle(
        initialValue = ThreadPostImageSize.Small
    )
    val isCompactThreadHeaderEnabled by stateStore.isCompactThreadHeaderEnabled.collectAsStateWithLifecycle(
        initialValue = false
    )
    val catalogFetchRows by stateStore.catalogFetchRows.collectAsStateWithLifecycle(
        initialValue = DEFAULT_CATALOG_FETCH_ROWS
    )
    val preferredFileManagerFlow = remember(stateStore) { stateStore.getPreferredFileManager() }
    val preferredFileManager by preferredFileManagerFlow.collectAsStateWithLifecycle(initialValue = null)
    val appVersion = remember(versionChecker) {
        versionChecker?.currentVersion ?: "1.0"
    }
    val resolvedManualSaveDirectory by produceState<String?>(
        initialValue = null,
        key1 = fileSystem,
        key2 = manualSaveDirectory,
        key3 = manualSaveLocation
    ) {
        value = withContext(AppDispatchers.io) {
            resolveFutachaManualSaveDirectoryDisplay(
                fileSystem = fileSystem,
                manualSaveDirectory = manualSaveDirectory,
                manualSaveLocation = manualSaveLocation
            )
        }
    }
    return remember(
        persistedBoards,
        persistedHistory,
        arePersistedListsLoaded,
        threadMenuEntries,
        catalogNavEntries,
        isUpdateCheckEnabled,
        isBackgroundRefreshEnabled,
        isWatchAlertEnabled,
        isThreadSummaryModeEnabled,
        isAiPostFilterEnabled,
        isAiCommandEnabled,
        appLockPasswordHash,
        aiAvailability,
        manualSaveDirectory,
        manualSaveLocation,
        activeSavedThreadsRepository,
        attachmentPickerPreference,
        saveDirectorySelection,
        threadGalleryTapAction,
        threadGalleryThumbnailMode,
        themeMode,
        themePalette,
        appIconVariant,
        threadDisplayMode,
        threadBodyTextSize,
        threadPostImageSize,
        isCompactThreadHeaderEnabled,
        catalogFetchRows,
        preferredFileManager,
        appVersion,
        resolvedManualSaveDirectory
    ) {
        FutachaObservedRuntimeState(
            persistedBoards = persistedBoards,
            persistedHistory = persistedHistory,
            arePersistedListsLoaded = arePersistedListsLoaded,
            threadMenuEntries = threadMenuEntries,
            catalogNavEntries = catalogNavEntries,
            isUpdateCheckEnabled = isUpdateCheckEnabled,
            isBackgroundRefreshEnabled = isBackgroundRefreshEnabled,
            isWatchAlertEnabled = isWatchAlertEnabled,
            isThreadSummaryModeEnabled = isThreadSummaryModeEnabled,
            isAiPostFilterEnabled = isAiPostFilterEnabled && ALPHA_AI_POST_FILTER_ENABLED,
            isAiCommandEnabled = isAiCommandEnabled && ALPHA_AI_COMMAND_ENABLED,
            appLockPasswordHash = appLockPasswordHash,
            aiAvailability = aiAvailability,
            manualSaveDirectory = manualSaveDirectory,
            manualSaveLocation = manualSaveLocation,
            activeSavedThreadsRepository = activeSavedThreadsRepository,
            attachmentPickerPreference = attachmentPickerPreference,
            saveDirectorySelection = saveDirectorySelection,
            threadGalleryTapAction = threadGalleryTapAction,
            threadGalleryThumbnailMode = threadGalleryThumbnailMode,
            themeMode = themeMode,
            themePalette = themePalette,
            appIconVariant = appIconVariant,
            threadDisplayMode = threadDisplayMode,
            threadBodyTextSize = threadBodyTextSize,
            threadPostImageSize = threadPostImageSize,
            isCompactThreadHeaderEnabled = isCompactThreadHeaderEnabled,
            catalogFetchRows = catalogFetchRows,
            preferredFileManager = preferredFileManager,
            appVersion = appVersion,
            resolvedManualSaveDirectory = resolvedManualSaveDirectory
        )
    }
}
