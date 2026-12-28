package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.util.launchAnswering
import com.valoser.futacha.shared.classic.removeDuplicateBoardSummaries
import com.valoser.futacha.shared.site.upgradeOfficialFutabaHttpUrl
import com.valoser.futacha.shared.media.MediaFeatureSettings
import com.valoser.futacha.shared.media.MediaFeatureSettingsKeptException
import com.valoser.futacha.shared.media.MediaFeatureSettingsRead
import com.valoser.futacha.shared.model.AppIconVariant
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogDisplayStyle
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.ThemeMode
import com.valoser.futacha.shared.model.ThemePalette
import com.valoser.futacha.shared.model.ThreadBodyTextSize
import com.valoser.futacha.shared.model.ThreadDisplayMode
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadGalleryTapAction
import com.valoser.futacha.shared.model.ThreadGalleryThumbnailMode
import com.valoser.futacha.shared.model.ThreadPostImageSize
import com.valoser.futacha.shared.model.ThreadMenuEntryConfig
import com.valoser.futacha.shared.model.ThreadMenuItemConfig
import com.valoser.futacha.shared.model.ThreadSettingsMenuItemConfig
import com.valoser.futacha.shared.model.CatalogNavEntryConfig
import com.valoser.futacha.shared.model.defaultCatalogNavEntries
import com.valoser.futacha.shared.model.normalizeCatalogNavEntries
import com.valoser.futacha.shared.model.defaultThreadMenuConfig
import com.valoser.futacha.shared.model.defaultThreadMenuEntries
import com.valoser.futacha.shared.model.defaultThreadSettingsMenuConfig
import com.valoser.futacha.shared.model.normalizeThreadMenuEntries
import com.valoser.futacha.shared.model.normalizeThreadMenuConfig
import com.valoser.futacha.shared.model.normalizeThreadSettingsMenuConfig
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.endingQuietlyOnFailure
import com.valoser.futacha.shared.util.PreferredFileManager
import com.valoser.futacha.shared.util.SaveDirectorySelection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.valoser.futacha.shared.util.finishOnceAsked
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.time.ExperimentalTime
import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.datastore.preferences.preferencesDataStoreFile
import com.valoser.futacha.shared.util.DEFAULT_MANUAL_SAVE_ROOT
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retryWhen
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Central state store for shared preferences, boards, and thread history.
 * Large helper types and persistence utilities live in sibling support files.
 */

@OptIn(ExperimentalTime::class)
@MustUseReturnValues
class AppStateStore internal constructor(
    private val storage: PlatformStateStorage,
    private val historyFileStore: AppStateHistoryStore? = null,
    private val json: Json = Json {
        ignoreUnknownKeys = true
    },
    scrollDebounceDelayMillis: Long = SCROLL_DEBOUNCE_DELAY_MS,
    /** Cleans up storage of entries the history size limit dropped; runs off the history write. */
    private val onHistoryEntriesTrimmed: (suspend (List<ThreadHistoryEntry>) -> Unit)? = null,
    /** Keeps history deletions across restarts; beside the split history store when there is one. */
    historyTombstonePersistence: AppStateHistoryTombstonePersistence? = historyFileStore?.tombstonePersistence(),
    /** Drops the app lock's biometric Keystore key; called only by [clearAppLockPassword]. */
    private val deleteAppLockBiometricKey: () -> Unit = ::deleteAppLockBiometricKeystoreEntry,
    /** P12-15 / R-5 / S-3: after all history was cleared, the copies of the user's data that still hold it go. */
    private val onAllHistoryCleared: (suspend () -> Unit)? = null,
    /**
     * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §4): where the board list is kept, chosen once after the user's database
     * opened ([startBoardStoreChoice]). Null (unit tests, no app context): today's DataStore.
     */
    private val boardStore: AppStateBoardStore? = null,
    /**
     * 12-S7 (docs/archive/v2-phase13-design-12-S7.md 6-1): where としあき(仮)'s history is kept, chosen once after the board
     * store's choice ([startBoardStoreChoice]). Null (unit tests, no app context): today's sync.
     */
    private val historyRouteChoice: (suspend () -> com.valoser.futacha.shared.state.room.compat.HistoryRoute)? = null,
    /** The history deletions' wall clock (tests move it past their retention). */
    historyNowMillis: () -> Long = { kotlin.time.Clock.System.now().toEpochMilliseconds() },
) {
    private val observationScope = CoroutineScope(SupervisorJob() + AppDispatchers.io)
    /** A read that fails is logged and told through [lastStorageError]; the sharing stops, and reads again when watched again. */
    private fun <T> Flow<T>.shared(): Flow<T> =
        endingQuietlyOnFailure(TAG, "A watched setting") { failure ->
            _lastStorageError.value = StorageError("observe", failure.message ?: failure::class.simpleName.orEmpty(),
                kotlin.time.Clock.System.now().toEpochMilliseconds())
            tellFailure(OBSERVED_DATA_NOT_READ_MESSAGE)
        }.flowOn(AppDispatchers.io).shareIn(observationScope, SharingStarted.WhileSubscribed(0, 0), replay = 1)

    fun close() { observationScope.cancel() }

    // FIX: 複数のMutexを使用する際のデッドロック防止ガイドライン
    // - 各Mutexは独立したデータを保護しており、ネストしたロックは避けること
    // - history 用のロックは historyCoordinator に閉じ込め、store 本体では
    //   boards / scroll / catalogMode / selfPostIdentifiers を個別に扱う
    private val mediaFeatureSettingsMutex = Mutex()
    private val boardsMutex = Mutex()
    private val scrollPositionMutex = Mutex() // FIX: スクロール専用Mutex
    private val catalogModeMutex = Mutex()
    private val selfPostIdentifiersMutex = Mutex()
    private val boardWatchWordsMutex = Mutex()
    // Serializes read-modify-write edits of the NG / watch word lists so that
    // two quick edits computed from the same (stale) UI snapshot cannot drop
    // one another.  Only ever taken before boardWatchWordsMutex, never inside it.
    private val wordListEditMutex = Mutex()
    private val selfPostIdentifierMapSerializer = MapSerializer(String.serializer(), ListSerializer(String.serializer()))
    private val stringListMapSerializer = MapSerializer(String.serializer(), ListSerializer(String.serializer()))
    private val stringListSerializer = ListSerializer(String.serializer())
    private val threadMenuConfigSerializer = ListSerializer(ThreadMenuItemConfig.serializer())
    private val threadSettingsMenuConfigSerializer = ListSerializer(ThreadSettingsMenuItemConfig.serializer())
    private val threadMenuEntriesSerializer = ListSerializer(ThreadMenuEntryConfig.serializer())
    private val catalogNavEntriesSerializer = ListSerializer(CatalogNavEntryConfig.serializer())

    private val preferenceFlows = buildAppStatePreferenceFlows(
        storage = storage,
        json = json,
        stringListSerializer = stringListSerializer,
        stringListMapSerializer = stringListMapSerializer,
        selfPostIdentifierMapSerializer = selfPostIdentifierMapSerializer,
        threadMenuConfigSerializer = threadMenuConfigSerializer,
        threadSettingsMenuConfigSerializer = threadSettingsMenuConfigSerializer,
        threadMenuEntriesSerializer = threadMenuEntriesSerializer,
        catalogNavEntriesSerializer = catalogNavEntriesSerializer,
        selfIdentifierMaxEntries = SELF_IDENTIFIER_MAX_ENTRIES
    )
    private val preferenceSnapshotCoordinator = AppStatePreferenceSnapshotCoordinator(
        storage = storage,
        json = json,
        catalogModeMutex = catalogModeMutex,
        selfPostIdentifiersMutex = selfPostIdentifiersMutex,
        boardWatchWordsMutex = boardWatchWordsMutex,
        selfPostIdentifierMapSerializer = selfPostIdentifierMapSerializer,
        stringListMapSerializer = stringListMapSerializer,
        tag = TAG,
        rethrowIfCancellation = ::rethrowIfCancellation
    )
    private val historyCoordinator = AppStateHistoryCoordinator(
        storage = storage,
        historyFileStore = historyFileStore,
        json = json,
        tag = TAG,
        rethrowIfCancellation = ::rethrowIfCancellation,
        onEntriesTrimmed = { trimmed ->
            onHistoryEntriesTrimmed?.let { cleanup ->
                observationScope.launch {
                    try {
                        cleanup(trimmed)
                    } catch (error: Exception) {
                        rethrowIfCancellation(error)
                        Logger.w(TAG, "Failed to clean up storage of trimmed history: ${error.message}")
                    }
                }
            }
        }
    )
    private val scrollPersistenceCoordinator = AppStateHistoryScrollPersistenceCoordinator(
        debounceDelayMillis = scrollDebounceDelayMillis,
        buildScrollKey = { request ->
            buildHistoryScrollJobKey(request.threadId, request.boardId, request.boardUrl)
        },
        performImmediateUpdate = ::performHistoryScrollPositionImmediateUpdate
    )

    // Error propagation
    private val _lastStorageError = MutableStateFlow<StorageError?>(null)
    val lastStorageError: StateFlow<StorageError?> = _lastStorageError.asStateFlow()

    private val failuresTold = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val _failureToTell = MutableStateFlow<String?>(null)

    /**
     * A failure no answer carries (the work ran by itself), in the words to show. The app shows it in every mode and then
     * says so with [failureWasTold]. [lastStorageError] is a record for the caller and the tests: no screen shows it, so a
     * failure left only there reached nobody.
     */
    val failureToTell: StateFlow<String?> = _failureToTell.asStateFlow()

    /** Shows [message] once in this process (the same reading fails again at every screen). */
    fun tellFailure(message: String) {
        if (failuresTold.add(message)) _failureToTell.value = message
    }

    fun failureWasTold(message: String) {
        val _ = _failureToTell.compareAndSet(message, null)
    }

    companion object {
        private const val TAG = "AppStateStore"
        internal const val OBSERVED_DATA_NOT_READ_MESSAGE = "保存データの一部を読み込めませんでした。表示が古いことがあります"
        internal const val BOARDS_NOT_READ_MESSAGE = "板の一覧を読み込めませんでした。アプリを開き直してください"
        internal const val BOARDS_NOT_WRITTEN_MESSAGE = "板の一覧の変更を保存できませんでした"
        internal const val HISTORY_NOT_READ_MESSAGE = "履歴を読み込めませんでした。アプリを開き直してください"
        private const val SCROLL_DEBOUNCE_DELAY_MS = 2_000L
        private const val SELF_IDENTIFIER_MAX_ENTRIES = 20
        private const val SELF_POST_KEY_DELIMITER = "::"
    }

    private val storageMutationHandler = AppStateStorageMutationHandler(
        tag = TAG,
        lastStorageError = _lastStorageError,
        rethrowIfCancellation = ::rethrowIfCancellation
    )
    private val boardsCoordinator = AppStateBoardsCoordinator(
        storage = storage,
        json = json,
        boardsMutex = boardsMutex,
        runStorageMutation = ::runStorageMutation,
        tag = TAG
    )
    internal val historyOperations = AppStateHistoryOperations(
        tag = TAG,
        historyCoordinator = historyCoordinator,
        scrollPersistenceCoordinator = scrollPersistenceCoordinator,
        tombstonePersistence = historyTombstonePersistence,
        nowMillis = historyNowMillis,
    )

    suspend fun setScrollDebounceScope(scope: CoroutineScope) = setScrollDebounceScopeInternal(scope)

    private suspend fun setScrollDebounceScopeInternal(scope: CoroutineScope) {
        scrollPersistenceCoordinator.setScope(scope)
    }

    private val dataStoreBoards: Flow<List<BoardSummary>> = buildAppStateBoardsFlow(
        storage = storage,
        json = json,
        tag = TAG
    )

    /**
     * 12-S6 (design §4): the chosen store's list. While the choice could not be made ([AppStateBoardRoute.Unavailable])
     * nothing is emitted: an empty list would be taken for the person's (the futaber favourites' pruning, a pass).
     */
    val boards: Flow<List<BoardSummary>> = if (boardStore == null) dataStoreBoards else flow {
        when (val route = boardStore.route()) {
            AppStateBoardRoute.DataStore -> emitAll(dataStoreBoards)
            is AppStateBoardRoute.Table -> emitAll(route.table.boards)
            is AppStateBoardRoute.Unavailable -> awaitCancellation()
        }
    }
    val observedBoards: Flow<List<BoardSummary>> = boards.shared()

    /**
     * The boards as they are now, for work that needs an answer. Fails when they cannot be read this start, where
     * [boards] gives nothing: a one-shot read of it waited for ever (a watch run kept its lock, a mode switch never ended).
     */
    suspend fun readBoards(): List<BoardSummary> {
        (boardStore?.route() as? AppStateBoardRoute.Unavailable)?.let { unavailable ->
            throw java.io.IOException(BOARDS_NOT_READ_MESSAGE, unavailable.reason)
        }
        return boards.first()
    }

    /** Whether a stored list is there that does not decode ([boards] is then empty, and says nothing of the person's boards). */
    suspend fun storedBoardsUnreadable(): Boolean {
        if (boardRoute() != AppStateBoardRoute.DataStore) return false
        val raw = storage.boardsJson.first() ?: return false
        return kotlinx.coroutines.withContext(AppDispatchers.parsing) { decodeAppStateBoardsResult(raw, json) }.isFailure
    }

    private val dataStoreBoardsExplicitlyEmpty: Flow<Boolean> = storage.boardsJson.map { raw ->
        raw?.trim()?.let { value -> value.length <= 32 && value.filterNot(Char::isWhitespace) == "[]" } == true
    }.distinctUntilChanged()

    /** A successfully persisted empty list, rather than the UI's unloaded / unreadable empty placeholder. */
    val boardsExplicitlyEmpty: Flow<Boolean> = if (boardStore == null) dataStoreBoardsExplicitlyEmpty else flow {
        when (val route = boardStore.route()) {
            AppStateBoardRoute.DataStore -> emitAll(dataStoreBoardsExplicitlyEmpty)
            is AppStateBoardRoute.Table -> emitAll(route.table.explicitlyEmpty)
            is AppStateBoardRoute.Unavailable -> awaitCancellation()
        }
    }

    private val boardStoreStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    private val historyRouteDecided = kotlinx.coroutines.CompletableDeferred<com.valoser.futacha.shared.state.room.compat.HistoryRoute>()

    /**
     * 12-S6 (design §4): starts the board store's choice (the app after the gate; a test that made the store itself).
     * Once chosen, the table's refused pass writes and an undecided choice are told through [lastStorageError].
     */
    fun startBoardStoreChoice() {
        val store = boardStore ?: return
        if (!boardStoreStarted.compareAndSet(false, true)) return
        store.start(observationScope)
        observationScope.launch {
            val route = store.route()
            // 12-S7 (design 6-1): after the boards' choice, as its order says; told once when it cannot be made.
            historyRouteChoice?.let { choose ->
                // Answered however it ends (a cancel of the store's scope too): a waiter is never kept for ever.
                val _ = observationScope.launchAnswering(historyRouteDecided) { choose() }
                observationScope.launch {
                    val history = historyRouteOrUnavailable()
                    if (history is com.valoser.futacha.shared.state.room.compat.HistoryRoute.Unavailable) {
                        runStorageMutation("history", { "Where the history is could not be decided this start" }) { throw history.reason }
                        tellFailure(HISTORY_NOT_READ_MESSAGE)
                    }
                }
            }
            when (route) {
                AppStateBoardRoute.DataStore -> Unit
                is AppStateBoardRoute.Table -> route.table.writeFailures.collect { failure ->
                    runStorageMutation("updateBoards", { "A board pass could not write the boards" }) { throw failure }
                    tellFailure(BOARDS_NOT_WRITTEN_MESSAGE)
                }
                is AppStateBoardRoute.Unavailable -> {
                    runStorageMutation("boards", { "The boards could not be read this start" }) { throw route.reason }
                    tellFailure(BOARDS_NOT_READ_MESSAGE)
                }
            }
        }
    }

    /** 12-S6: where the board list is kept in this process (waits for the choice). DataStore without a board store. */
    suspend fun boardRoute(): AppStateBoardRoute = boardStore?.route() ?: AppStateBoardRoute.DataStore

    /**
     * 12-S7 (design 6-1): where としあき(仮)'s history is kept in this process (waits for the choice, which starts with
     * the board store's). Today's sync without a choice (unit tests that made the store themselves).
     */
    suspend fun historyRoute(): com.valoser.futacha.shared.state.room.compat.HistoryRoute =
        if (historyRouteChoice == null || boardStore == null) com.valoser.futacha.shared.state.room.compat.HistoryRoute.Sync
        else historyRouteOrUnavailable()

    /** The history's choice, or unavailable when the choice ended without one (its scope cancelled, a failure). */
    private suspend fun historyRouteOrUnavailable(): com.valoser.futacha.shared.state.room.compat.HistoryRoute = try {
        historyRouteDecided.await()
    } catch (notGiven: com.valoser.futacha.shared.util.AnswerNotGivenException) {
        com.valoser.futacha.shared.state.room.compat.HistoryRoute.Unavailable(notGiven)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // the choice failed: unavailable this start
        com.valoser.futacha.shared.state.room.compat.HistoryRoute.Unavailable(failure)
    }

    // Any read failure, not only an unavailable store (audit 2026-12-08 S03-03): an SQLite error or an unreadable
    // row ended this flow, and the shared observation's scope has no handler, so the process went down.
    @Suppress("TooGenericExceptionCaught")
    private val persistedHistory: Flow<List<ThreadHistoryEntry>> =
        if (historyFileStore != null) {
            merge(
                historyFileStore.changes.map { Unit },
                storage.historyJson.map { Unit }
            )
                .map {
                    var failing = 0L
                    var read: List<ThreadHistoryEntry>? = null
                    while (read == null) {
                        read = try {
                            historyFileStore.readHistorySnapshot(
                                clearLegacyHistoryJson = { storage.updateHistoryJson("[]") }
                            ) {
                                storage.historyJson.first()
                            }
                        } catch (error: Exception) {
                            if (error is kotlinx.coroutines.CancellationException) throw error
                            // An unavailable read is not a loaded empty history: subscribers keep waiting (or keep what
                            // they show), and it is read again on its own. Waiting for the next change of the history
                            // left a screen loading until the app was started again, when one read failed at the start.
                            failing++
                            if (failing == 1L) Logger.e(TAG, "Failed to observe saved history; still trying", error)
                            null
                        }
                        if (read == null) kotlinx.coroutines.delay(historyReadBackoffMillis(failing))
                    }
                    read
                }
                .distinctUntilChanged()
        } else {
            storage.historyJson
                .distinctUntilChanged()
                .map { stored ->
                    if (stored == null) {
                        emptyList()
                    } else {
                        withContext(AppDispatchers.parsing) {
                            decodeAppStateHistory(stored, json, TAG)
                        }
                    }
                }
        }

    val history: Flow<List<ThreadHistoryEntry>> = combine(
        persistedHistory,
        preferenceFlows.selfPostIdentifierMapFlow
    ) { historyEntries, selfPostMap ->
        applyPersistedSelfPostFlags(historyEntries, selfPostMap)
    }.distinctUntilChanged().flowOn(AppDispatchers.io)
    val observedHistory: Flow<List<ThreadHistoryEntry>> = history.shared()

    /** For actions: an unavailable store fails promptly instead of waiting for a flow that cannot publish a row. */
    suspend fun readHistory(): List<ThreadHistoryEntry> = withContext(AppDispatchers.io) {
        val entries = if (historyFileStore != null) historyFileStore.readHistorySnapshot(
            clearLegacyHistoryJson = { storage.updateHistoryJson("[]") }
        ) { storage.historyJson.first() }
        else storage.historyJson.first()?.let { decodeAppStateHistory(it, json, TAG) }.orEmpty()
        applyPersistedSelfPostFlags(entries, preferenceFlows.selfPostIdentifierMapFlow.first())
    }

    val mediaFeatureSettings: Flow<MediaFeatureSettings> = storage.mediaFeatureSettingsJson
        .map(MediaFeatureSettings::decode).distinctUntilChanged()

    /**
     * Changes the media settings. Settings stored by another version are kept as they are: the change throws
     * [MediaFeatureSettingsKeptException] (the switches tell "設定を保存できませんでした", as for a failed write).
     */
    suspend fun updateMediaFeatureSettings(change: (MediaFeatureSettings) -> MediaFeatureSettings): Unit = finishOnceAsked {
        mediaFeatureSettingsMutex.withLock {
            val previous = when (val read = MediaFeatureSettings.read(storage.mediaFeatureSettingsJson.first())) {
                MediaFeatureSettingsRead.NothingReadable -> MediaFeatureSettings.Disabled
                is MediaFeatureSettingsRead.Readable -> read.shown
                MediaFeatureSettingsRead.OtherFormat -> throw MediaFeatureSettingsKeptException()
            }
            storage.updateMediaFeatureSettingsJson(MediaFeatureSettings.encode(change(previous)))
        }
    }

    val isPrivacyFilterEnabled: Flow<Boolean> = storage.privacyFilterEnabled
    val isBackgroundRefreshEnabled: Flow<Boolean> = storage.backgroundRefreshEnabled
    val isUpdateCheckEnabled: Flow<Boolean> = storage.updateCheckEnabled
    val isWatchAlertEnabled: Flow<Boolean> = storage.watchAlertEnabled
    val hasShownPostingNotice: Flow<Boolean> = storage.hasShownPostingNotice
    val isPastThreadSearchNoticeHidden: Flow<Boolean> = storage.pastThreadSearchNoticeHidden
    val isLightweightModeEnabled: Flow<Boolean> = storage.lightweightModeEnabled
    val isThreadSummaryModeEnabled: Flow<Boolean> = storage.threadSummaryModeEnabled
    val isAiPostFilterEnabled: Flow<Boolean> = storage.aiPostFilterEnabled
    val isAiCommandEnabled: Flow<Boolean> = storage.aiCommandEnabled
    val appLockPasswordHash: Flow<String?> = preferenceFlows.appLockPasswordHash

    /**
     * Manual save directory as string (legacy support).
     */
    val manualSaveDirectory: Flow<String> = preferenceFlows.manualSaveDirectory

    /**
     * Manual save location as SaveLocation (supports paths, content URIs, and bookmarks).
     * Legacy string paths are automatically converted via SaveLocation.fromString().
     */
    val manualSaveLocation: Flow<SaveLocation> = preferenceFlows.manualSaveLocation

    val attachmentPickerPreference: Flow<AttachmentPickerPreference> = preferenceFlows.attachmentPickerPreference
    val saveDirectorySelection: Flow<SaveDirectorySelection> = preferenceFlows.saveDirectorySelection
    val threadGalleryTapAction: Flow<ThreadGalleryTapAction> = preferenceFlows.threadGalleryTapAction
    val threadGalleryThumbnailMode: Flow<ThreadGalleryThumbnailMode> = preferenceFlows.threadGalleryThumbnailMode
    val themeMode: Flow<ThemeMode> = preferenceFlows.themeMode
    val themePalette: Flow<ThemePalette> = preferenceFlows.themePalette
    val appIconVariant: Flow<AppIconVariant> = preferenceFlows.appIconVariant
    val threadDisplayMode: Flow<ThreadDisplayMode> = preferenceFlows.threadDisplayMode
    val threadBodyTextSize: Flow<ThreadBodyTextSize> = preferenceFlows.threadBodyTextSize
    val threadPostImageSize: Flow<ThreadPostImageSize> = preferenceFlows.threadPostImageSize
    val isCompactThreadHeaderEnabled: Flow<Boolean> = storage.compactThreadHeaderEnabled
    val lastUsedDeleteKey: Flow<String> = preferenceFlows.lastUsedDeleteKey

    val catalogModes: Flow<Map<String, CatalogMode>> = preferenceFlows.catalogModes
    val catalogDisplayStyle: Flow<CatalogDisplayStyle> = preferenceFlows.catalogDisplayStyle
    val catalogGridColumns: Flow<Int> = preferenceFlows.catalogGridColumns
    val catalogFetchRows: Flow<Int> = preferenceFlows.catalogFetchRows
    val ngHeaders: Flow<List<String>> = preferenceFlows.ngHeaders
    val ngWords: Flow<List<String>> = preferenceFlows.ngWords
    val catalogNgWords: Flow<List<String>> = preferenceFlows.catalogNgWords
    val watchWords: Flow<List<String>> = preferenceFlows.watchWords
    val boardWatchWords: Flow<Map<String, List<String>>> = preferenceFlows.boardWatchWords
    private val selfPostIdentifierMapFlow: Flow<Map<String, List<String>>> = preferenceFlows.selfPostIdentifierMapFlow
    val selfPostIdentifiersByThread: Flow<Map<String, List<String>>> = selfPostIdentifierMapFlow
    val selfPostIdentifiers: Flow<List<String>> = preferenceFlows.selfPostIdentifiers
    private val preferredFileManagerFlow: Flow<PreferredFileManager?> = preferenceFlows.preferredFileManagerFlow
    // UI observation is shared; authoritative mutation reads above remain fresh.
    val observedCatalogModes = catalogModes.shared()
    val observedCatalogDisplayStyle = catalogDisplayStyle.shared()
    val observedCatalogGridColumns = catalogGridColumns.shared()
    val observedNgHeaders = ngHeaders.shared()
    val observedNgWords = ngWords.shared()
    val observedCatalogNgWords = catalogNgWords.shared()
    val observedWatchWords = watchWords.shared()
    val observedBoardWatchWords = boardWatchWords.shared()
    val observedLastUsedDeleteKey = lastUsedDeleteKey.shared()
    val observedSelfPostIdentifiersByThread = selfPostIdentifiersByThread.shared()

    val threadMenuConfig: Flow<List<ThreadMenuItemConfig>> = preferenceFlows.threadMenuConfig
    val threadSettingsMenuConfig: Flow<List<ThreadSettingsMenuItemConfig>> = preferenceFlows.threadSettingsMenuConfig
    val threadMenuEntries: Flow<List<ThreadMenuEntryConfig>> = preferenceFlows.threadMenuEntries
    val catalogNavEntries: Flow<List<CatalogNavEntryConfig>> = preferenceFlows.catalogNavEntries
    private val preferenceOperations = AppStatePreferenceOperations(
        storage = storage,
        json = json,
        stringListSerializer = stringListSerializer,
        stringListMapSerializer = stringListMapSerializer,
        threadMenuConfigSerializer = threadMenuConfigSerializer,
        threadSettingsMenuConfigSerializer = threadSettingsMenuConfigSerializer,
        threadMenuEntriesSerializer = threadMenuEntriesSerializer,
        catalogNavEntriesSerializer = catalogNavEntriesSerializer,
        preferredFileManagerFlow = preferredFileManagerFlow,
        selfIdentifierMaxEntries = SELF_POST_THREAD_IDENTIFIER_MAX_ENTRIES,
        tag = TAG,
        rethrowIfCancellation = ::rethrowIfCancellation,
        mutateCatalogModeMap = preferenceSnapshotCoordinator::mutateCatalogModeMap,
        mutateSelfPostIdentifierMap = preferenceSnapshotCoordinator::mutateSelfPostIdentifierMap,
        mutateBoardWatchWordMap = preferenceSnapshotCoordinator::mutateBoardWatchWordMap
    )

    /**
     * Saves [boards]. A failure is recorded in [lastStorageError] and not thrown, as before; the result says whether the
     * boards were saved, for a caller that must not report success (or go on to what depends on the boards) when not.
     */
    suspend fun setBoards(boards: List<BoardSummary>): Boolean = finishOnceAsked {
        when (val route = boardRoute()) {
            AppStateBoardRoute.DataStore -> boardsCoordinator.setBoards(boards)
            is AppStateBoardRoute.Table ->
                runReportedMutation("setBoards", { "Failed to save ${boards.size} boards" }) { route.table.set(boards) }
            is AppStateBoardRoute.Unavailable ->
                runReportedMutation("setBoards", { "Failed to save ${boards.size} boards" }) { throw IllegalStateException("The boards are not available this start", route.reason) }
        }
    }

    /** As [setBoards]: true when the change was saved, or when [transform] changed nothing. */
    suspend fun updateBoards(
        transform: (List<BoardSummary>) -> List<BoardSummary>
    ): Boolean = finishOnceAsked {
        when (val route = boardRoute()) {
            AppStateBoardRoute.DataStore -> boardsCoordinator.updateBoards(transform)
            is AppStateBoardRoute.Table ->
                runReportedMutation("updateBoards", { "Failed to update boards" }) { route.table.update(transform) }
            is AppStateBoardRoute.Unavailable ->
                runReportedMutation("updateBoards", { "Failed to update boards" }) { throw IllegalStateException("The boards are not available this start", route.reason) }
        }
    }

    /** Throws when the history was not written, told through [lastStorageError] too (as before 2026-12-15). */
    suspend fun setHistory(history: List<ThreadHistoryEntry>): Unit = finishOnceAsked {
        val failure = historyOperations.setHistory(history).failure() ?: return@finishOnceAsked
        runStorageMutation("setHistory", { "Failed to save history with ${history.size} entries" }, rethrowOnFailure = true) {
            throw failure
        }
    }

    /** See [AppStateHistoryOperations.beginHistoryImport]. */
    suspend fun beginHistoryImport(): HistoryImportTicket = finishOnceAsked { historyOperations.beginHistoryImport() }

    suspend fun mergeImportedHistory(
        imported: Collection<ThreadHistoryEntry>,
        ticket: HistoryImportTicket
    ): HistoryArchiveImportMergeResult = finishOnceAsked { historyOperations.mergeImportedHistory(imported, ticket) }

    suspend fun endHistoryImport(ticket: HistoryImportTicket) = finishOnceAsked {
        historyOperations.endHistoryImport(ticket)
    }

    /**
     * Whether the history was cleared. A failure other than a cancellation is told through [lastStorageError], not
     * thrown (audit 2026-12-08 S03-02); [clearHistoryIf] still throws for the callers that must know.
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun clearHistory(): Boolean = finishOnceAsked {
        // What follows a clear (the copies holding history) runs only once the history was cleared: before 2026-12-15
        // a history that could not be read was told as cleared, and the copies went while the rows stayed.
        if (!reported("clearHistory", { "Failed to clear the history" }, historyOperations.clearHistory())) return@finishOnceAsked false
        return@finishOnceAsked runReportedMutation("clearHistory", { "Failed to clear the history" }) { onAllHistoryCleared?.invoke() }
    }

    /** The rows removed, null when [covered] said no. Throws when the history could not be read or written. */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    internal suspend fun clearHistoryIf(covered: (List<ThreadHistoryEntry>) -> Boolean): List<ThreadHistoryEntry>? = finishOnceAsked {
        val removed = when (val change = historyOperations.clearHistoryIf(covered)) {
            is HistoryChange.Committed -> change.result
            is HistoryChange.Unchanged -> change.result
            is HistoryChange.Unavailable -> throw AppStateHistoryUnavailableException(change.reason)
            is HistoryChange.Refused -> throw change.reason
        }
        if (removed != null) onAllHistoryCleared?.invoke()
        return@finishOnceAsked removed
    }

    /**
     * An automatic change of the history. A refused write is thrown (as before); a history that cannot be read now is
     * logged and left as it is (the next change tries again).
     */
    suspend fun updateHistory(
        transform: (List<ThreadHistoryEntry>) -> List<ThreadHistoryEntry>
    ) = finishOnceAsked { historyOperations.updateHistory(transform).throwIfRefused() }

    /**
     * Whether [change] left the history as asked. When not, the reason is told through [lastStorageError] (a history
     * change never fails the screen that made it).
     */
    private suspend fun reported(operation: String, failureMessage: () -> String, change: HistoryChange<*>): Boolean {
        val failure = change.failure() ?: return true
        runStorageMutation(operation, failureMessage) { throw failure }
        return false
    }

    /** A refused write thrown, as the history's automatic changes always did; an unreadable history logged only. */
    private fun HistoryChange<*>.throwIfRefused() {
        when (this) {
            is HistoryChange.Committed -> Unit
            is HistoryChange.Unchanged -> Unit
            is HistoryChange.Unavailable -> Logger.w(TAG, "History left as it is: it cannot be read now (${reason.message})")
            is HistoryChange.Refused -> throw reason
        }
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setBackgroundRefreshEnabled(enabled: Boolean): Boolean = finishOnceAsked {
        preferenceOperations.setBackgroundRefreshEnabled(enabled)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setUpdateCheckEnabled(enabled: Boolean): Boolean = finishOnceAsked {
        preferenceOperations.setUpdateCheckEnabled(enabled)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setWatchAlertEnabled(enabled: Boolean): Boolean = finishOnceAsked {
        preferenceOperations.setWatchAlertEnabled(enabled)
    }

    suspend fun setHasShownPostingNotice(shown: Boolean): Boolean = finishOnceAsked {
        preferenceOperations.setHasShownPostingNotice(shown)
    }

    suspend fun setPastThreadSearchNoticeHidden(hidden: Boolean): Boolean = finishOnceAsked {
        preferenceOperations.setPastThreadSearchNoticeHidden(hidden)
    }

    suspend fun setLastUsedDeleteKey(deleteKey: String): Boolean = finishOnceAsked {
        preferenceOperations.setLastUsedDeleteKey(deleteKey)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setLightweightModeEnabled(enabled: Boolean): Boolean = finishOnceAsked {
        preferenceOperations.setLightweightModeEnabled(enabled)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setThreadSummaryModeEnabled(enabled: Boolean): Boolean = finishOnceAsked {
        preferenceOperations.setThreadSummaryModeEnabled(enabled)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setAiPostFilterEnabled(enabled: Boolean): Boolean = finishOnceAsked {
        preferenceOperations.setAiPostFilterEnabled(enabled)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setAiCommandEnabled(enabled: Boolean): Boolean = finishOnceAsked {
        preferenceOperations.setAiCommandEnabled(enabled)
    }

    /** Whether the password was kept (audit 2026-12-08 G25). */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setAppLockPassword(password: String): Boolean = finishOnceAsked {
        // Its turn is taken as it is called, before the hashing (finishOnceAsked runs on the caller at once).
        val asked = preferenceOperations.askAppLockChange()
        preferenceOperations.setAppLockPassword(password, asked)
    }

    /**
     * After [password] unlocked a `sha256-v1` [verifiedHash], stores the same password as
     * `pbkdf2-v1` — only if the hash was not changed meanwhile. A failure leaves the old hash
     * (the next unlock tries again) and never fails the unlock.
     */
    suspend fun migrateAppLockPasswordHash(password: String, verifiedHash: String): Boolean = finishOnceAsked {
        preferenceOperations.migrateAppLockPasswordHash(password, verifiedHash)
    }

    /**
     * The only place that drops the biometric key on its own: the explicit clear action. A UI
     * effect watching the lock state could see a transient "no lock" (e.g. defaults after a read
     * failure) and delete a key that is still in use (Phase 9 audit 2).
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun clearAppLockPassword(): Boolean = finishOnceAsked {
        val _ = preferenceOperations.askAppLockChange() // a password still being hashed is not written over this clear
        // A failed write leaves the lock (and its biometrics) on, so its key is kept (audit 3).
        val cleared = preferenceOperations.clearAppLockPassword()
        if (cleared) deleteAppLockBiometricKey()
        cleared
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setManualSaveDirectory(directory: String): Boolean = finishOnceAsked {
        preferenceOperations.setManualSaveDirectory(directory)
    }

    /**
     * Set manual save location using SaveLocation (path, URI, or bookmark).
     * Persists the raw string representation internally.
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setManualSaveLocation(location: SaveLocation): Boolean = finishOnceAsked {
        preferenceOperations.setManualSaveLocation(location)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setAttachmentPickerPreference(preference: AttachmentPickerPreference): Boolean = finishOnceAsked {
        preferenceOperations.setAttachmentPickerPreference(preference)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setSaveDirectorySelection(selection: SaveDirectorySelection): Boolean = finishOnceAsked {
        preferenceOperations.setSaveDirectorySelection(selection)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setThreadGalleryTapAction(action: ThreadGalleryTapAction): Boolean = finishOnceAsked {
        preferenceOperations.setThreadGalleryTapAction(action)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setThreadGalleryThumbnailMode(mode: ThreadGalleryThumbnailMode): Boolean = finishOnceAsked {
        preferenceOperations.setThreadGalleryThumbnailMode(mode)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setThemeMode(mode: ThemeMode): Boolean = finishOnceAsked { preferenceOperations.setThemeMode(mode) }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setThemePalette(palette: ThemePalette): Boolean = finishOnceAsked {
        preferenceOperations.setThemePalette(palette)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setAppIconVariant(variant: AppIconVariant): Boolean = finishOnceAsked {
        preferenceOperations.setAppIconVariant(variant)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setThreadDisplayMode(mode: ThreadDisplayMode): Boolean = finishOnceAsked {
        preferenceOperations.setThreadDisplayMode(mode)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setThreadBodyTextSize(size: ThreadBodyTextSize): Boolean = finishOnceAsked {
        preferenceOperations.setThreadBodyTextSize(size)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setThreadPostImageSize(size: ThreadPostImageSize): Boolean = finishOnceAsked {
        preferenceOperations.setThreadPostImageSize(size)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setCompactThreadHeaderEnabled(enabled: Boolean): Boolean = finishOnceAsked {
        preferenceOperations.setCompactThreadHeaderEnabled(enabled)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setPreferredFileManager(packageName: String?, label: String?): Boolean = finishOnceAsked {
        preferenceOperations.setPreferredFileManager(packageName, label)
    }

    fun getPreferredFileManager(): Flow<PreferredFileManager?> =
        preferenceOperations.getPreferredFileManager()

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setPrivacyFilterEnabled(enabled: Boolean): Boolean = finishOnceAsked {
        preferenceOperations.setPrivacyFilterEnabled(enabled)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setCatalogDisplayStyle(style: CatalogDisplayStyle): Boolean = finishOnceAsked {
        preferenceOperations.setCatalogDisplayStyle(style)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setCatalogGridColumns(columns: Int): Boolean = finishOnceAsked {
        preferenceOperations.setCatalogGridColumns(columns)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setCatalogFetchRows(rows: Int): Boolean = finishOnceAsked { preferenceOperations.setCatalogFetchRows(rows) }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setCatalogMode(boardId: String, mode: CatalogMode): Boolean = finishOnceAsked {
        preferenceOperations.setCatalogMode(boardId, mode)
    }

    /** The board's catalog mode under its shared key ([BoardSettingKeys], D-B1). */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun setCatalogMode(keys: BoardSettingKeys, mode: CatalogMode): Boolean = finishOnceAsked {
        preferenceOperations.setCatalogMode(keys, mode)
    }

    /**
     * The migration of the board-keyed settings (D-B1, stage `boardkeyed-maps-v1`): moves them from the keys earlier
     * versions used to the shared ones ([moves]: earlier key to shared key). Fails when a map cannot be read or
     * written; an unreadable board watch word map is left as it is.
     */
    internal suspend fun moveBoardKeyedSettings(moves: Map<String, String>): Unit = finishOnceAsked {
        if (moves.isEmpty()) return@finishOnceAsked
        wordListEditMutex.withLockOnIo {
            preferenceOperations.moveBoardKeyedSettings(moves, boardWatchWords = storedBoardWatchWordsForEdit() != null)
        }
    }

    // The word lists below are not saved over while the stored one cannot be read (L87): see storedWordListForEdit.
    // A whole list written by set... is for a list that does not start from the stored one (a test, an import). The
    // app's own edits go through update..., which re-applies the edit to the latest stored list under one lock: a list
    // read first and written after lost what changed in between (WordListEditArchitectureTest).
    suspend fun setNgHeaders(headers: List<String>): WordListEdit = finishOnceAsked {
        if (storedWordListForEdit(AppStateWordList.NG_HEADERS) == null) WordListEdit.UNREADABLE
        else WordListEdit.of(preferenceOperations.setNgHeaders(headers))
    }

    suspend fun setNgWords(words: List<String>): WordListEdit = finishOnceAsked {
        if (storedWordListForEdit(AppStateWordList.NG_WORDS) == null) WordListEdit.UNREADABLE
        else WordListEdit.of(preferenceOperations.setNgWords(words))
    }

    suspend fun setCatalogNgWords(words: List<String>): WordListEdit = finishOnceAsked {
        if (storedWordListForEdit(AppStateWordList.CATALOG_NG_WORDS) == null) WordListEdit.UNREADABLE
        else WordListEdit.of(preferenceOperations.setCatalogNgWords(words))
    }

    suspend fun setWatchWords(words: List<String>): WordListEdit = finishOnceAsked {
        if (storedWordListForEdit(AppStateWordList.WATCH_WORDS) == null) WordListEdit.UNREADABLE
        else WordListEdit.of(preferenceOperations.setWatchWords(words))
    }

    suspend fun setBoardWatchWords(boardId: String, words: List<String>): WordListEdit = finishOnceAsked {
        if (storedBoardWatchWordsForEdit() == null) WordListEdit.UNREADABLE
        else WordListEdit.of(preferenceOperations.setBoardWatchWords(boardId, words))
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun clearBoardWatchWordsOverride(boardId: String): WordListEdit = finishOnceAsked {
        if (storedBoardWatchWordsForEdit() == null) WordListEdit.UNREADABLE
        else WordListEdit.of(preferenceOperations.clearBoardWatchWordsOverride(boardId))
    }

    /** The board's own watch words under its shared key ([BoardSettingKeys], D-B1). */
    suspend fun setBoardWatchWords(keys: BoardSettingKeys, words: List<String>): WordListEdit = finishOnceAsked {
        if (storedBoardWatchWordsForEdit() == null) WordListEdit.UNREADABLE
        else WordListEdit.of(preferenceOperations.setBoardWatchWords(keys, words))
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun clearBoardWatchWordsOverride(keys: BoardSettingKeys): WordListEdit = finishOnceAsked {
        if (storedBoardWatchWordsForEdit() == null) WordListEdit.UNREADABLE
        else WordListEdit.of(preferenceOperations.clearBoardWatchWordsOverride(keys))
    }

    /**
     * Atomically re-applies [edit] to the board's own watch words, only when the board has its own (no list of its own is
     * made from the global one): read under either key, written under the shared one.
     */
    suspend fun updateOwnBoardWatchWords(keys: BoardSettingKeys, edit: (List<String>) -> List<String>): WordListEdit = finishOnceAsked {
        wordListEditMutex.withLockOnIo {
            val boardLists = storedBoardWatchWordsForEdit() ?: return@withLockOnIo WordListEdit.UNREADABLE
            // No list of its own: nothing to change, and nothing was refused.
            if (!boardLists.hasBoardSetting(keys)) return@withLockOnIo WordListEdit.SAVED
            WordListEdit.of(preferenceOperations.setBoardWatchWords(keys, edit(boardLists.boardSetting(keys).orEmpty())))
        }
    }

    /**
     * Adds [word] where a watch word of the board [keys] names counts: the common list, and the board's own list when it
     * keeps one (that board does not read the common one). A word already there stays as it is. Answers the first write
     * that did not go through.
     */
    suspend fun addWatchWord(word: String, keys: BoardSettingKeys?): WordListEdit = finishOnceAsked {
        val trimmed = word.trim()
        val added: (List<String>) -> List<String> = { words ->
            if (trimmed.isEmpty() || words.any { it.equals(trimmed, ignoreCase = true) }) words else words + trimmed
        }
        val common = updateWatchWords(added)
        val own = if (keys == null) WordListEdit.SAVED else updateOwnBoardWatchWords(keys, added)
        if (common != WordListEdit.SAVED) common else own
    }

    /** [updateBoardWatchWords] for [keys]' board: read under either key, written under the shared one (D-B1). */
    suspend fun updateBoardWatchWords(keys: BoardSettingKeys, edit: (List<String>) -> List<String>): WordListEdit = finishOnceAsked {
        wordListEditMutex.withLockOnIo {
            val boardLists = storedBoardWatchWordsForEdit() ?: return@withLockOnIo WordListEdit.UNREADABLE
            val base = boardLists.boardSetting(keys)
                ?: storedWordListForEdit(AppStateWordList.WATCH_WORDS)
                ?: return@withLockOnIo WordListEdit.UNREADABLE
            WordListEdit.of(preferenceOperations.setBoardWatchWords(keys, edit(base)))
        }
    }

    /** Atomically re-applies [edit] to the latest stored NG headers. */
    suspend fun updateNgHeaders(edit: (List<String>) -> List<String>): WordListEdit = finishOnceAsked {
        wordListEditMutex.withLockOnIo {
            val stored = storedWordListForEdit(AppStateWordList.NG_HEADERS) ?: return@withLockOnIo WordListEdit.UNREADABLE
            WordListEdit.of(preferenceOperations.setNgHeaders(edit(stored)))
        }
    }

    /** Atomically re-applies [edit] to the latest stored NG words. */
    suspend fun updateNgWords(edit: (List<String>) -> List<String>): WordListEdit = finishOnceAsked {
        wordListEditMutex.withLockOnIo {
            val stored = storedWordListForEdit(AppStateWordList.NG_WORDS) ?: return@withLockOnIo WordListEdit.UNREADABLE
            WordListEdit.of(preferenceOperations.setNgWords(edit(stored)))
        }
    }

    /**
     * Atomically decides on the latest stored catalog NG words: [decide] answers the new list (null: leave it) and what
     * to tell. Null when the stored list cannot be read, or the write failed (the stored list is as it was then).
     */
    suspend fun <R> decideCatalogNgWords(decide: (List<String>) -> Pair<List<String>?, R>): R? = finishOnceAsked {
        wordListEditMutex.withLockOnIo {
            val stored = storedWordListForEdit(AppStateWordList.CATALOG_NG_WORDS) ?: return@withLockOnIo null
            val (words, told) = decide(stored)
            // A failed write tells nothing of a change: it is as when the list cannot be read.
            if (words != null && !preferenceOperations.setCatalogNgWords(words)) return@withLockOnIo null
            told
        }
    }

    /** Atomically re-applies [edit] to the latest stored catalog NG words. */
    suspend fun updateCatalogNgWords(edit: (List<String>) -> List<String>): WordListEdit = finishOnceAsked {
        wordListEditMutex.withLockOnIo {
            val stored = storedWordListForEdit(AppStateWordList.CATALOG_NG_WORDS) ?: return@withLockOnIo WordListEdit.UNREADABLE
            WordListEdit.of(preferenceOperations.setCatalogNgWords(edit(stored)))
        }
    }

    /** Atomically re-applies [edit] to the latest stored global watch words. */
    suspend fun updateWatchWords(edit: (List<String>) -> List<String>): WordListEdit = finishOnceAsked {
        wordListEditMutex.withLockOnIo {
            val stored = storedWordListForEdit(AppStateWordList.WATCH_WORDS) ?: return@withLockOnIo WordListEdit.UNREADABLE
            WordListEdit.of(preferenceOperations.setWatchWords(edit(stored)))
        }
    }

    /**
     * Atomically re-applies [edit] to the board's watch words; without an
     * override the global list is the starting point, as in the editor.
     */
    suspend fun updateBoardWatchWords(boardId: String, edit: (List<String>) -> List<String>): WordListEdit = finishOnceAsked {
        wordListEditMutex.withLockOnIo {
            val normalizedBoardId = boardId.trim()
            val boardLists = storedBoardWatchWordsForEdit() ?: return@withLockOnIo WordListEdit.UNREADABLE
            // An unreadable global list is not the starting point of a new override either.
            val base = boardLists[normalizedBoardId]
                ?: storedWordListForEdit(AppStateWordList.WATCH_WORDS)
                ?: return@withLockOnIo WordListEdit.UNREADABLE
            WordListEdit.of(preferenceOperations.setBoardWatchWords(normalizedBoardId, edit(base)))
        }
    }

    private fun storedWordListJson(list: AppStateWordList): Flow<String?> = when (list) {
        AppStateWordList.NG_HEADERS -> storage.ngHeadersJson
        AppStateWordList.NG_WORDS -> storage.ngWordsJson
        AppStateWordList.CATALOG_NG_WORDS -> storage.catalogNgWordsJson
        AppStateWordList.WATCH_WORDS -> storage.watchWordsJson
        AppStateWordList.BOARD_WATCH_WORDS -> storage.boardWatchWordsJson
    }

    private fun isStoredWordListReadable(list: AppStateWordList, raw: String?): Boolean =
        if (list == AppStateWordList.BOARD_WATCH_WORDS) {
            readStoredStringListMapValue(raw, json, stringListMapSerializer).isSuccess
        } else {
            readStoredStringListValue(raw, json, stringListSerializer).isSuccess
        }

    /**
     * The word lists stored but unreadable (damaged, or too large). They show as empty, and their edits are not saved
     * until [resetUnreadableWordList] (L87).
     */
    val unreadableWordLists: Flow<Set<AppStateWordList>> = combine(
        AppStateWordList.entries.map { list ->
            storedWordListJson(list).distinctUntilChanged().map { raw -> list.takeUnless { isStoredWordListReadable(it, raw) } }
        }
    ) { lists -> lists.filterNotNull().toSet() }
        .distinctUntilChanged()
        .flowOn(AppDispatchers.parsing)

    /**
     * The stored [list] for an edit, or null when one is stored but cannot be read. Such a list shows as empty, and an
     * edit made on that view saved only the edit over every stored entry (L87): it is kept, and the refusal recorded in
     * [lastStorageError], until [resetUnreadableWordList] (「初期化する」).
     */
    private suspend fun storedWordListForEdit(list: AppStateWordList): List<String>? {
        val raw = readForEdit(list) { storedWordListJson(list).first() }.getOrElse { return null }
        return withContext(AppDispatchers.parsing) { readStoredStringListValue(raw, json, stringListSerializer) }
            .getOrElse { error -> refuseUnreadableWordListEdit(list, error); null }
    }

    /** [storedWordListForEdit] for the per-board watch words. */
    private suspend fun storedBoardWatchWordsForEdit(): Map<String, List<String>>? {
        val raw = readForEdit(AppStateWordList.BOARD_WATCH_WORDS) { storage.boardWatchWordsJson.first() }.getOrElse { return null }
        return withContext(AppDispatchers.parsing) { readStoredStringListMapValue(raw, json, stringListMapSerializer) }
            .getOrElse { error -> refuseUnreadableWordListEdit(AppStateWordList.BOARD_WATCH_WORDS, error); null }
    }

    /**
     * The stored value, or why it could not be read, told as an unreadable list is. The storage's own failure is no
     * IOException ([StorageException]): one let out ended the app from the button that asked for the edit.
     */
    private suspend fun readForEdit(list: AppStateWordList, read: suspend () -> String?): Result<String?> =
        com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { read() }.onFailure { refuseUnreadableWordListEdit(list, it) }

    private suspend fun refuseUnreadableWordListEdit(list: AppStateWordList, error: Throwable) {
        runStorageMutation(
            "save ${list.name}",
            { "Refusing to save ${list.name}: the stored list could not be read" }
        ) {
            throw error
        }
    }

    /**
     * 「初期化する」 for a list found unreadable: it is replaced by an empty one, so it can be edited and saved again.
     * A list that reads by now is left as it is. True when it was reset (L87).
     */
    suspend fun resetUnreadableWordList(list: AppStateWordList): Boolean = finishOnceAsked {
        wordListEditMutex.withLockOnIo {
        // A read that keeps failing is "not reset": the dialog stays open for another try, and the failure no longer
        // ends the app from the dialog's button.
        val raw = readForEdit(list) { storedWordListJson(list).first() }.getOrElse { return@withLockOnIo false }
        if (withContext(AppDispatchers.parsing) { isStoredWordListReadable(list, raw) }) return@withLockOnIo false
        var reset = false
        runStorageMutation("reset ${list.name}", { "Failed to reset the unreadable ${list.name}" }) {
            when (list) {
                AppStateWordList.NG_HEADERS -> storage.updateNgHeadersJson("[]")
                AppStateWordList.NG_WORDS -> storage.updateNgWordsJson("[]")
                AppStateWordList.CATALOG_NG_WORDS -> storage.updateCatalogNgWordsJson("[]")
                AppStateWordList.WATCH_WORDS -> storage.updateWatchWordsJson("[]")
                AppStateWordList.BOARD_WATCH_WORDS -> {
                    storage.updateBoardWatchWordsJson("{}")
                    // Edits read the cached map before the stored one; it must not bring the old entries back.
                    preferenceSnapshotCoordinator.forgetBoardWatchWordMap()
                }
            }
            reset = true
        }
        reset
    }
    }

    suspend fun setThreadMenuConfig(config: List<ThreadMenuItemConfig>) = finishOnceAsked {
        preferenceOperations.setThreadMenuConfig(config)
    }

    suspend fun setThreadSettingsMenuConfig(config: List<ThreadSettingsMenuItemConfig>) = finishOnceAsked {
        preferenceOperations.setThreadSettingsMenuConfig(config)
    }

    suspend fun setThreadMenuEntries(config: List<ThreadMenuEntryConfig>) = finishOnceAsked {
        preferenceOperations.setThreadMenuEntries(config)
    }

    suspend fun setCatalogNavEntries(config: List<CatalogNavEntryConfig>) = finishOnceAsked {
        preferenceOperations.setCatalogNavEntries(config)
    }

    /**
     * Records the person's own post. A failure other than a cancellation is logged and told through [lastStorageError]
     * instead of thrown (audit 2026-12-08 S03-01): ふたちゃ and としあき(仮) call it from a screen's coroutine without a
     * catch, so a full disk closed the app right after a reply that had been sent. The history mark is skipped when the
     * mark itself was not kept.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun addSelfPostIdentifier(threadId: String, identifier: String, boardId: String? = null): Unit = finishOnceAsked {
        val recorded = runReportedMutation("addSelfPostIdentifier", { "Failed to record an own post in thread $threadId" }) {
            preferenceOperations.addSelfPostIdentifier(threadId, identifier, boardId)
        }
        if (!recorded) return@finishOnceAsked
        // Not marked: told through lastStorageError; the post number above is kept, which is what marks the post.
        val _ = reported(
            "markHistorySelfPost",
            { "Failed to mark thread $threadId as posted in" },
            historyOperations.markHistorySelfPost(
                threadId = threadId,
                boardId = boardId,
                postedAtMillis = kotlin.time.Clock.System.now().toEpochMilliseconds()
            )
        )
    }

    suspend fun removeSelfPostIdentifiersForThread(threadId: String, boardId: String? = null) = finishOnceAsked {
        preferenceOperations.removeSelfPostIdentifiersForThread(threadId, boardId)
    }

    /** Removes the person's own post numbers of several threads (threadId to boardId) with one write. */
    suspend fun removeSelfPostIdentifiersForThreads(threads: Collection<Pair<String, String?>>) = finishOnceAsked {
        preferenceOperations.removeSelfPostIdentifiersForThreads(threads)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun clearSelfPostIdentifiers() = finishOnceAsked {
        preferenceSnapshotCoordinator.clearSelfPostIdentifierMap()
    }

    /**
     * Insert or update a history entry while keeping the existing order intact.
     * This is used for incremental updates (e.g., refreshing metadata) without
     * requiring the caller to manage the whole list manually.
     */
    suspend fun upsertHistoryEntry(entry: ThreadHistoryEntry): Unit = finishOnceAsked {
        // Not written: told through lastStorageError (a history write never fails the screen that made it).
        val _ = reported("upsertHistoryEntry", { "Failed to update history thread ${entry.threadId}" }, historyOperations.upsertHistoryEntry(entry))
    }

    /**
     * A person's open of a thread, asked now (call it when they tap, not once the write begins). Not suspending, so a
     * click handler or a screen's first frame takes it at once.
     */
    fun askHistoryOpen(threadId: String, boardId: String, boardUrl: String): HistoryOpenRequest =
        historyOperations.askOpen(threadId, boardId, boardUrl)

    /**
     * A person's reopen of rows known only later, asked now: a closed tab restored (which tab comes back is known once
     * it is restored), or a tab shown in としあき(仮) (whose rows are made from it later).
     */
    fun askHistoryReopen(): HistoryOpenRequest = historyOperations.askReopen()

    /**
     * Writes a person's open, asked by [request]: a deletion made after it was asked wins over the write. Never
     * thrown (ふたちゃ records an open from a LaunchedEffect without a catch, so a full disk once closed the app on
     * every thread opened): a failed write is [HistoryOpenOutcome.NotSaved] and is told through [lastStorageError].
     */
    suspend fun prependOrReplaceHistoryEntry(entry: ThreadHistoryEntry, request: HistoryOpenRequest): HistoryOpenOutcome = finishOnceAsked {
        val outcome = historyOperations.prependOrReplaceHistoryEntry(entry, request)
        if (outcome == HistoryOpenOutcome.NotSaved) {
            val _ = runReportedMutation("prependOrReplaceHistoryEntry", { "Failed to record history thread ${entry.threadId}" }) {
                throw IllegalStateException("The history could not be read or written")
            }
        }
        return@finishOnceAsked outcome
    }

    suspend fun prependOrReplaceHistoryEntries(entries: List<ThreadHistoryEntry>): Unit = finishOnceAsked {
        // Not written: told through lastStorageError (a history write never fails the screen that made it).
        val _ = reported(
            "prependOrReplaceHistoryEntries",
            { "Failed to record ${entries.size} history entries" },
            historyOperations.prependOrReplaceHistoryEntries(entries)
        )
    }

    /**
     * Rows the person chose to import (ふたったー風's `.ftt`): they go in even when deleted before, as an open would.
     * Automatic paths must not call it (they would undo deletions); the source contract test pins its callers.
     */
    /** Rows opened or brought in on purpose; the shared history copy forgets their deletion in としあき(仮)'s store. */
    val historyOpens: kotlinx.coroutines.flow.SharedFlow<List<ThreadHistoryEntry>> get() = historyOperations.historyOpens

    /** The opens kept for としあき(仮)'s store until it takes them (oldest first); see [applyOtherModeOpens]. */
    suspend fun otherModeOpens(): Result<List<OtherModeOpen>> = historyOperations.otherModeOpens()

    /** としあき(仮)'s store took [opens] (or their rows are gone here): they are no longer kept. */
    suspend fun otherModeOpensApplied(opens: Collection<OtherModeOpen>): Result<Unit> = finishOnceAsked {
        historyOperations.otherModeOpensApplied(opens)
    }

    /** Forgets the deletions of [entries]: としあき(仮) opened them again (plan B3). One made after [request] stays. */
    suspend fun forgetHistoryTombstones(entries: Collection<ThreadHistoryEntry>, request: HistoryOpenRequest) = finishOnceAsked {
        historyOperations.forgetHistoryTombstones(entries, request)
    }

    /** The rows here moved to the board [move] names; none is lost. A refused write or an unreadable history is thrown. */
    suspend fun rekeyHistory(move: (ThreadHistoryEntry) -> ThreadHistoryEntry): Unit = finishOnceAsked {
        historyOperations.rekeyHistory(move).failure()?.let { throw it }
    }

    /**
     * A restore the person chose: rows [transform] adds come in whatever their deletion (plan B3). Thrown when the
     * history could not be read or written: the restore did not reach the other modes, and its screen says so.
     */
    suspend fun restoreHistory(transform: (List<ThreadHistoryEntry>) -> List<ThreadHistoryEntry>) = finishOnceAsked {
        historyOperations.restoreHistory(transform).failure()?.let { throw it }
    }

    /** Rows the person chose to import: thrown when the history could not be read or written (nothing was imported). */
    suspend fun importHistoryEntries(entries: List<ThreadHistoryEntry>): Unit = finishOnceAsked {
        historyOperations.prependOrReplaceHistoryEntries(entries).failure()?.let { throw it }
    }

    suspend fun mergeHistoryEntries(entries: Collection<ThreadHistoryEntry>) = finishOnceAsked {
        historyOperations.mergeHistoryEntries(entries).throwIfRefused()
    }

    /**
     * Whether the row is removed (and its deletion kept); a failure, or a history that cannot be read, is told through
     * [lastStorageError], not thrown (audit 2026-12-08 S03-02), and is false: what follows a removal must not run.
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun removeHistoryEntry(entry: ThreadHistoryEntry): Boolean = finishOnceAsked {
        reported("removeHistoryEntry", { "Failed to remove history thread ${entry.threadId}" }, historyOperations.removeHistoryEntry(entry))
    }

    /** As [removeHistoryEntry], for several rows with one write. */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun removeHistoryEntries(entries: Collection<ThreadHistoryEntry>): Boolean = finishOnceAsked {
        reported("removeHistoryEntries", { "Failed to remove ${entries.size} history entries" }, historyOperations.removeHistoryEntries(entries))
    }

    suspend fun cancelAllPendingHistoryScrollUpdates() =
        historyOperations.cancelAllPendingScrollUpdates()

    /**
     * Thread-safe update of scroll position in history with debouncing.
     * This prevents race conditions when multiple scroll updates occur concurrently
     * and reduces disk I/O by debouncing rapid scroll events.
     * Note: This should only be called for scroll position updates, not initial navigation.
     */
    suspend fun updateHistoryScrollPosition(
        request: AppStateHistoryScrollUpdateRequest
    ) = historyOperations.scheduleHistoryScrollPositionUpdate(request)

    suspend fun updateHistoryScrollPositionImmediately(
        request: AppStateHistoryScrollUpdateRequest
    ) = finishOnceAsked { historyOperations.updateHistoryScrollPositionImmediate(request).throwIfRefused() }

    /**
     * Write used by the debounced scroll job and the scope-less fallback.
     * It must not cancel pending jobs: the caller is that pending job.
     */
    private suspend fun performHistoryScrollPositionImmediateUpdate(
        request: AppStateHistoryScrollUpdateRequest
    ) {
        historyOperations.persistHistoryScrollPosition(request).throwIfRefused()
    }

    suspend fun seedIfEmpty(defaults: AppStateSeedDefaults): Unit = finishOnceAsked {
        try {
            val seedBundles = buildAppStateSeedPayload(
                AppStateSeedPayloadInputs(
                    defaults = defaults,
                    json = json,
                    normalizedThreadMenuConfig = normalizeThreadMenuConfig(defaults.threadMenuConfig),
                    normalizedThreadSettingsMenuConfig =
                        normalizeThreadSettingsMenuConfig(defaults.threadSettingsMenuConfig),
                    normalizedThreadMenuEntries = normalizeThreadMenuEntries(defaults.threadMenuEntries),
                    normalizedCatalogNavEntries = normalizeCatalogNavEntries(defaults.catalogNavEntries)
                )
            ).toSeedBundles()
            storage.seedIfEmpty(seedBundles)
            when (val route = boardRoute()) {
                AppStateBoardRoute.DataStore -> Unit
                // 12-S6 (design §4 「最初の板と空」): the same seed and the same repairs, on the table.
                is AppStateBoardRoute.Table -> {
                    val defaults = kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) { decodeAppStateBoardsResult(seedBundles.boards.boardsJson, json) }.getOrThrow()
                    route.table.seed(defaults) { boards ->
                        removeDuplicateBoardSummaries(boards).map { board ->
                            val upgraded = upgradeOfficialFutabaHttpUrl(board.url)
                            if (upgraded == board.url) board else board.copy(url = upgraded)
                        }
                    }
                    return@finishOnceAsked
                }
                is AppStateBoardRoute.Unavailable -> return@finishOnceAsked
            }
            val storedBoards = storage.boardsJson.first()
            val decodedBoards = storedBoards?.let { kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) { decodeAppStateBoardsResult(it, json) } }
            if (decodedBoards?.isFailure == true) {
                // The app cannot be used with no list to show, so the first boards are put in; the person's own list is
                // kept beside them, in one write (a write over it alone lost every board it named).
                if (storage.replaceUnreadableBoardsJson(storedBoards, seedBundles.boards.boardsJson)) {
                    Logger.w(TAG, "The stored boards could not be read: kept aside, and the startup defaults put in")
                } else {
                    Logger.w(TAG, "The stored boards could not be read and could not be kept aside: left as they are")
                }
            } else {
                // A board saved more than once (the tutorial copies of 2026-10-13 全体検証 7.6) crashes the board
                // lists, which key their rows by id. Keep one of each.
                decodedBoards?.getOrNull()?.let { boards ->
                    val repaired = removeDuplicateBoardSummaries(boards)
                    if (repaired.size != boards.size) {
                        Logger.w(TAG, "Removing ${boards.size - repaired.size} boards stored more than once")
                        boardsCoordinator.updateBoards { current -> removeDuplicateBoardSummaries(current) }
                    }
                    // A 2chan board saved with http:// is moved to https once (L100, the decision): over http it could
                    // not post on iOS nor through the official pre-submit step. Registration gives https now, so a later
                    // start finds nothing to move unless an old backup brings one back. Other hosts keep their address.
                    if (boards.any { upgradeOfficialFutabaHttpUrl(it.url) != it.url }) {
                        Logger.i(TAG, "Moving 2chan boards saved with http to https")
                        boardsCoordinator.updateBoards { current ->
                            current.map { board ->
                                val upgraded = upgradeOfficialFutabaHttpUrl(board.url)
                                if (upgraded == board.url) board else board.copy(url = upgraded)
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(TAG, "Failed to seed default data", e)
            // Log error but don't crash - app will work with empty state
        }
    }

    /** [runStorageMutation] without the rethrow: whether [block] finished. */
    private suspend fun runReportedMutation(
        operation: String,
        failureMessage: () -> String,
        block: suspend () -> Unit
    ): Boolean {
        var finished = false
        runStorageMutation(operation, failureMessage) {
            block()
            finished = true
        }
        return finished
    }

    private suspend fun runStorageMutation(
        operation: String,
        failureMessage: () -> String,
        onFailure: suspend () -> Unit = {},
        rethrowOnFailure: Boolean = false,
        block: suspend () -> Unit
    ) {
        storageMutationHandler.run(
            operation = operation,
            failureMessage = failureMessage,
            onFailure = onFailure,
            rethrowOnFailure = rethrowOnFailure,
            block = block
        )
    }

    private fun rethrowIfCancellation(error: Throwable) {
        if (error is kotlinx.coroutines.CancellationException) throw error
    }
}

fun createAppStateStore(
    platformContext: android.content.Context? = null,
    fileSystem: FileSystem? = null,
    /**
     * 12-S6 (design §4): the app's one compatibility store (Hilt's, handed over lazily against a construction cycle).
     * With it and the app's context, the board list is kept where the choice says; without it, in DataStore as today.
     */
    compatibilityStore: (() -> com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore)? = null,
): AppStateStore {
    val settingsStorage = createPlatformStateStorage(platformContext)
    // 12-S4 (design part 2, 5-1): with the app's context, futacha's own-post marks are kept by whichever store their
    // source's state says - DataStore until they were imported into own_post, the table after.
    val storage = if (platformContext != null && fileSystem != null) {
        com.valoser.futacha.shared.state.room.compat.OwnPostChoice.routed(platformContext, settingsStorage)
    } else {
        settingsStorage
    }
    val historyFileStore = fileSystem?.let {
        AppStateHistoryFileStore(
            fileSystem = it,
            json = Json {
                ignoreUnknownKeys = true
            },
            tag = "AppStateStore"
        )
    }
    // 12-S3 (design part 2, 3-4): with the app's context, the history is kept by whichever store its source's state
    // says - the files until it was imported into the history tables, the tables after - decided once the user's
    // compatibility database opened.
    val historyStore: AppStateHistoryStore? = if (platformContext != null && fileSystem != null && historyFileStore != null) {
        com.valoser.futacha.shared.state.room.history.RoutedHistoryStore(historyFileStore.maxEntries) {
            com.valoser.futacha.shared.state.room.compat.HistoryStoreChoice.choose(
                context = platformContext,
                fileSystem = fileSystem,
                fileStore = historyFileStore,
                json = Json { ignoreUnknownKeys = true },
                readLegacyHistoryJson = { storage.historyJson.first() },
                clearLegacyHistoryJson = { storage.updateHistoryJson("[]") },
            )
        }
    } else {
        historyFileStore
    }
    return AppStateStore(
        storage = storage,
        historyFileStore = historyStore,
        onHistoryEntriesTrimmed = fileSystem?.let(::buildTrimmedHistoryAutoSavePurger),
        onAllHistoryCleared = platformContext?.let { context ->
            { com.valoser.futacha.shared.state.room.compat.CompatDatabases.eraseCopiesHoldingHistory(context) }
        },
        boardStore = if (platformContext != null && compatibilityStore != null) {
            com.valoser.futacha.shared.state.room.compat.RoutedBoardStore(platformContext.applicationContext, settingsStorage, compatibilityStore)
        } else {
            null
        },
        historyRouteChoice = if (platformContext != null && compatibilityStore != null) {
            { com.valoser.futacha.shared.state.room.compat.HistoryRouteChoice.choose(compatibilityStore(), historyStore) }
        } else {
            null
        },
    )
}

/**
 * Marks entries that have self posts stored only in preferences. Returns
 * [history] itself when nothing changes (the common case), so one history
 * change does not rebuild the whole list and every entry's lookup key.
 */
internal fun applyPersistedSelfPostFlags(
    history: List<ThreadHistoryEntry>,
    selfPostMap: Map<String, List<String>>
): List<ThreadHistoryEntry> {
    if (selfPostMap.isEmpty()) return history
    var updated: MutableList<ThreadHistoryEntry>? = null
    history.forEachIndexed { index, entry ->
        if (entry.hasSelfPost) return@forEachIndexed
        val scopedKey = if (entry.boardId.isBlank()) {
            entry.threadId
        } else {
            "${entry.boardId}::${entry.threadId}"
        }
        val hasPersistedSelfPost = selfPostMap[scopedKey].orEmpty().isNotEmpty() ||
            selfPostMap[entry.threadId].orEmpty().isNotEmpty()
        if (hasPersistedSelfPost) {
            val target = updated ?: history.toMutableList().also { updated = it }
            target[index] = entry.copy(hasSelfPost = true)
        }
    }
    return updated ?: history
}

/**
 * Exception thrown when storage operations fail
 */
class StorageException(message: String, cause: Throwable? = null) : Exception(message, cause)
