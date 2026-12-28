package com.valoser.futacha.di

import android.content.Context
import com.valoser.futacha.WatchListSources
import com.valoser.futacha.WatchSyncManager
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.compat.AndroidExperienceProfileStore
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.media.source.bindOriginalMediaSource
import com.valoser.futacha.shared.model.CatalogFetchSettings
import com.valoser.futacha.shared.media.transport.FutachaImageTransport
import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.network.createFutabaHttpClients
import com.valoser.futacha.shared.parser.createHtmlParser
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.DefaultBoardRepository
import com.valoser.futacha.shared.repo.futaboard.FutaboardRepository
import com.valoser.futacha.shared.repo.withSiteRouting
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.service.CatalogWatchAlertRefresher
import com.valoser.futacha.shared.service.HistoryRefresher
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.util.FileSystem
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import okhttp3.OkHttpClient
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The network services, built off the main thread (Phase 10, 10-5 step 4; moved unchanged
 * from FutachaApplication). Hilt hands out this holder, not the services: a @Provides may run
 * on main, while building the OkHttp clients, the posting browser and the caches reads files
 * and loads classes. Users wait for [ready] before reading the services, as before.
 */
@Singleton
class NetworkServices @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val scope: CoroutineScope,
    private val appStateStoreProvider: Lazy<AppStateStore>,
    private val fileSystemProvider: Lazy<FileSystem>,
    private val cookieStorageProvider: Lazy<PersistentCookieStorage>,
    private val cookieRepositoryProvider: Lazy<CookieRepository>,
    @AutoSaved private val autoSavedThreadRepositoryProvider: Lazy<SavedThreadRepository>,
    private val experienceProfileStoreProvider: Lazy<AndroidExperienceProfileStore>,
    private val compatibilityStoreProvider: Lazy<AndroidCompatibilityStore>,
    private val rootOkHttpClientProvider: Lazy<OkHttpClient>
) {
    private val readyValue = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = readyValue.asStateFlow()

    private val errorValue = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = errorValue.asStateFlow()

    @Volatile
    private var initJob: Job? = null

    @Volatile
    private var startedMainActivities: StateFlow<Int>? = null

    /** The Futaba stack through the app's port (10-7; 10-9 the only Futaba client). */
    @Volatile
    var futabaHttp: com.valoser.futacha.shared.network.http.FutachaHttp? = null
        private set

    /**
     * The Futaba port the screens hold (10-7c): [futabaHttp], with the shared original-media source and the posting
     * browser bound to it.
     */
    @Volatile
    var screenHttp: com.valoser.futacha.shared.network.http.FutachaHttp? = null
        private set

    /** The image stack through the app's port: the OkHttpClient of [imageTransport] (10-7). */
    val imageHttp: com.valoser.futacha.shared.network.http.FutachaHttp? get() = imageTransport?.http

    @Volatile
    var imageTransport: FutachaImageTransport? = null
        private set

    @Volatile
    var boardRepository: BoardRepository? = null
        private set

    @Volatile
    var historyRefresher: HistoryRefresher? = null
        private set

    @Volatile
    var catalogWatchAlertRefresher: CatalogWatchAlertRefresher? = null
        private set

    @Volatile
    var watchSyncManager: WatchSyncManager? = null
        private set

    /** Starts the first build (FutachaApplication.onCreate, main process only). */
    @Synchronized
    fun start(startedMainActivities: StateFlow<Int>) {
        if (initJob != null) return
        this.startedMainActivities = startedMainActivities
        launchInitialization()
    }

    /**
     * MainActivity's 再試行 after the network services failed to start (L125: iOS offers one;
     * here the app had to be restarted). Clears the failure and builds them again; nothing
     * while they are ready or being built.
     */
    @Synchronized
    fun retry() {
        if (readyValue.value || initJob?.isActive == true) return
        errorValue.value = null
        launchInitialization()
    }

    /**
     * The watch manager is created by the asynchronous network-services job.
     * A cold start by a Wear message reaches its listener before that job
     * finishes; waiting here keeps the watch's command from being dropped.
     * Returns null when initialization failed.
     */
    suspend fun awaitWatchSyncManagerOrNull(): WatchSyncManager? {
        watchSyncManager?.let { return it }
        return if (awaitReady()) watchSyncManager else null
    }

    /** The history refresher, waited for as [awaitWatchSyncManagerOrNull]. */
    suspend fun awaitHistoryRefresherOrNull(): HistoryRefresher? {
        historyRefresher?.let { return it }
        return if (awaitReady()) historyRefresher else null
    }

    private suspend fun awaitReady(): Boolean =
        combine(ready, error) { ready, error -> ready to error }
            .first { (ready, error) -> ready || error != null }
            .first

    /** FutachaApplication.onTerminate (emulators only). */
    fun close() {
        imageTransport?.close()
        boardRepository?.closeAsync()
    }

    private fun launchInitialization() {
        initJob = scope.launch {
            val appStateStore = appStateStoreProvider.get()
            val fileSystem = fileSystemProvider.get()
            val cookieStorage = cookieStorageProvider.get()
            val experienceProfileStore = experienceProfileStoreProvider.get()
            val compatibilityStore = compatibilityStoreProvider.get()
            val autoSavedThreadRepository = autoSavedThreadRepositoryProvider.get()
            var initializingImages: FutachaImageTransport? = null
            com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
                try {
                    // 10-4: both clients are uses of the one root OkHttpClient and share one cookie jar; the hop
                    // interceptor does the per-hop work (10-9: OkHttp only).
                    val root = rootOkHttpClientProvider.get()
                    val futaba = createFutabaHttpClients(context, cookieStorage, root)
                    val images = com.valoser.futacha.shared.media.transport.createAndroidImageTransport(cookieStorage, root)
                        .also { initializingImages = it }
                    com.valoser.futacha.shared.ui.image.initializeOriginalMediaCache(
                        images.originalMediaSession,
                        context,
                        appStateStore.isLightweightModeEnabled.first() ||
                            com.valoser.futacha.shared.util.detectDevicePerformanceProfile(context).isLowSpec
                    )
                    // The screens hold the Futaba port itself (its posting browser is bound by FutabaHttpClients).
                    val screens = futaba.http.also { it.bindOriginalMediaSource(images.originalMediaSession) }
                    val boardApi = futaba.boardApi()
                    val repository = withSiteRouting(DefaultBoardRepository(
                        api = boardApi,
                        parser = createHtmlParser(),
                        cookieRepository = cookieRepositoryProvider.get(),
                        diagnosticFileSystem = fileSystem,
                        catalogFetchSettingsProvider = {
                            val modernSettings = CatalogFetchSettings(
                                rows = appStateStore.catalogFetchRows.first()
                            ).normalized()
                            if (!experienceProfileStore.activeProfile.value.usesAppStateData) {
                                val requestedThreads = compatibilityStore.loadPreference(
                                    "compat.catalog.catalogThreadSize"
                                )?.filter(Char::isDigit)?.toIntOrNull()
                                    ?.coerceIn(50, 3_000)
                                    ?: 300
                                // The compatibility reference app encodes the catalog
                                // size as `${size / 25}x25x256x0x1`. Keep the
                                // background/watch refresh path identical to the
                                // foreground compatibility catalog. Match the
                                // reference app's integer division exactly.
                                CatalogFetchSettings(
                                    columns = (requestedThreads / 25).coerceIn(2, 120),
                                    rows = 25,
                                    titleLines = 256,
                                    showVisitedHistory = true
                                ).normalized()
                            } else {
                                modernSettings
                            }
                        }
                    ), FutaboardRepository(boardApi, cookieRepositoryProvider.get()))
                    val history = HistoryRefresher(
                        stateStore = appStateStore,
                        repository = repository,
                        dispatcher = Dispatchers.IO,
                        autoSavedThreadRepository = autoSavedThreadRepository,
                        httpClient = screens,
                        fileSystem = fileSystem,
                        maxConcurrency = 1
                    )
                    val catalogWatch = CatalogWatchAlertRefresher(
                        stateStore = appStateStore,
                        repository = repository,
                        diagnosticsStore = compatibilityStore,
                        dispatcher = Dispatchers.IO
                    )
                    val watchSync = WatchSyncManager(
                        context = context,
                        stateStore = appStateStore,
                        historyRefresher = history,
                        autoSavedThreadRepository = autoSavedThreadRepository,
                        fileSystem = fileSystem,
                        scope = scope,
                        isModernProfileActive = {
                            experienceProfileStore.activeProfile.value == ExperienceProfile.FUTACHA
                        },
                        currentModernProfileGeneration = {
                            experienceProfileStore.captureGenerationIfCommitAllowed(ExperienceProfile.FUTACHA)
                        },
                        runIfModernProfileGenerationCurrent = { generation, commit ->
                            experienceProfileStore.runIfGenerationCurrent(
                                ExperienceProfile.FUTACHA,
                                generation,
                                commit
                            )
                        },
                        startedMainActivities = startedMainActivities,
                        watchList = WatchListSources(store = { compatibilityStore.also { it.ensureInitialized() } }),
                        checkWatchWordMatches = { gate ->
                            // Asked for by a watch: one is there.
                            com.valoser.futacha.checkWatchWordMatchesForTheWatch(
                                compatibilityStore, watchIsThere = { true },
                                probe = { repository.probeThread(it.history.originalUrl) }, commitGate = gate,
                            )
                        },
                    )
                    imageTransport = images
                    futabaHttp = futaba.http
                    screenHttp = screens
                    boardRepository = repository
                    historyRefresher = history
                    catalogWatchAlertRefresher = catalogWatch
                    watchSyncManager = watchSync
                    readyValue.value = true
                } catch (cancelled: CancellationException) {
                    // A cancel goes on (the shared catch hands it on); the transport made so far is closed first.
                    initializingImages?.close()
                    throw cancelled
                }
            }.onFailure { error ->
                initializingImages?.close()
                errorValue.value = error.message ?: error::class.simpleName
                com.valoser.futacha.shared.util.Logger.e(
                    "FutachaApplication",
                    "Failed to initialize network services",
                    error
                )
            }
        }
    }
}
