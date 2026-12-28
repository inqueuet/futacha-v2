package com.valoser.futacha.shared.ui.board

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.material3.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.valoser.futacha.shared.state.orSettingNotSaved
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiSettingsScreen
import com.valoser.futacha.shared.ui.toshiaki.LocalCompatibilityPalette
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.ui.toshiaki.*
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.distinctUntilChanged
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SaveLocation.Companion.toRawString
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.util.isCompatWifiConnected
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey

internal fun resolveFutachaSharedSaveLocation(
    raw: String?, initial: Boolean, modernLocation: SaveLocation
): SaveLocation = if (initial && raw == null) modernLocation
    else parseCompatSaveLocation(raw.orEmpty()) ?: SaveLocation.Path(com.valoser.futacha.shared.util.DEFAULT_MANUAL_SAVE_ROOT)

/**
 * Shared services for the additional controls in the existing Futacha screens.
 *
 * Provided through a static composition local, so the instance must stay the
 * same while preferences change: a new instance per preference save made every
 * consumer recompose, even for unrelated keys such as cache check times.
 * [preferences] reads the underlying state, so only readers recompose.
 */
internal class FutachaSharedFeatures(
    val store: ClassicStore,
    private val preferencesState: State<Map<String, String>>,
    val httpClient: FutachaHttp?,
    val repository: BoardRepository?,
    val fileSystem: FileSystem?,
    val cookieRepository: CookieRepository?,
    val appVersion: String,
    val openSettings: (String) -> Unit,
    val onTabsClosed: (com.valoser.futacha.shared.classic.ClosedTabBatch) -> Unit = {},
    val ngRulesState: State<List<com.valoser.futacha.shared.classic.ClassicNgRule>?>? = null,
    val appStateStore: com.valoser.futacha.shared.state.AppStateStore? = null,
    /** Work that must outlive a screen (the copy of a handwritten picture, L39); null runs it on the caller's scope. */
    val lastingScope: com.valoser.futacha.shared.ui.LastingWork? = null,
    /** The mode's notice at the bottom of the screen. */
    val notify: (String) -> Unit = {},
    /** The host's sender of "閲覧スレ通知" (FutachaArchiveReport.kt); kept current by [ProvideFutachaSharedFeatures]. */
    val archiveReport: FutachaArchiveReportHost = FutachaArchiveReportHost()
) {
    /**
     * A copy's confirmation as the mode's notice, owner 2026-12-09 (standard parts): Android 13 and later show their own
     * confirmation for every copy, so nothing is added there.
     */
    fun notifyCopied(text: String) {
        if (android.os.Build.VERSION.SDK_INT < 33) notify(text)
    }

    val catalogCache = FutachaCatalogMemoryCache()
    val closedTabsUndo = FutachaClosedTabsUndo()
    val preferences: Map<String, String> get() = preferencesState.value

    private val preferenceReads = mutableMapOf<String, State<String?>>()

    fun value(path: String, key: String, vararg legacyTitles: String): String? =
        preferenceReads.getOrPut(if (legacyTitles.isEmpty()) "$path/$key" else "$path/$key/${legacyTitles.joinToString("\u0000")}") {
            derivedStateOf(structuralEqualityPolicy()) {
                preferencesState.value.classicPreferenceValue(path, key, *legacyTitles)
            }
        }.value

    /**
     * The stored value of [key] as it is (no path or legacy titles), read so that only a change of this key recomposes the
     * reader (audit M20: reading [preferences] in composition recomposed the thread's feature host on every unrelated write).
     */
    fun rawValue(key: String): String? =
        preferenceReads.getOrPut("\u0001raw/$key") {
            derivedStateOf(structuralEqualityPolicy()) { preferencesState.value[key] }
        }.value

    fun displayValue(path: String, key: String, vararg legacyTitles: String): String? =
        value(path, key, *legacyTitles)?.let {
            com.valoser.futacha.shared.ui.toshiaki.toshiakiPreferenceDisplayValue(key, it)
        }
}

/**
 * "元に戻す" of the tabs ふたちゃ closed. The tab list keeps the pending batch the store remembers, and a tab closed
 * elsewhere (the thread, the catalog) is offered by the host's snackbar; both can hold the same batch. The store's
 * restore writes the batch's tabs back even when its record is gone, so one batch restored twice would bring back a
 * tab closed again in between. A batch is restored once.
 */
internal class FutachaClosedTabsUndo {
    private val mutex = kotlinx.coroutines.sync.Mutex()
    // Snapshot state: the offers that show a restored batch go away (the snackbar, the list's button).
    private val restoredIds = mutableStateMapOf<String, Unit>()

    fun isRestored(batch: com.valoser.futacha.shared.classic.ClosedTabBatch): Boolean = batch.id in restoredIds

    /** Restores [batch] unless it was restored already; true when it was restored now. */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun restore(store: ClassicStore, batch: com.valoser.futacha.shared.classic.ClosedTabBatch): Boolean =
        mutex.withLock {
            if (batch.id in restoredIds) return@withLock false
            store.restoreClosedTabs(batch)
            restoredIds[batch.id] = Unit
            true
        }
}

internal val LocalFutachaSharedFeatures = staticCompositionLocalOf<FutachaSharedFeatures?> { null }

@Composable
internal fun ProvideFutachaSharedFeatures(
    store: ClassicStore?,
    httpClient: FutachaHttp?,
    repository: BoardRepository?,
    fileSystem: FileSystem?,
    cookieRepository: CookieRepository?,
    appVersion: String,
    appStateStore: com.valoser.futacha.shared.state.AppStateStore? = null,
    catalogImageLoader: coil3.ImageLoader? = null,
    /** "閲覧スレ通知": the host's sender (null = none, the default) and its reaction to the switch. */
    onArchiveReportEnqueued: ((Int) -> Unit)? = null,
    onArchiveReportEnabledChanged: (Boolean) -> Unit = {},
    content: @Composable () -> Unit
) {
    if (store == null) {
        content()
        return
    }
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val preferencesState = store.preferences.collectAsStateWithLifecycle(emptyMap())
    // null until the store has loaded: an empty placeholder list would show
    // posts that shared NG rules hide.
    val ngRulesState = remember(store) {
        kotlinx.coroutines.flow.combine(store.isLoaded, store.ngRules) { loaded, rules -> rules.takeIf { loaded } }
    }.collectAsStateWithLifecycle(initialValue = null)
    // Use the existing shared destination for every modern save action as well.
    // Migrate the modern destination only when the shared setting has never been saved.
    // The sync is bidirectional: a destination chosen in this mode is written
    // back to the shared preference, otherwise the next start re-applied the
    // stale shared value over it.  Each direction only reacts to an actual
    // change on its own side, so the two collectors cannot ping-pong.
    LaunchedEffect(store, appStateStore) {
        if (appStateStore == null) return@LaunchedEffect
        // Placeholder preferences lack the stored location; writing the modern
        // one then would replace the location chosen in compatibility mode.
        store.isLoaded.first { it }
        // The value present now is not a change made in this mode. It is read here, before the shared side can
        // change it: dropping "the first emission" depended on when the collector subscribed, and a late
        // subscription dropped a real change (or let the start value through).
        // Not read: the save location is not shared this time (the effect starts again with the screen); the failure
        // went up to no one, and the app ended.
        val startLocation = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
            appStateStore.manualSaveLocation.first()
        }.getOrElse { failure ->
            com.valoser.futacha.shared.util.Logger.e("FutachaSharedFeatures", "Save destination could not be read", failure)
            return@LaunchedEffect
        }
        // The location this effect last copied from the shared side. The modern side then emits it back; that
        // echo is not a change made in this mode. Writing it could put a folder back that the shared side had
        // already replaced (the shared value moves on between this collector's checks). Both collectors run
        // in this effect's coroutine scope, so a plain variable is enough.
        var appliedFromShared: SaveLocation? = null
        launch {
            // The two stores' save location kept in agreement: a change made meanwhile must be shared too.
            @Suppress("CollectWhileStopped")
            appStateStore.manualSaveLocation
                .dropWhile { it == startLocation }
                .distinctUntilChanged()
                .collect { location ->
                    try {
                        // A late emission can carry a location the other direction has already
                        // replaced; writing it would put the stale folder back into the shared setting.
                        if (location == appliedFromShared) return@collect
                        if (appStateStore.manualSaveLocation.first() != location) return@collect
                        val raw = store.preferences.first()
                            .classicPreferenceValue("storage", "dummyDownloadDir", "保存ファイルの保存先")
                        if (resolveFutachaSharedSaveLocation(raw, initial = false, modernLocation = location) != location) {
                            // On the lasting work: a setting the person chose is shared even when the screen goes.
                            // A failure is thrown here, on this screen's effect: the lasting work itself never fails.
                            lastingWork.async {
                                com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
                                    store.savePreference(
                                        classicPreferenceStorageKey("storage", "dummyDownloadDir"),
                                        location.toRawString()
                                    )
                                }
                            }.await().getOrThrow()
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) {
                        com.valoser.futacha.shared.util.Logger.e("FutachaSharedFeatures", "Save destination could not be shared", failure)
                    }
                }
        }
        var lastSharedRaw: String? = null
        var hasObservedShared = false
        // The other direction of the same agreement.
        @Suppress("CollectWhileStopped")
        store.preferences.collect { values ->
            try {
            val raw = values.classicPreferenceValue("storage", "dummyDownloadDir", "保存ファイルの保存先")
            if (hasObservedShared && raw == lastSharedRaw) return@collect
            val initial = !hasObservedShared
            hasObservedShared = true
            lastSharedRaw = raw
            val modern = appStateStore.manualSaveLocation.first()
            val location = resolveFutachaSharedSaveLocation(raw, initial, modern)
            appliedFromShared = location
            if (raw == null && initial) {
                lastingWork.async {
                    com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
                        store.savePreference(classicPreferenceStorageKey("storage", "dummyDownloadDir"), location.toRawString())
                    }
                }.await().getOrThrow()
            } else if (modern != location) {
                // Told as the failure below, and applied again the next time the shared value is read.
                appStateStore.setManualSaveLocation(location).orSettingNotSaved()
            }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                com.valoser.futacha.shared.util.Logger.e("FutachaSharedFeatures", "Shared save destination could not be applied", failure)
            }
        }
    }
    val ownedRepository = remember(repository, httpClient) {
        if (repository == null && httpClient != null) com.valoser.futacha.shared.repo.createRemoteBoardRepository(com.valoser.futacha.shared.network.futabaBoardApiOver(httpClient)) else null
    }
    DisposableEffect(ownedRepository) { onDispose { ownedRepository?.close() } }
    val activeRepository = repository ?: ownedRepository
    var settingsPaths by remember { mutableStateOf<List<String>>(emptyList()) }
    var closedBatch by remember { mutableStateOf<com.valoser.futacha.shared.classic.ClosedTabBatch?>(null) }
    val notifications = remember { mutableStateListOf<String>() }
    val scope = rememberCoroutineScope()
    val features = remember(store, preferencesState, httpClient, activeRepository, fileSystem, cookieRepository, appVersion, appStateStore) {
        FutachaSharedFeatures(store, preferencesState, httpClient, activeRepository, fileSystem,
            cookieRepository, appVersion, openSettings = { settingsPaths = listOf(it) }, onTabsClosed = { closedBatch = it }, ngRulesState = ngRulesState, appStateStore = appStateStore,
            lastingScope = lastingWork, notify = { notifications.add(it) })
    }
    SideEffect {
        features.archiveReport.onEnqueued = onArchiveReportEnqueued
        features.archiveReport.onEnabledChanged = onArchiveReportEnabledChanged
    }
    var foreground by remember { mutableStateOf(true) }
    ToshiakiForegroundLifecycleEffect { foreground = it }
    // A closed tab brought back runs on lasting work: the notice leaving never stops it half way.
    val undoLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val noticeLock = com.valoser.futacha.shared.ui.LocalFutachaAppLockHolder.current
    val noticeUnlocked by (noticeLock?.sessionUnlocked?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(true) })
    // Owner 2026-12-09 (standard components): the notices go through one SnackbarHostState, shown in the screen's own
    // Scaffold snackbar slot (FutachaScreenSnackbarHost), so they queue, sit above the screen's bottom bars, never
    // overlap the screen's own snackbar, and a plain notice hides by itself (Long, which TalkBack's timeouts lengthen).
    val sharedSnackbar = remember { FutachaSharedSnackbar(notifications) }
    // A batch already restored (from the tab list) is no longer offered.
    val offeredBatch = closedBatch?.takeUnless(features.closedTabsUndo::isRestored)
    LaunchedEffect(offeredBatch, foreground, noticeUnlocked) {
        val batch = offeredBatch ?: return@LaunchedEffect
        if (!foreground || !noticeUnlocked) return@LaunchedEffect
        // The undo comes before a notice on screen; that notice is shown again after it.
        sharedSnackbar.pushAside()
        val result = kotlinx.coroutines.withTimeoutOrNull(
            features.intValue("control", "controlCloseToastDuration", 1000..30000)?.toLong() ?: 7000L
        ) {
            sharedSnackbar.state.showSnackbar(
                message = "タブを閉じました",
                actionLabel = "元に戻す",
                duration = SnackbarDuration.Indefinite
            )
        }
        if (result == SnackbarResult.ActionPerformed) {
            try { undoLastingWork.async { features.closedTabsUndo.restore(store, batch) }.await() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { notifications.add("タブを復元できませんでした") }
        }
        closedBatch = null
    }
    LaunchedEffect(foreground, noticeUnlocked) {
        if (!foreground || !noticeUnlocked) return@LaunchedEffect
        while (true) {
            val message = snapshotFlow { notifications.firstOrNull() }.first { it != null } ?: continue
            val shown = sharedSnackbar.state.showSnackbar(message, duration = SnackbarDuration.Long)
            // A notice the undo pushed aside is shown again; one seen to its end or closed is done.
            val pushedAside = shown == SnackbarResult.Dismissed && sharedSnackbar.pushedAside(message)
            if (!pushedAside && notifications.firstOrNull() == message) notifications.removeAt(0)
        }
    }
    val refreshEnabled by remember(preferencesState) {
        derivedStateOf(structuralEqualityPolicy()) {
            com.valoser.futacha.shared.classic.sharedFeatureRefreshEnabled(preferencesState.value)
        }
    }
    val cacheEnabled by remember(preferencesState) {
        derivedStateOf(structuralEqualityPolicy()) { preferencesState.value[TOSHIAKI_CACHE_ENABLED_KEY] }
    }
    val context = coil3.compose.LocalPlatformContext.current
    val cacheBaseUrl by remember(preferencesState) {
        derivedStateOf(structuralEqualityPolicy()) { preferencesState.value[TOSHIAKI_CACHE_BASE_URL_KEY] }
    }
    // Keyed by the switch and the address: a change stops a check of the earlier server and looks again at once.
    LaunchedEffect(httpClient, cacheEnabled, cacheBaseUrl, foreground) {
        val client = httpClient ?: return@LaunchedEffect
        if (!foreground) return@LaunchedEffect
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        val check = toshiakiCacheHealthCheckDue(preferencesState.value, now) ?: return@LaunchedEffect
        try {
            // Not stored when the switch or the address changed meanwhile: not a failure. On lasting work, so a result it
            // reached is stored even when the screen goes; the check itself is asked for again on the next start.
            val _ = lastingWork.async {
                com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { runToshiakiCacheHealthCheck(store, client, check, now) }
            }.await().getOrThrow()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { com.valoser.futacha.shared.util.Logger.e("FutachaSharedFeatures", "Cache status check failed", failure) }
    }
    LaunchedEffect(store, activeRepository, foreground, refreshEnabled) {
        if (!foreground || !refreshEnabled || activeRepository == null) return@LaunchedEffect
        while (isActive) {
            try {
                com.valoser.futacha.shared.repo.aimoge.withAimogeAutomaticFetch {
                    com.valoser.futacha.shared.classic.refreshSharedFeatures(store, activeRepository, isCompatWifiConnected(context),
                        onNewMatches = { notifications.add("巡回で${it.size}件のスレッドが見つかりました"); true })
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { com.valoser.futacha.shared.util.Logger.e("FutachaSharedFeatures", "Shared refresh failed", failure) }
            delay(com.valoser.futacha.shared.classic.CLASSIC_FOREGROUND_TICK_MILLIS)
        }
    }
    var fontPath by remember { mutableStateOf<String?>(null) }
    val selectedFont = features.value("design", "dummyCustomFont")
    LaunchedEffect(fileSystem, selectedFont) {
        fontPath = if (fileSystem == null || selectedFont.isNullOrBlank() || selectedFont == "デフォルト") null
        else withContext(AppDispatchers.io) {
            com.valoser.futacha.shared.ui.toshiaki.sharedCustomFontFile(fileSystem, selectedFont)?.let(fileSystem::resolveAbsolutePath)
        }
    }
    val font = rememberCompatCustomFontFamily(fontPath)
    val colors = MaterialTheme.colorScheme
    val palette = futachaSharedPalette(
        colors,
        com.valoser.futacha.shared.ui.theme.LocalFutachaChromeColors.current,
        com.valoser.futacha.shared.ui.theme.LocalFutachaThemePalette.current
    )
    CompositionLocalProvider(
        LocalFutachaSharedFeatures provides features,
        com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader provides
            (catalogImageLoader ?: com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader.current),
        LocalCompatibilityPalette provides palette
    ) {
        MaterialTheme(typography = toshiakiTypography(font, MaterialTheme.typography)) {
        com.valoser.futacha.shared.ui.privacy.PrivacyModeHost(store, appStateStore, compatibilityMode = false, ngPolicy = com.valoser.futacha.shared.ui.board.mix.MixModePolicy.FUTACHA, mediaBlurOffered = true) {
        CompositionLocalProvider(LocalFutachaSharedSnackbar provides sharedSnackbar, com.valoser.futacha.shared.ui.LocalAppNotice provides sharedSnackbar::tell) {
        Box(Modifier.fillMaxSize()) {
            content()
            // No futacha screen's Scaffold shows the notices (a dialog-only host, a test): shown here as before.
            if (sharedSnackbar.screenHosts == 0) FutachaSharedSnackbarHost(
                sharedSnackbar,
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(8.dp)
            )
        }
        }
        settingsPaths.lastOrNull()?.let { path ->
            val close = { settingsPaths = settingsPaths.dropLast(1) }
            if (path == "watcher") {
                val watcher = rememberCompatExternalWatcher(store)
                FutachaAppLockAwareWindow { ToshiakiWatcherManager(store, activeRepository, onDismiss = close, onResultsChanged = {},
                    onOpenExternal = watcher::openManager,
                    onOpenHelp = { settingsPaths = settingsPaths + "help" }) }
            } else FutachaAppLockAwareWindow { Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                    androidx.activity.compose.BackHandler(onBack = close)
                    if (path == "help") ToshiakiHelpScreen(onBack = close,
                        onOpenChangeLog = { settingsPaths = settingsPaths + "changelog" })
                    else if (path == "changelog") ToshiakiChangeLogScreen(appVersion = appVersion, store = store,
                        onOpenHelp = { settingsPaths = settingsPaths + "help" }, onBack = close)
                    else ToshiakiSettingsScreen(
                        path = path, store = store, preferences = preferencesState.value,
                        fileSystem = fileSystem, httpClient = httpClient,
                        cookieRepository = cookieRepository, appVersion = appVersion,
                        modernPresentation = true,
                        onOpenHelp = { settingsPaths = settingsPaths + "help" },
                        onNavigate = { settingsPaths = settingsPaths + it }, onBack = close,
                        // Only for the restore: the boards it brings are added to the AppStateStore's list (the AI page keeps its state).
                        restoreBoardsInto = appStateStore,
                        // Work started here goes on after the settings are closed, its result told here (L58).
                        lastingScope = lastingWork,
                        onLastingNotice = { notifications.add(it) },
                        futachaSpeechQuoteOptions = true
                    )
                }
            } }
        }
        }
        }
    }
}

/** ふたちゃ's notices (owner 2026-12-09: standard components): one SnackbarHostState for every screen. */
internal class FutachaSharedSnackbar(private val waiting: MutableList<String>) {
    /** Shows [message] after those waiting; one already waiting is not added twice (two settings of one press). */
    fun tell(message: String) {
        if (message !in waiting) waiting.add(message)
    }

    val state = SnackbarHostState()
    /** How many futacha screens show it in their Scaffold now. */
    var screenHosts by mutableIntStateOf(0)
    private var pushedAsideMessage: String? = null

    /** Dismisses a plain notice for the tab undo; [pushedAside] then says it is to be shown again. */
    fun pushAside() {
        val data = state.currentSnackbarData ?: return
        if (data.visuals.actionLabel != null) return
        pushedAsideMessage = data.visuals.message
        data.dismiss()
    }

    fun pushedAside(message: String): Boolean = (pushedAsideMessage == message).also { pushedAsideMessage = null }
}

internal val LocalFutachaSharedSnackbar = staticCompositionLocalOf<FutachaSharedSnackbar?> { null }

/**
 * Where a ふたちゃ screen tells how work ended: ふたちゃ's shared notices, which every screen shows. Lasting work ends after
 * its screen is gone, and told to that screen's own [screenHost] its failure was never seen (and the work waited for ever
 * for the notice to go). Outside ふたちゃ's host (a test, another mode's) the screen's own is all there is.
 */
@Composable
internal fun rememberFutachaNotices(screenHost: SnackbarHostState): suspend (String) -> Unit {
    val shared = LocalFutachaSharedSnackbar.current
    return remember(shared, screenHost) { futachaNotices(shared, screenHost) }
}

internal fun futachaNotices(shared: FutachaSharedSnackbar?, screenHost: SnackbarHostState): suspend (String) -> Unit = { message ->
    if (shared != null) shared.tell(message) else { val _ = screenHost.showSnackbar(message) }
}

/**
 * A futacha screen's Scaffold snackbar slot: its own snackbars, and ふたちゃ's shared notices above them (the two never
 * overlap). Outside ふたちゃ's host it is a plain SnackbarHost.
 */
@Composable
internal fun FutachaScreenSnackbarHost(screenState: SnackbarHostState) {
    val shared = LocalFutachaSharedSnackbar.current
    Column {
        if (shared != null) {
            DisposableEffect(shared) {
                shared.screenHosts++
                onDispose { shared.screenHosts-- }
            }
            FutachaSharedSnackbarHost(shared)
        }
        SnackbarHost(screenState)
    }
}

@Composable
private fun FutachaSharedSnackbarHost(shared: FutachaSharedSnackbar, modifier: Modifier = Modifier) {
    SnackbarHost(shared.state, modifier) { data ->
        val undo = data.visuals.actionLabel
        Snackbar(
            modifier = Modifier.padding(horizontal = 8.dp),
            action = {
                if (undo != null) TextButton(
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.inversePrimary),
                    modifier = Modifier.testTag("futacha-closed-tabs-undo"),
                    onClick = { data.performAction() }
                ) { Text(undo) }
            },
            dismissAction = {
                if (undo == null) TextButton(onClick = { data.dismiss() }, modifier = Modifier.testTag("futacha-notice-dismiss")) {
                    Text("閉じる")
                }
            }
        ) { Text(data.visuals.message) }
    }
}
