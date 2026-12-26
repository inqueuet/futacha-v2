package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.valoser.futacha.shared.analytics.CrashReporter
import com.valoser.futacha.shared.analytics.analyticsFailureCategory
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.service.HistoryRefresher
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.board.rememberDirectoryPickerLauncher
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.SaveDirectorySelection
import kotlinx.coroutines.CoroutineScope
import kotlin.coroutines.cancellation.CancellationException
import com.valoser.futacha.shared.ui.board.FolderUse

private const val FUTACHA_APP_BINDINGS_TAG = "FutachaApp"
private const val UI_HISTORY_REFRESH_TIMEOUT_MILLIS = 60_000L
// The Android application intentionally uses a conservative network concurrency
// for history refresh. Keep the interactive run short enough that a slow/dead
// board cannot make the drawer look frozen; subsequent taps advance the cursor.
private const val UI_HISTORY_REFRESH_MAX_THREADS_PER_RUN = 5
private const val UI_HISTORY_REFRESH_THREAD_TIMEOUT_MILLIS = 6_000L

private class UiHistoryRefreshTimeoutException :
    IllegalStateException("履歴更新がタイムアウトしました。時間をおいて再度お試しください")

internal data class FutachaBindingsRuntimeState(
    val screenBindings: FutachaScreenBindingsBundle
)

@Composable
internal fun rememberFutachaBindingsRuntimeState(
    coroutineScope: CoroutineScope,
    stateStore: AppStateStore,
    persistedBoards: List<BoardSummary>,
    persistedHistory: List<ThreadHistoryEntry>,
    observedRuntimeState: FutachaObservedRuntimeState,
    shouldUseLightweightMode: Boolean,
    historyRefresher: HistoryRefresher,
    effectiveAutoSavedThreadRepository: SavedThreadRepository?,
    fileSystem: FileSystem?,
    compatibilityStore: ClassicStore? = null,
    navigationState: FutachaNavigationState,
    updateNavigationState: (FutachaNavigationState) -> Unit,
    onWatchAlertSettingChangeRequested: ((Boolean) -> Unit)? = null,
    onUnregisteredBoard: (FutachaUnregisteredBoardRequest) -> Unit = {}
): FutachaBindingsRuntimeState {
    val compositionLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val refreshHistoryEntries: suspend () -> Unit = {
        CrashReporter.log("history_refresh_started source=drawer")
        var partly: HistoryRefresher.RefreshResult? = null
        try {
            run {
                val completed = withSilenceLimitOrNull(UI_HISTORY_REFRESH_TIMEOUT_MILLIS) {
                    historyRefresher.refresh(
                        boardsSnapshot = persistedBoards,
                        historySnapshot = persistedHistory,
                        autoSaveBudgetMillis = 0L,
                        maxThreadsPerRun = UI_HISTORY_REFRESH_MAX_THREADS_PER_RUN,
                        maxAutoSavesPerRun = 0,
                        threadFetchTimeoutMillisOverride = UI_HISTORY_REFRESH_THREAD_TIMEOUT_MILLIS
                    )
                }
                if (completed == null) {
                    throw UiHistoryRefreshTimeoutException()
                }
                if (completed.leftAsTheyWere != null) partly = completed
            }
            CrashReporter.setKey("last_history_refresh_result", "success")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            val category = analyticsFailureCategory(error)
            CrashReporter.recordNonFatal(
                error,
                keys = mapOf(
                    "last_history_refresh_result" to "failure",
                    "last_history_refresh_category" to category
                )
            )
            throw error
        }
        // Told in place of 「履歴を更新しました」 by the screen that asked; not a failure to report.
        partly?.let { throw HistoryRefreshPartlyFailedException(it) }
    }
    val sharedNotices = com.valoser.futacha.shared.ui.board.LocalFutachaSharedSnackbar.current
    val preferenceMutations = buildFutachaPreferenceMutationCallbacks(
        coroutineScope = compositionLastingWork,
        inputs = FutachaPreferenceMutationInputs(
            setUpdateCheckEnabled = stateStore::setUpdateCheckEnabled,
            setBackgroundRefreshEnabled = stateStore::setBackgroundRefreshEnabled,
            setWatchAlertEnabled = { enabled ->
                if (onWatchAlertSettingChangeRequested != null) {
                    // Only asked here: the activity asks for the permission first, stores it and tells its failure itself.
                    onWatchAlertSettingChangeRequested(enabled)
                    true
                } else {
                    stateStore.setWatchAlertEnabled(enabled)
                }
            },
            setLightweightModeEnabled = stateStore::setLightweightModeEnabled,
            setThreadSummaryModeEnabled = stateStore::setThreadSummaryModeEnabled,
            setAiPostFilterEnabled = stateStore::setAiPostFilterEnabled,
            setAiCommandEnabled = stateStore::setAiCommandEnabled,
            setAppLockPassword = stateStore::setAppLockPassword,
            clearAppLockPassword = stateStore::clearAppLockPassword,
            setManualSaveDirectory = stateStore::setManualSaveDirectory,
            setAttachmentPickerPreference = stateStore::setAttachmentPickerPreference,
            setSaveDirectorySelection = stateStore::setSaveDirectorySelection,
            setThreadGalleryTapAction = stateStore::setThreadGalleryTapAction,
            setThreadGalleryThumbnailMode = stateStore::setThreadGalleryThumbnailMode,
            setThemeMode = stateStore::setThemeMode,
            setThemePalette = stateStore::setThemePalette,
            setAppIconVariant = stateStore::setAppIconVariant,
            setThreadDisplayMode = stateStore::setThreadDisplayMode,
            setThreadBodyTextSize = stateStore::setThreadBodyTextSize,
            setThreadPostImageSize = stateStore::setThreadPostImageSize,
            setCompactThreadHeaderEnabled = stateStore::setCompactThreadHeaderEnabled,
            setCatalogFetchRows = stateStore::setCatalogFetchRows,
            setManualSaveLocation = stateStore::setManualSaveLocation,
            setPreferredFileManager = stateStore::setPreferredFileManager,
            // A failed write is logged by the store and answered false: the settings show the order stored again.
            setThreadMenuEntries = { entries -> stateStore.setThreadMenuEntries(entries) },
            setCatalogNavEntries = { entries -> stateStore.setCatalogNavEntries(entries) }
        ),
        onNotSaved = { sharedNotices?.tell(com.valoser.futacha.shared.state.SETTING_NOT_SAVED_NOTICE) }
    )
    val directoryPickerLauncher = rememberDirectoryPickerLauncher(
        onDirectorySelected = { pickedLocation ->
            preferenceMutations.onManualSaveLocationChanged(pickedLocation)
            preferenceMutations.onSaveDirectorySelectionChanged(SaveDirectorySelection.PICKER)
        },
        use = FolderUse.SETTING,
        preferredFileManagerPackage = observedRuntimeState.preferredFileManager?.packageName
    )
    val historyImportPick = remember { FutachaHistoryImportPick() }
    val importedHistoryRepository = remember(fileSystem) {
        buildImportedHistoryRepository(fileSystem)
    }
    val historyLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val historyMutations = buildFutachaHistoryMutationCallbacks(
        work = historyLastingWork,
        tellFailure = { message -> sharedNotices?.tell(message) },
        dismissHistoryEntry = { entry ->
            when (
                val deleted = dismissHistoryEntry(
                    stateStore = stateStore,
                    autoSavedThreadRepository = effectiveAutoSavedThreadRepository,
                    importedHistoryRepository = importedHistoryRepository,
                    compatibilityStore = compatibilityStore,
                    entry = entry,
                )
            ) {
                HistoryDeletion.Done -> Unit
                HistoryDeletion.NotWritten -> sharedNotices?.tell(HISTORY_DELETION_NOT_WRITTEN_MESSAGE)
                is HistoryDeletion.SavedCopiesLeft -> {
                    deleted.failures.forEach {
                        Logger.e(FUTACHA_APP_BINDINGS_TAG, "Failed to delete auto-saved thread ${entry.threadId}", it)
                    }
                    sharedNotices?.tell(HISTORY_DELETION_COPIES_LEFT_MESSAGE)
                }
            }
        },
        updateHistoryEntry = stateStore::upsertHistoryEntry,
        clearHistory = {
            when (
                val cleared = clearHistory(
                    stateStore = stateStore,
                    autoSavedThreadRepository = effectiveAutoSavedThreadRepository,
                    importedHistoryRepository = importedHistoryRepository,
                    compatibilityStore = compatibilityStore,
                    onSkippedThreadsCleared = historyRefresher::clearSkippedThreads,
                )
            ) {
                HistoryDeletion.Done -> sharedNotices?.tell(HISTORY_CLEARED_NOTICE)
                HistoryDeletion.NotWritten -> sharedNotices?.tell(HISTORY_DELETION_NOT_WRITTEN_MESSAGE)
                is HistoryDeletion.SavedCopiesLeft -> {
                    cleared.failures.forEach { Logger.e(FUTACHA_APP_BINDINGS_TAG, "Failed to clear auto saved threads", it) }
                    sharedNotices?.tell(HISTORY_DELETION_COPIES_LEFT_MESSAGE)
                }
            }
        }
    )
    val historyArchiveSources = remember(
        effectiveAutoSavedThreadRepository,
        observedRuntimeState.activeSavedThreadsRepository,
        importedHistoryRepository
    ) {
        HistoryArchiveSources.of(
            effectiveAutoSavedThreadRepository,
            observedRuntimeState.activeSavedThreadsRepository,
            importedHistoryRepository
        )
    }
    val screenBindings = rememberFutachaScreenBindingsBundle(
        coroutineScope = coroutineScope,
        inputs = FutachaScreenBindingsInputs(
            history = persistedHistory,
            currentBoards = { persistedBoards },
            currentNavigationState = { navigationState },
            setNavigationState = updateNavigationState,
            updateBoards = stateStore::updateBoards,
            preferenceMutations = preferenceMutations,
            historyMutations = historyMutations,
            preferencesStateInputs = FutachaScreenPreferencesStateInputs(
                appVersion = observedRuntimeState.appVersion,
                isUpdateCheckEnabled = observedRuntimeState.isUpdateCheckEnabled,
                isBackgroundRefreshEnabled = observedRuntimeState.isBackgroundRefreshEnabled,
                isWatchAlertEnabled = observedRuntimeState.isWatchAlertEnabled,
                isLightweightModeEnabled = shouldUseLightweightMode,
                isThreadSummaryModeEnabled = observedRuntimeState.isThreadSummaryModeEnabled,
                isAiPostFilterEnabled = observedRuntimeState.isAiPostFilterEnabled,
                isAiCommandEnabled = observedRuntimeState.isAiCommandEnabled,
                isAppLockEnabled = observedRuntimeState.appLockPasswordHash != null,
                aiAvailability = observedRuntimeState.aiAvailability,
                manualSaveDirectory = observedRuntimeState.manualSaveDirectory,
                manualSaveLocation = observedRuntimeState.manualSaveLocation,
                resolvedManualSaveDirectory = observedRuntimeState.resolvedManualSaveDirectory,
                attachmentPickerPreference = observedRuntimeState.attachmentPickerPreference,
                saveDirectorySelection = observedRuntimeState.saveDirectorySelection,
                threadGalleryTapAction = observedRuntimeState.threadGalleryTapAction,
                threadGalleryThumbnailMode = observedRuntimeState.threadGalleryThumbnailMode,
                themeMode = observedRuntimeState.themeMode,
                themePalette = observedRuntimeState.themePalette,
                appIconVariant = observedRuntimeState.appIconVariant,
                threadDisplayMode = observedRuntimeState.threadDisplayMode,
                threadBodyTextSize = observedRuntimeState.threadBodyTextSize,
                threadPostImageSize = observedRuntimeState.threadPostImageSize,
                isCompactThreadHeaderEnabled = observedRuntimeState.isCompactThreadHeaderEnabled,
                catalogFetchRows = observedRuntimeState.catalogFetchRows,
                preferredFileManagerPackage = observedRuntimeState.preferredFileManager?.packageName,
                preferredFileManagerLabel = observedRuntimeState.preferredFileManager?.label,
                threadMenuEntries = observedRuntimeState.threadMenuEntries,
                catalogNavEntries = observedRuntimeState.catalogNavEntries
            ),
            onOpenSaveDirectoryPicker = directoryPickerLauncher,
            onHistoryRefresh = refreshHistoryEntries,
            onHistoryExport = {
                exportAllFutachaHistoryArchive(
                    stateStore = stateStore,
                    fileSystem = fileSystem,
                    sources = historyArchiveSources,
                    appVersion = observedRuntimeState.appVersion,
                    reportFailedCopies = true
                )
            },
            onHistoryExportThenClear = {
                // The export and the clear after it run on lasting work: leaving the screen never stops them half way.
                historyLastingWork.async {
                    exportAllFutachaHistoryArchiveThenClear(
                        stateStore = stateStore,
                        fileSystem = fileSystem,
                        sources = historyArchiveSources,
                        appVersion = observedRuntimeState.appVersion,
                        clearHistory = { manifest ->
                            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                                val removed = stateStore.clearHistoryIf { isHistoryCoveredByArchive(it, manifest) }
                                    ?: return@withContext false
                                when (
                                    val cleared = dismissHistoryEntries(
                                        stateStore, effectiveAutoSavedThreadRepository, importedHistoryRepository,
                                        compatibilityStore, removed, removeFromState = false,
                                    )
                                ) {
                                    // The rows were removed above (removeFromState = false): never "not written" here.
                                    HistoryDeletion.Done, HistoryDeletion.NotWritten -> Unit
                                    is HistoryDeletion.SavedCopiesLeft -> {
                                        cleared.failures.forEach {
                                            Logger.e(FUTACHA_APP_BINDINGS_TAG, "Failed to clear archived threads", it)
                                        }
                                        sharedNotices?.tell(HISTORY_DELETION_COPIES_LEFT_MESSAGE)
                                    }
                                }
                                historyRefresher.clearSkippedThreads()
                                true
                            }
                        }
                    )
                }.await()
            },
            onHistoryExportSelected = { selectedEntries ->
                exportSelectedFutachaHistoryArchive(
                    stateStore = stateStore,
                    fileSystem = fileSystem,
                    sources = historyArchiveSources,
                    appVersion = observedRuntimeState.appVersion,
                    selectedEntries = selectedEntries,
                    reportFailedCopies = true
                )
            },
            onHistoryLoadImportPreview = {
                loadLatestFutachaHistoryArchivePreview(
                    stateStore = stateStore,
                    fileSystem = fileSystem,
                    pick = historyImportPick
                )
            },
            onHistoryImport = {
                importLatestFutachaHistoryArchive(
                    stateStore = stateStore,
                    fileSystem = fileSystem,
                    destinationRepository = importedHistoryRepository
                )
            },
            onHistoryImportSelected = { selectedSnapshotIds ->
                importLatestFutachaHistoryArchive(
                    stateStore = stateStore,
                    fileSystem = fileSystem,
                    destinationRepository = importedHistoryRepository,
                    selectedSnapshotIds = selectedSnapshotIds,
                    archiveDirectory = historyImportPick.previewedArchiveDirectory
                )
            },
            onUnregisteredBoard = onUnregisteredBoard
        )
    )
    return remember(screenBindings) {
        FutachaBindingsRuntimeState(
            screenBindings = screenBindings
        )
    }
}
