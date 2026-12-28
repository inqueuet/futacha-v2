@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.produceState
import com.valoser.futacha.shared.ui.EndsAfter
import com.valoser.futacha.shared.util. writeByteStreamReplacing
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.image.clearFutachaImageCaches
import com.valoser.futacha.shared.ui.image.originalMediaCacheSizeBytes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BusinessCenter
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import coil3.compose.LocalPlatformContext
import com.valoser.futacha.shared.classic.CLASSIC_REFERENCE_HELP_TITLE
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY
import com.valoser.futacha.shared.classic.ArchiveReportOutboxStats
import com.valoser.futacha.shared.classic.CLASSIC_SETTINGS_BACKUP_FILE_NAME
import com.valoser.futacha.shared.classic.CLASSIC_WATCH_NG_BACKUP_FILE_NAME
import com.valoser.futacha.shared.classic.MAX_COMPAT_SETTINGS_BACKUP_BYTES
import com.valoser.futacha.shared.state.shareddata.withSharedBoardsRestore
import com.valoser.futacha.shared.classic.CURRENT_COMPAT_SETTINGS_BACKUP_VERSION
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.mode.LocalExperienceProfileUiController
import com.valoser.futacha.shared.classic.decodeCompatLegacyBackup
import com.valoser.futacha.shared.classic.decodeCompatSettingsBackup
import com.valoser.futacha.shared.classic.decodeCompatWatchNgBackup
import com.valoser.futacha.shared.classic.SettingsBackupPart
import com.valoser.futacha.shared.classic.encodeCompatSettingsBackup
import com.valoser.futacha.shared.classic.encodeCompatWatchNgBackup
import com.valoser.futacha.shared.classic.settingsOnly
import com.valoser.futacha.shared.classic.watchAndNgOnly
import com.valoser.futacha.shared.classic.ClassicImageCacheUsage
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.model.SaveLocation.Companion.toRawString
import com.valoser.futacha.shared.ui.board.rememberAttachmentPickerLauncher
import com.valoser.futacha.shared.ui.board.rememberDirectoryPickerLauncher
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.CompatibilityCacheLocation
import com.valoser.futacha.shared.ui.image.getPlatformCacheAvailableBytes
import com.valoser.futacha.shared.ui.image.isPlatformRemovableCacheAvailable
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey
import com.valoser.futacha.shared.util.StateRef
import com.valoser.futacha.shared.util.fieldEdit
import com.valoser.futacha.shared.util.launchAlwaysCleaning
import com.valoser.futacha.shared.ui.board.FolderUse

internal val SecondaryAccent: Color @Composable get() =
    toshiakiSettingsCategoryColor(LocalCompatibilityPalette.current)

internal data class ToshiakiSettingEntry(
    val title: String,
    val summary: String = "タップして設定",
    val route: String? = null,
    val enabled: Boolean = true,
    val preferenceKey: String = title
)

@Composable
internal fun ToshiakiSettingsScreen(
    path: String,
    store: ClassicStore,
    preferences: Map<String, String>,
    fileSystem: FileSystem?,
    httpClient: FutachaHttp? = null,
    cookieRepository: CookieRepository? = null,
    appVersion: String = "1.0",
    isUpdateCheckEnabled: Boolean = true,
    onUpdateCheckChanged: (Boolean) -> Unit = {},
    onArchiveReportEnabledChanged: (Boolean) -> Unit = {},
    onOpenHelp: () -> Unit = {},
    onOpenSavedThreads: () -> Unit = {},
    onOpenChangeLog: () -> Unit = {},
    onOpenLicense: () -> Unit = {},
    onNavigate: (String) -> Unit,
    onBack: () -> Unit,
    initialScrollPosition: Pair<Int, Int>? = null,
    onScrollPositionChanged: (Pair<Int, Int>) -> Unit = {},
    modernPresentation: Boolean = false,
    stateStore: com.valoser.futacha.shared.state.AppStateStore? = null,
    /**
     * The AppStateStore that owns the boards (ふたちゃ, ふたばー風); null where the compatibility store does (としあき(仮)).
     * The boards a restore brings are added to it, or the next board synchronisation drops them.
     */
    restoreBoardsInto: com.valoser.futacha.shared.state.AppStateStore? = null,
    /**
     * Outlives this screen (the app's): a restore, a font's copy or a cache clear goes on to its end when the screen is
     * left, instead of being cancelled half way (L58). Null runs them on this screen, as before.
     */
    lastingScope: com.valoser.futacha.shared.ui.LastingWork? = null,
    /** The app's notice: a result that comes after this screen is left is told there (L58). */
    onLastingNotice: (String) -> Unit = {},
    /** Opens あいもげのイベントカレンダー (a row of ふたちゃ拡張); null = the row does nothing. */
    onOpenAimogeCalendar: (() -> Unit)? = null,
    futachaSpeechQuoteOptions: Boolean = false
) {
    // aimg No.39: every settings page in the size chosen for the settings screens.
    com.valoser.futacha.shared.ui.board.settings.SettingsFontScale(preferences) {
        ToshiakiSettingsScreenBody(
        path = path,
        store = store,
        preferences = preferences,
        fileSystem = fileSystem,
        httpClient = httpClient,
        cookieRepository = cookieRepository,
        appVersion = appVersion,
        isUpdateCheckEnabled = isUpdateCheckEnabled,
        onUpdateCheckChanged = onUpdateCheckChanged,
        onArchiveReportEnabledChanged = onArchiveReportEnabledChanged,
        onOpenHelp = onOpenHelp,
        onOpenSavedThreads = onOpenSavedThreads,
        onOpenChangeLog = onOpenChangeLog,
        onOpenLicense = onOpenLicense,
        onNavigate = onNavigate,
        onBack = onBack,
        initialScrollPosition = initialScrollPosition,
        onScrollPositionChanged = onScrollPositionChanged,
        modernPresentation = modernPresentation,
        stateStore = stateStore,
        restoreBoardsInto = restoreBoardsInto,
        lastingScope = lastingScope,
        onLastingNotice = onLastingNotice,
        onOpenAimogeCalendar = onOpenAimogeCalendar,
        futachaSpeechQuoteOptions = futachaSpeechQuoteOptions
        )
    }
}

@Composable
private fun ToshiakiSettingsScreenBody(
    path: String,
    store: ClassicStore,
    preferences: Map<String, String>,
    fileSystem: FileSystem?,
    httpClient: FutachaHttp? = null,
    cookieRepository: CookieRepository? = null,
    appVersion: String = "1.0",
    isUpdateCheckEnabled: Boolean = true,
    onUpdateCheckChanged: (Boolean) -> Unit = {},
    onArchiveReportEnabledChanged: (Boolean) -> Unit = {},
    onOpenHelp: () -> Unit = {},
    onOpenSavedThreads: () -> Unit = {},
    onOpenChangeLog: () -> Unit = {},
    onOpenLicense: () -> Unit = {},
    onNavigate: (String) -> Unit,
    onBack: () -> Unit,
    initialScrollPosition: Pair<Int, Int>? = null,
    onScrollPositionChanged: (Pair<Int, Int>) -> Unit = {},
    modernPresentation: Boolean = false,
    stateStore: com.valoser.futacha.shared.state.AppStateStore? = null,
    /**
     * The AppStateStore that owns the boards (ふたちゃ, ふたばー風); null where the compatibility store does (としあき(仮)).
     * The boards a restore brings are added to it, or the next board synchronisation drops them.
     */
    restoreBoardsInto: com.valoser.futacha.shared.state.AppStateStore? = null,
    /**
     * Outlives this screen (the app's): a restore, a font's copy or a cache clear goes on to its end when the screen is
     * left, instead of being cancelled half way (L58). Null runs them on this screen, as before.
     */
    lastingScope: com.valoser.futacha.shared.ui.LastingWork? = null,
    /** The app's notice: a result that comes after this screen is left is told there (L58). */
    onLastingNotice: (String) -> Unit = {},
    /** Opens あいもげのイベントカレンダー (a row of ふたちゃ拡張); null = the row does nothing. */
    onOpenAimogeCalendar: (() -> Unit)? = null,
    /** ふたちゃ's settings: the 読み上げ page shows its 引用文 switches (may 1449267646). */
    futachaSpeechQuoteOptions: Boolean = false
) {
    val compositionLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val settingsLastingWork = lastingScope ?: compositionLastingWork
    com.valoser.futacha.shared.ui.privacy.PrivacySettingsExemption()
    if (path == "speech") {
        ToshiakiSpeechSettingsScreen(store, preferences, onBack, futachaQuoteOptions = futachaSpeechQuoteOptions)
        return
    }
    if (path == "aimoge") {
        com.valoser.futacha.shared.ui.aimoge.AimogeSettingsDialog(store, onDismiss = onBack)
        return
    }
    val profileController = LocalExperienceProfileUiController.current
    val scope = rememberCoroutineScope()
    val appStateSettings = rememberCompatAppStateSettings(stateStore)
    val settingsDialogs = remember(path) { ToshiakiSettingsDialogState() }
    var appStateDialog by settingsDialogs.appStateDialogState
    val calendarBoards by store.boards.collectAsStateWithLifecycle(emptyList())
    val calendarOffered = com.valoser.futacha.shared.ui.aimoge.aimogeEventCalendarAvailable(calendarBoards.map { it.canonicalUrl })
    val groups = remember(path, appVersion, modernPresentation, stateStore != null, calendarOffered) {
        if (path == "backup" && modernPresentation) {
            listOf("バックアップ" to (toshiakiRootSettingsGroups(appVersion).first { it.first == "バックアップ" }.second +
                ToshiakiSettingEntry("旧版設定・NGの復元", "keyword.cfg / setting.cfg を読み込む")))
        } else if (path == "ptmt" && modernPresentation) {
            listOf("Cookie" to listOf(
                ToshiakiSettingEntry("ptmtクッキーの編集", "", preferenceKey = "ptmtEditor"),
                ToshiakiSettingEntry("クッキーの再取得", "", preferenceKey = TOSHIAKI_COOKIE_REACQUIRE_KEY)
            ))
        } else if (path == "root") {
            toshiakiRootSettingsGroups(appVersion, includeAppStateEntries = stateStore != null && !modernPresentation)
        } else toshiakiSettingsGroups(path, modernPresentation, includeAppStateEntries = stateStore != null && !modernPresentation)
    }.let { if (calendarOffered) it else toshiakiWithoutAimogeBoardRows(it) }
    var modeDialog by remember { mutableStateOf(false) }
    var ascii2dEndpointDialog by settingsDialogs.ascii2dEndpointDialogState
    var editingEntry by settingsDialogs.editingEntryState
    var directoryMenuEntry by settingsDialogs.directoryMenuEntryState
    var backgroundAlwaysNotice by settingsDialogs.backgroundAlwaysNoticeState
    var savedValues by remember(path, preferences) {
        mutableStateOf(toshiakiSettingsSavedValues(path, groups, preferences))
    }
    val settingsStorage = remember(path) { ToshiakiSettingsStorageState() }
    var autoSaveUsageBytes by settingsStorage.autoSaveUsageBytesState
    var threadCacheUsageBytes by settingsStorage.threadCacheUsageBytesState
    var confirmThreadCacheClear by settingsDialogs.confirmThreadCacheClearState
    val threadCacheClearInProgress by ToshiakiSettingsWork.threadCacheClear
    var attachmentCacheUsageBytes by settingsStorage.attachmentCacheUsageBytesState
    var imageCacheUsage by settingsStorage.imageCacheUsageState
    val cacheLocationChangeInProgress by ToshiakiSettingsWork.cacheLocationChange
    var cacheAvailableBytes by settingsStorage.cacheAvailableBytesState
    var confirmImageCacheClear by settingsDialogs.confirmImageCacheClearState
    val imageCacheClearInProgress by ToshiakiSettingsWork.imageCacheClear
    var confirmAttachmentClear by settingsDialogs.confirmAttachmentClearState
    val attachmentClearInProgress by ToshiakiSettingsWork.attachmentClear
    var archiveReportEnabled by remember(path, preferences[ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY]) {
        mutableStateOf(preferences[ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY] == "ON")
    }
    var archiveReportStats by settingsStorage.archiveReportStatsState
    val archiveReportSettingInProgress by ToshiakiSettingsWork.archiveReportSetting
    var confirmArchiveReportClear by settingsDialogs.confirmArchiveReportClearState
    val archiveReportClearInProgress by ToshiakiSettingsWork.archiveReportClear
    var archiveReportInfoOpen by settingsDialogs.archiveReportInfoOpenState
    var backupMessage by settingsStorage.backupMessageState
    var backupInProgress by ToshiakiSettingsWork.backup
    var backupDates by remember(path, preferences) {
        mutableStateOf(
            listOfNotNull(
                TOSHIAKI_BACKUP_SETTING_IMPORT_DATE_KEY,
                TOSHIAKI_BACKUP_SETTING_EXPORT_DATE_KEY,
                TOSHIAKI_BACKUP_KEYWORD_IMPORT_DATE_KEY,
                TOSHIAKI_BACKUP_KEYWORD_EXPORT_DATE_KEY
            ).mapNotNull { key -> preferences[key]?.let { key to it } }.toMap()
        )
    }
    var referenceVersionMessage by settingsStorage.referenceVersionMessageState
    var infoDialog by settingsDialogs.infoDialogState
    var transientNotice by settingsStorage.transientNoticeState
    /** Best effort: a failed date write must not turn a finished restore into an error. */
    suspend fun recordCompatBackupDate(kind: String) {
        val key = toshiakiBackupDatePreferenceKey(kind) ?: return
        val timestamp = formatCompatBackupTimestamp(Clock.System.now().toEpochMilliseconds())
        runSuspendCatchingPreservingCancellation { settingsLastingWork.async { store.savePreference(key, timestamp) }.await() }
            .onSuccess { backupDates = backupDates + (key to timestamp) }
            .onFailure { failure -> Logger.e("CompatSettings", "Failed to record backup date", failure) }
    }

    val screenPresent = remember { booleanArrayOf(true) }
    DisposableEffect(Unit) { onDispose { screenPresent[0] = false } }
    // Told on this screen, or, once it has been left, as the app's notice (L58).
    fun tell(message: String, onScreen: (String) -> Unit) {
        if (screenPresent[0]) onScreen(message) else onLastingNotice(message)
    }
    /** [running] (one of [ToshiakiSettingsWork]) is set while [block] runs, and cleared however it ends ([launchMarkedWork]). */
    fun launchSettingsSafely(running: androidx.compose.runtime.MutableState<Boolean>? = null, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit) {
        val _ = launchMarkedWork((lastingScope ?: compositionLastingWork).asScope, running, onFailure = { failure ->
            Logger.e("CompatSettings", "Settings operation failed", failure)
            tell("操作に失敗しました: ${failure.message.orEmpty()}") { transientNotice = it }
        }, block = block)
    }
    val shownSaves = remember(path) { ToshiakiShownSettingSaves() }
    val latestPreferences by rememberUpdatedState(preferences)
    /**
     * Saves a setting the person changed. [shown] says how the screen shows it; when the save fails and no later change
     * of [keys] was asked meanwhile, a copy the screen holds goes back to the store's value, and the failure is said
     * ([tellFailure], or the screen's notice). [keys] are the preference keys [save] writes.
     */
    fun saveShownSetting(
        keys: Set<String>,
        shown: ToshiakiShownSetting,
        running: androidx.compose.runtime.MutableState<Boolean>? = null,
        tellFailure: ((Throwable) -> Unit)? = null,
        @com.valoser.futacha.shared.util.OutlivesTheScreen save: suspend () -> Unit,
    ) {
        val ticket = shownSaves.ask(keys)
        launchSettingsSafely(running) {
            try {
                save()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                val putsBack = shown is ToshiakiShownSetting.SavedValue || shown is ToshiakiShownSetting.Copy
                if (putsBack && shownSaves.isLatest(keys, ticket)) {
                    val committed = runSuspendCatchingPreservingCancellation { store.preferences.first() }
                        .getOrElse { latestPreferences }
                    when (shown) {
                        ToshiakiShownSetting.FromStore, ToshiakiShownSetting.AfterSave -> Unit
                        is ToshiakiShownSetting.SavedValue -> savedValues = toshiakiSavedValuesPutBack(
                            savedValues, shown.displayKey, toshiakiSettingsSavedValues(path, groups, committed)
                        )
                        is ToshiakiShownSetting.Copy -> shown.putBack(committed)
                    }
                }
                if (tellFailure == null) throw failure
                Logger.e("CompatSettings", "Settings save failed", failure)
                tellFailure(failure)
            }
        }
    }
    val settingsSaves = object : ToshiakiSettingsSaves {
        override fun launchSave(running: androidx.compose.runtime.MutableState<Boolean>?, block: suspend () -> Unit) = launchSettingsSafely(running, block)
        override fun saveShown(
            keys: Set<String>,
            shown: ToshiakiShownSetting,
            running: androidx.compose.runtime.MutableState<Boolean>?,
            tellFailure: ((Throwable) -> Unit)?,
            save: suspend () -> Unit,
        ) = saveShownSetting(keys, shown, running, tellFailure, save)
    }
    var cacheEnabled by remember(path, preferences[TOSHIAKI_CACHE_ENABLED_KEY]) {
        mutableStateOf(preferences[TOSHIAKI_CACHE_ENABLED_KEY] == "ON")
    }
    var cacheBaseUrl by remember(path, preferences[TOSHIAKI_CACHE_BASE_URL_KEY]) {
        mutableStateOf(preferences[TOSHIAKI_CACHE_BASE_URL_KEY].orEmpty())
    }
    val cacheEnabledShown = ToshiakiShownSetting.Copy { committed -> cacheEnabled = committed[TOSHIAKI_CACHE_ENABLED_KEY] == "ON" }
    var cacheStatus by remember(path, preferences[TOSHIAKI_CACHE_STATUS_KEY]) {
        mutableStateOf(preferences[TOSHIAKI_CACHE_STATUS_KEY])
    }
    var cacheWarningOpen by settingsDialogs.cacheWarningOpenState
    var cacheEndpointDialogOpen by settingsDialogs.cacheEndpointDialogOpenState
    var cacheEndpointDraft by settingsDialogs.cacheEndpointDraftState
    var cacheEndpointError by settingsDialogs.cacheEndpointErrorState
    var customFontDialogOpen by settingsDialogs.customFontDialogOpenState
    var customFontName by remember(path, preferences) {
        mutableStateOf(
            toshiakiSettingsSavedValues(path, groups, preferences)["dummyCustomFont"]
                .orEmpty()
                .ifBlank { "デフォルト" }
        )
    }
    var cookieReacquireConfirm by settingsDialogs.cookieReacquireConfirmState
    var ptmtConfigured by settingsDialogs.ptmtConfiguredState
    var selectedCustomSearchEngines by remember(path, preferences[TOSHIAKI_CUSTOM_IMAGE_SEARCH_KEY]) {
        mutableStateOf(
            parseCompatImageSearchTargets(preferences[TOSHIAKI_CUSTOM_IMAGE_SEARCH_KEY]).toSet()
        )
    }
    val imageLoader = LocalFutachaImageLoader.current
    val catalogImageLoader = LocalFutachaCatalogImageLoader.current
    val platformContext = LocalPlatformContext.current
    // Asked off the main thread: getExternalFilesDirs is a disk and storage service call (hundreds of ms), and it ran in
    // composition on every settings page. False (no SD card offered) until it answers.
    val removableCacheAvailable by produceState(false, platformContext) {
        value = withContext(AppDispatchers.io) { isPlatformRemovableCacheAvailable(platformContext) }
    }
    LaunchedEffect(editingEntry?.preferenceKey, platformContext, removableCacheAvailable) {
        if (editingEntry?.preferenceKey !in setOf(
                "dummyImageCacheLocation",
                "dummyCatalogImageCacheLocation"
            )
        ) return@LaunchedEffect
        cacheAvailableBytes = withContext(AppDispatchers.io) {
            CompatibilityCacheLocation.entries.associateWith { location ->
                if (location == CompatibilityCacheLocation.EXTERNAL_SD && !removableCacheAvailable) {
                    null
                } else {
                    getPlatformCacheAvailableBytes(platformContext, location)
                }
            }
        }
    }
    val openUrl = rememberUrlLauncher()
    val launchBackupFilePicker = com.valoser.futacha.shared.ui.board.rememberPurposeAttachmentPickerLauncher(
        preference = AttachmentPickerPreference.DOCUMENT,
        mimeType = "*/*",
        maxBytes = MAX_COMPAT_SETTINGS_BACKUP_BYTES.toLong(),
        onImageSelected = { selected, purpose ->
            // What the picker was opened for came back with the file (saved with the wait, not screen state).
            val backupKind = ToshiakiFileBackupPurpose.of(purpose)?.wire ?: return@rememberPurposeAttachmentPickerLauncher
            if (backupInProgress) return@rememberPurposeAttachmentPickerLauncher
            // On from now until the work ends however it ends, also when it is cancelled before it starts.
            launchSettingsSafely(ToshiakiSettingsWork.backup) {
              run {
                // Decoding/validating a backup of up to 2MB and the restore
                // itself must not run on the UI thread. The board synchronization waits for the restore and the
                // boards it brings (D-B1), so a restored board is not deleted again in between (D1).
                var restoredHistoryUrls = emptySet<String>()
                val result = withSharedBoardsRestore(
                    store, restoreBoardsInto.takeIf { modernPresentation }, keep = { it.isSuccess && backupKind != "ng" },
                    historyStore = restoreBoardsInto ?: stateStore, restoredHistoryUrls = { restoredHistoryUrls }
                ) {
                  withContext(AppDispatchers.parsing) { runSuspendCatchingPreservingCancellation {
                    val raw = selected.bytes.decodeToString()
                    if (backupKind == "ng") {
                        val currentPayload = runCatching { decodeCompatWatchNgBackup(raw) }
                            .recoverCatching { decodeCompatSettingsBackup(raw).watchAndNgOnly() }
                        if (currentPayload.isSuccess) {
                            val report = store.importSettingsBackup(
                                encodeCompatSettingsBackup(currentPayload.getOrThrow()),
                                restoreUserSettings = true,
                                restoreNgRules = true
                            )
                            toshiakiBackupSuccessMessage(backupKind, report)
                        } else {
                            // 改修版/旧としあき(仮) exports a single
                            // Base64(JSON) keyword.cfg. Accept that file from
                            // the ordinary NG picker instead of requiring a
                            // separately selected directory.
                            val legacy = decodeCompatLegacyBackup(raw)
                            require(legacy.fileType == "keyword") { "旧版の keyword.cfg を選択してください" }
                            importCompatLegacyBackupData(
                                store = store,
                                backups = listOf(legacy),
                                boards = store.boards.first()
                            )
                        }
                    } else {
                        val payload = decodeCompatSettingsBackup(raw).settingsOnly()
                        restoredHistoryUrls = payload.history.mapTo(hashSetOf()) { it.canonicalUrl }
                        val report = store.importSettingsBackup(
                            encodeCompatSettingsBackup(payload),
                            restoreUserSettings = true,
                            restoreNgRules = false
                        )
                        toshiakiBackupSuccessMessage(backupKind, report)
                    }
                  } }
                }
                if (result.isSuccess) recordCompatBackupDate(backupKind)
                tell(result.getOrElse { error -> toshiakiBackupFailureMessage(backupKind, error) }) { backupMessage = it }
              }
            }
        }
    )
    val downloadDirectoryPicker = rememberDirectoryPickerLauncher(
        onDirectorySelected = { location ->
            // The setting shows the folder once it is stored, not before (a failed save keeps the one in use).
            val value = location.toRawString()
            runSuspendCatchingPreservingCancellation {
                store.savePreference(classicPreferenceStorageKey("storage", "dummyDownloadDir"), value)
            }.onSuccess { savedValues = savedValues + ("dummyDownloadDir" to value) }.onFailure { failure ->
                Logger.e("CompatSettings", "Settings operation failed", failure)
                tell("操作に失敗しました: ${failure.message.orEmpty()}") { transientNotice = it }
            }
        },
        use = FolderUse.SETTING,
    )
    val drawingDirectoryPicker = rememberDirectoryPickerLauncher(
        onDirectorySelected = { location ->
            // The setting shows the folder once it is stored, not before (a failed save keeps the one in use).
            val value = location.toRawString()
            runSuspendCatchingPreservingCancellation {
                store.savePreference(classicPreferenceStorageKey("storage", "dummyDrawingDir"), value)
            }.onSuccess { savedValues = savedValues + ("dummyDrawingDir" to value) }.onFailure { failure ->
                Logger.e("CompatSettings", "Settings operation failed", failure)
                tell("操作に失敗しました: ${failure.message.orEmpty()}") { transientNotice = it }
            }
        },
        use = FolderUse.SETTING,
    )
    val launchBackupDirectoryPicker = com.valoser.futacha.shared.ui.board.rememberPurposeDirectoryPickerLauncher(
        onDirectorySelected = { location, purpose ->
            // What the picker was opened for came back with the folder (saved with the wait, not screen state): a
            // folder chosen for a save is only ever written to.
            val picked = ToshiakiFolderBackupPurpose.of(purpose) ?: return@rememberPurposeDirectoryPickerLauncher
            if (backupInProgress) return@rememberPurposeDirectoryPickerLauncher
            val kind = picked.wire
            launchSettingsSafely(ToshiakiSettingsWork.backup) {
              run {
                // Saving a backup restores nothing; the old app's files can bring boards, and the board
                // synchronization waits for them (D-B1, see the file picker above).
                val restoring = picked == ToshiakiFolderBackupPurpose.LEGACY
                val result = withSharedBoardsRestore(
                    store, restoreBoardsInto.takeIf { modernPresentation && restoring }, keep = { restoring && it.isSuccess },
                    historyStore = restoreBoardsInto ?: stateStore, restoredHistoryUrls = { emptySet() }
                ) {
                  withContext(AppDispatchers.parsing) { runSuspendCatchingPreservingCancellation {
                    when (picked) {
                        ToshiakiFolderBackupPurpose.LEGACY -> importCompatLegacyBackup(store, fileSystem, location, store.boards.first())
                        ToshiakiFolderBackupPurpose.SAVE_SETTINGS, ToshiakiFolderBackupPurpose.SAVE_NG -> {
                            val file = store.exportSettingsBackupPart(
                                if (picked == ToshiakiFolderBackupPurpose.SAVE_SETTINGS) SettingsBackupPart.SETTINGS else SettingsBackupPart.WATCH_AND_NG
                            )
                            val name = if (picked == ToshiakiFolderBackupPurpose.SAVE_SETTINGS) CLASSIC_SETTINGS_BACKUP_FILE_NAME else CLASSIC_WATCH_NG_BACKUP_FILE_NAME
                            // Written beside the earlier backup and swapped in only once whole: a write that fails keeps
                            // the earlier backup (it was written over in place in a chosen folder, and lost when it failed).
                            val written = toshiakiWriteBackupFile(fileSystem ?: error("ファイルシステムを利用できません"), location, name, file.payload)
                            toshiakiBackupSuccessMessage(kind) + (if (written != name) "\nファイル名: $written" else "") +
                                (if (file.unrestorableRows > 0) "\n壊れていて復元できないタブと履歴${file.unrestorableRows}件は入れていません" else "")
                        }
                    }
                  } }
                }
                if (result.isSuccess) recordCompatBackupDate(kind)
                val message = result.getOrElse { error -> toshiakiBackupFailureMessage(kind, error) }
                tell(message) { backupMessage = it }
              }
            }
        },
        // A backup folder is used once: an old app's backup is only read (a write-protected card works), a save only
        // written, and neither keeps a grant. A purpose that is not known is read-only, as nothing is done for it.
        use = { purpose -> ToshiakiFolderBackupPurpose.of(purpose)?.use ?: FolderUse.READ_ONCE },
    )
    val backupDirectoryPicker: (ToshiakiFolderBackupPurpose) -> Unit = { purpose -> val _ = launchBackupDirectoryPicker(purpose.wire) }
    val backupFilePicker: (ToshiakiFileBackupPurpose) -> Unit = { purpose -> launchBackupFilePicker(purpose.wire) }
    val launchCustomFontPicker = rememberCompatFontPickerLauncher(
        onSelected = { selected, asked ->
            val extension = selected.fileName.substringAfterLast('.', "").lowercase()
            if (extension !in setOf("ttf", "otf")) {
                infoDialog = "フォントファイルではありません"
            } else if (fileSystem == null) {
                infoDialog = "フォントの保存先を利用できません"
            } else {
                launchSettingsSafely {
                    runSuspendCatchingPreservingCancellation {
                        // The new file is written first, so a failed copy keeps the old font; it is named
                        // before the other file goes (every mode loads the file its name points to). The file
                        // and its name together, even when the screen goes meanwhile.
                        changeCompatCustomFont(asked) {
                            setCompatCustomFont(store, fileSystem, selected.fileName, selected.bytes)
                        }
                    }.onSuccess { made ->
                        // A newer change (another font, リセット) was asked for meanwhile: it decides.
                        if (made == null) return@onSuccess
                        customFontName = selected.fileName
                        savedValues = savedValues + ("dummyCustomFont" to selected.fileName)
                        tell("アプリを再起動してください") { transientNotice = it }
                    }.onFailure {
                        tell("フォントのコピーに失敗しました") { infoDialog = it }
                    }
                }
            }
        },
        onError = { infoDialog = it }
    )
    // Keep a separate scroll position for every settings level. The previous
    // implementation recreated the root LazyColumn after returning from a
    // child page, so the root jumped by the amount scrolled in that child
    // (#39). This mirrors the reference app's nested PreferenceActivity behavior
    // without sharing child offsets with the root page.
    val settingsListState = remember(path) {
        LazyListState(
            firstVisibleItemIndex = initialScrollPosition?.first ?: 0,
            firstVisibleItemScrollOffset = initialScrollPosition?.second ?: 0
        )
    }
    val latestOnScrollPositionChanged by rememberUpdatedState(onScrollPositionChanged)
    LaunchedEffect(path, settingsListState) {
        snapshotFlow {
            settingsListState.firstVisibleItemIndex to settingsListState.firstVisibleItemScrollOffset
        }.distinctUntilChanged().collect { position ->
            latestOnScrollPositionChanged(position)
        }
    }
    LaunchedEffect(path, groups) {
        if (path in setOf("root", "backup", "ptmt")) {
            archiveReportStats = runSuspendCatchingPreservingCancellation {
                store.archiveReportOutboxStats()
            }.getOrNull()
            ptmtConfigured = runSuspendCatchingPreservingCancellation {
                cookieRepository?.listCookies()?.any { cookie ->
                    cookie.name == "ptmt" && cookie.domain.trimStart('.').endsWith("2chan.net")
                } == true
            }.getOrDefault(false)
            return@LaunchedEffect
        }
        if (path == "network") {
            return@LaunchedEffect
        }
        if (path == "image_search") {
            return@LaunchedEffect
        }
        if (path == "storage") {
            autoSaveUsageBytes = fileSystem?.let { fs ->
                runSuspendCatchingPreservingCancellation {
                    com.valoser.futacha.shared.state.room.StoreFactory.savedThreadRepository(fs,
                        baseDirectory = com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY).getTotalSize()
                }.getOrNull()
            }
            threadCacheUsageBytes = runSuspendCatchingPreservingCancellation {
                store.threadSnapshotCacheUsageBytes()
            }.getOrNull()
            imageCacheUsage = withContext(AppDispatchers.io) {
                runSuspendCatchingPreservingCancellation {
                    val normalBytes = imageLoader.originalMediaCacheSizeBytes() + (imageLoader.diskCache?.size ?: 0L)
                    val catalogBytes = if (catalogImageLoader === imageLoader) 0L else {
                        (catalogImageLoader.diskCache?.size ?: 0L)
                    }
                    ClassicImageCacheUsage(normalBytes, catalogBytes)
                }.getOrNull()
            }
            attachmentCacheUsageBytes = runSuspendCatchingPreservingCancellation {
                toshiakiAttachmentCacheUsageBytes(fileSystem)
            }.getOrNull()
        }
    }
    // Keep Android gesture/3-button Back identical to the toolbar arrow.
    // This handler is inside the settings screen so it wins over the
    // compatibility workspace handler, including on Android 11 devices.
    BackHandler { onBack() }
    ToshiakiSettingsScaffold(
        settingsDialogs = settingsDialogs,
        appStateSettings = appStateSettings,
        archiveReportEnabledRef = StateRef({ archiveReportEnabled }, { archiveReportEnabled = it }),
        archiveReportSettingInProgressRef = StateRef({ archiveReportSettingInProgress }),
        settingsStorage = settingsStorage,
        attachmentClearInProgressRef = StateRef({ attachmentClearInProgress }),
        backupDatesRef = StateRef({ backupDates }, { backupDates = it }),
        backupDirectoryPicker = backupDirectoryPicker,
        backupFilePicker = backupFilePicker,
        backupInProgressRef = StateRef({ backupInProgress }, { backupInProgress = it }),
        cacheBaseUrlRef = StateRef({ cacheBaseUrl }, { cacheBaseUrl = it }),
        cacheEnabledRef = StateRef({ cacheEnabled }, { cacheEnabled = it }),
        cacheStatusRef = StateRef({ cacheStatus }, { cacheStatus = it }),
        cookieRepository = cookieRepository,
        customFontNameRef = StateRef({ customFontName }, { customFontName = it }),
        fileSystem = fileSystem,
        groups = groups,
        imageCacheClearInProgressRef = StateRef({ imageCacheClearInProgress }),
        isUpdateCheckEnabled = isUpdateCheckEnabled,
        saves = settingsSaves,
        modeDialogRef = StateRef({ modeDialog }, { modeDialog = it }),
        modernPresentation = modernPresentation,
        onArchiveReportEnabledChanged = onArchiveReportEnabledChanged,
        onBack = onBack,
        onNavigate = onNavigate,
        onOpenAimogeCalendar = onOpenAimogeCalendar,
        onOpenChangeLog = onOpenChangeLog,
        onOpenHelp = onOpenHelp,
        onOpenLicense = onOpenLicense,
        onOpenSavedThreads = onOpenSavedThreads,
        onUpdateCheckChanged = onUpdateCheckChanged,
        openUrl = openUrl,
        path = path,
        preferences = preferences,
        profileController = profileController,
        savedValuesRef = StateRef({ savedValues }, { savedValues = it }),
        selectedCustomSearchEnginesRef = StateRef({ selectedCustomSearchEngines }, { selectedCustomSearchEngines = it }),
        settingsListState = settingsListState,
        stateStore = stateStore,
        store = store,
        threadCacheClearInProgressRef = StateRef({ threadCacheClearInProgress }),
    )
    ToshiakiAppStateSettingDialogs(stateStore, appStateDialog, appStateSettings) { appStateDialog = null }
    if (confirmThreadCacheClear) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { if (!threadCacheClearInProgress) confirmThreadCacheClear = false },
            title = { Text("スレッドキャッシュのクリア") },
            text = { Text("保存済みのスレッド本文を削除します。タブ、履歴、下書き、元に戻すための一時データは削除されません。") },
            confirmButton = {
                TextButton(
                    enabled = !threadCacheClearInProgress,
                    onClick = {
                        launchSettingsSafely(ToshiakiSettingsWork.threadCacheClear) {
                            try {
                                clearThenRecount(
                                    clear = { store.clearThreadSnapshotCache() },
                                    recount = { store.threadSnapshotCacheUsageBytes() },
                                ) { threadCacheUsageBytes = it }
                            } finally {
                                // Closes however it ended: a failure is told by the screen, behind this window.
                                confirmThreadCacheClear = false
                            }
                        }
                    }
                ) { Text(if (threadCacheClearInProgress) "削除中…" else "削除する") }
            },
            dismissButton = {
                TextButton(
                    enabled = !threadCacheClearInProgress,
                    onClick = { confirmThreadCacheClear = false }
                ) { Text("キャンセル") }
            }
        ) }
    }
    directoryMenuEntry?.let { entry ->
        val isDownload = entry.preferenceKey == "dummyDownloadDir"
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { directoryMenuEntry = null },
            title = { Text(if (isDownload) "ダウンロード" else "手書き") },
            text = {
                Text(if (isDownload) "画像の保存などに利用します\n" else "手書き画像の保存に利用します\n")
            },
            confirmButton = {
                TextButton(onClick = {
                    directoryMenuEntry = null
                    if (isDownload) downloadDirectoryPicker() else drawingDirectoryPicker()
                }) { Text("フォルダ選択") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        savedValues = savedValues + (entry.preferenceKey to "")
                        directoryMenuEntry = null
                        val stored = classicPreferenceStorageKey("storage", entry.preferenceKey)
                        saveShownSetting(setOf(stored), ToshiakiShownSetting.SavedValue(entry.preferenceKey)) {
                            store.savePreference(
                                classicPreferenceStorageKey("storage", entry.preferenceKey),
                                ""
                            )
                        }
                    }) { Text("リセット") }
                    TextButton(onClick = { directoryMenuEntry = null }) { Text("キャンセル") }
                }
            }
        ) }
    }
    if (confirmImageCacheClear) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { if (!imageCacheClearInProgress) confirmImageCacheClear = false },
            title = { Text("画像キャッシュのクリア") },
            text = { Text("読み込み済みの画像キャッシュを削除します。保存した画像やスレッド本文は削除されません。") },
            confirmButton = {
                TextButton(
                    enabled = !imageCacheClearInProgress,
                    onClick = {
                        launchSettingsSafely(ToshiakiSettingsWork.imageCacheClear) {
                            try {
                                clearThenRecount(
                                    clear = { clearFutachaImageCaches(imageLoader, catalogImageLoader) },
                                    recount = {
                                        withContext(AppDispatchers.io) {
                                            val normalBytes = imageLoader.originalMediaCacheSizeBytes() + (imageLoader.diskCache?.size ?: 0L)
                                            val catalogBytes = if (catalogImageLoader === imageLoader) 0L else {
                                                (catalogImageLoader.diskCache?.size ?: 0L)
                                            }
                                            ClassicImageCacheUsage(normalBytes, catalogBytes)
                                        }
                                    },
                                ) { imageCacheUsage = it }
                            } finally {
                                // Closes however it ended: a failure is told by the screen, behind this window.
                                confirmImageCacheClear = false
                            }
                        }
                    }
                ) { Text(if (imageCacheClearInProgress) "削除中…" else "削除する") }
            },
            dismissButton = {
                TextButton(
                    enabled = !imageCacheClearInProgress,
                    onClick = { confirmImageCacheClear = false }
                ) { Text("キャンセル") }
            }
        ) }
    }
    if (confirmAttachmentClear) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { if (!attachmentClearInProgress) confirmAttachmentClear = false },
            title = { Text("その他のクリア") },
            text = { Text("投稿画面で一時保存された添付ファイルを削除します。編集中の下書きから添付を再利用できなくなります。") },
            confirmButton = {
                TextButton(
                    enabled = !attachmentClearInProgress,
                    onClick = {
                        launchSettingsSafely(ToshiakiSettingsWork.attachmentClear) {
                            try {
                                clearThenRecount(
                                    clear = { clearToshiakiPostAttachments(fileSystem) },
                                    recount = { toshiakiAttachmentCacheUsageBytes(fileSystem) },
                                ) { attachmentCacheUsageBytes = it }
                            } finally {
                                // Closes however it ended: a failure is told by the screen, behind this window.
                                confirmAttachmentClear = false
                            }
                        }
                    }
                ) { Text(if (attachmentClearInProgress) "削除中…" else "削除する") }
            },
            dismissButton = {
                TextButton(
                    enabled = !attachmentClearInProgress,
                    onClick = { confirmAttachmentClear = false }
                ) { Text("キャンセル") }
            }
        ) }
    }
    if (confirmArchiveReportClear) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { if (!archiveReportClearInProgress) confirmArchiveReportClear = false },
            title = { Text("通知データを削除") },
            text = {
                Text("未送信、再送待ち、受付済み、送信対象外の記録をすべて端末から削除します。この操作は元に戻せません。")
            },
            confirmButton = {
                TextButton(enabled = !archiveReportClearInProgress, onClick = {
                    launchSettingsSafely(ToshiakiSettingsWork.archiveReportClear) {
                        try {
                            clearThenRecount(
                                clear = { store.clearArchiveReportOutbox() },
                                recount = { store.archiveReportOutboxStats() },
                            ) { archiveReportStats = it ?: archiveReportStats }
                        } finally {
                            // Closes however it ended: a failure is told by the screen, behind this window.
                            confirmArchiveReportClear = false
                        }
                    }
                }) { Text(if (archiveReportClearInProgress) "削除中…" else "削除する") }
            },
            dismissButton = {
                TextButton(
                    enabled = !archiveReportClearInProgress,
                    onClick = { confirmArchiveReportClear = false },
                ) { Text("キャンセル") }
            }
        ) }
    }
    if (archiveReportInfoOpen) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { archiveReportInfoOpen = false },
            title = { Text("閲覧スレ通知について") },
            text = {
                Text(
                    "元サイトから正常に取得し、画面へ表示した対応板のスレURLを " +
                        "https://api.inqueuet.com へ通知します。HTML本文、画像、レス内容、閲覧時刻、" +
                        "利用者ID、端末ID、Cookieは送信しません。通常のHTTPS通信なので、送信元IPは" +
                        "サーバー側から確認可能です。OFFにすると新規登録と送信を停止し、既存データは" +
                        "削除操作をするまで端末内に保持します。"
                )
            },
            confirmButton = {
                TextButton(onClick = { archiveReportInfoOpen = false }) { Text("閉じる") }
            }
        ) }
    }
    if (cacheEndpointDialogOpen) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { cacheEndpointDialogOpen = false; cacheEndpointError = null },
            title = { Text("キャッシュサーバー接続先") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("空欄なら板ごとの <server>.inqueuet.com を使用します。HTTPSのサーバーrootを入力してください。")
                    TextField(
                        value = cacheEndpointDraft,
                        onValueChange = {
                            cacheEndpointDraft = fieldEdit(cacheEndpointDraft, it, 300)
                            cacheEndpointError = null
                        },
                        label = { Text("例: https://may.inqueuet.com") },
                        singleLine = true,
                        isError = cacheEndpointError != null,
                        supportingText = cacheEndpointError?.let { message -> { Text(message) } },
                        modifier = Modifier.fillMaxWidth().testTag("compat-cache-endpoint-field")
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val normalized = normalizeCompatCacheBaseUrl(cacheEndpointDraft)
                    if (cacheEndpointDraft.isNotBlank() && normalized == null) {
                        cacheEndpointError = "HTTPSのサーバーroot（https://ホスト名）を入力してください"
                    } else {
                        cacheBaseUrl = normalized.orEmpty()
                        saveShownSetting(setOf(TOSHIAKI_CACHE_BASE_URL_KEY), ToshiakiShownSetting.Copy { committed ->
                            cacheBaseUrl = committed[TOSHIAKI_CACHE_BASE_URL_KEY].orEmpty()
                        }) {
                            store.savePreference(TOSHIAKI_CACHE_BASE_URL_KEY, normalized.orEmpty())
                        }
                        cacheEndpointDialogOpen = false
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { cacheEndpointDialogOpen = false }) { Text("キャンセル") } }
        ) }
    }
    if (cacheWarningOpen) {
        ToshiakiCacheServerWarningDialog(
            onConfirm = {
                cacheWarningOpen = false
                cacheEnabled = true
                saveShownSetting(setOf(TOSHIAKI_CACHE_ENABLED_KEY), cacheEnabledShown) {
                    store.savePreference(TOSHIAKI_CACHE_ENABLED_KEY, "ON")
                }
            }
        )
    }
    if (backupMessage != null) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { backupMessage = null },
            title = { Text("バックアップ") },
            text = { Text(backupMessage.orEmpty()) },
            confirmButton = {
                TextButton(onClick = { backupMessage = null }) { Text("閉じる") }
            }
        ) }
    }
    if (referenceVersionMessage != null) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { referenceVersionMessage = null },
            text = { Text(referenceVersionMessage.orEmpty()) },
            confirmButton = {
                TextButton(onClick = { referenceVersionMessage = null }) { Text("閉じる") }
            }
        ) }
    }
    if (ascii2dEndpointDialog) {
        ToshiakiAscii2dRegistrationDialog(
            initialEndpoint = toshiakiAscii2dEndpoint(preferences),
            onDismiss = { ascii2dEndpointDialog = false },
            onRegister = { endpoint ->
                saveShownSetting(setOf(TOSHIAKI_ASCII2D_ENDPOINT_KEY, TOSHIAKI_ASCII2D_ENABLED_KEY), ToshiakiShownSetting.FromStore) {
                    saveToshiakiAscii2dRegistration(store, endpoint)
                    ascii2dEndpointDialog = false
                }
            },
            editing = true
        )
    }
    if (infoDialog != null) {
        val title = infoDialog.orEmpty()
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { infoDialog = null },
            title = { Text(title) },
            text = if (title == "バージョン") {
                {
                    Text(
                        "ふたちゃ $appVersion\n互換モードの設定バックアップ schema " +
                            "v${CURRENT_COMPAT_SETTINGS_BACKUP_VERSION}"
                    )
                }
            } else null,
            confirmButton = { TextButton(onClick = { infoDialog = null }) { Text("閉じる") } }
        ) }
    }
    if (modeDialog) {
        var selected by remember { mutableStateOf(profileController.activeProfile) }
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { modeDialog = false },
            title = { Text("モードの切り替え") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ExperienceProfile.selectableEntries.forEach { profile ->
                        Row(
                            modifier = Modifier.fillMaxWidth().combinedClickable(
                                onClick = { selected = profile },
                                onLongClick = {}
                            ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = selected == profile, onClick = { selected = profile })
                            Column(Modifier.padding(vertical = 8.dp)) {
                                Text(profile.displayName)
                                if (profile != ExperienceProfile.FUTACHA) {
                                    Text("非公式表示モード。元アプリや開発者との公式な関係はありません。", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    modeDialog = false
                    if (selected != profileController.activeProfile) profileController.requestSwitch(selected)
                }) { Text("切り替える") }
            },
            dismissButton = { TextButton(onClick = { modeDialog = false }) { Text("キャンセル") } }
        ) }
    }
    ToshiakiSettingsEditDialogHost(
        settingsDialogs = settingsDialogs,
        settingsStorage = settingsStorage,
        imageLoader = imageLoader,
        saves = settingsSaves,
        path = path,
        removableCacheAvailable = removableCacheAvailable,
        savedValuesRef = StateRef({ savedValues }, { savedValues = it }),
        store = store,
        tell = { message, onScreen -> tell(message, onScreen) },
    )
    if (cacheLocationChangeInProgress) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = {},
            title = { Text("変更中") },
            text = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    Text("画像キャッシュの保存先を変更しています")
                }
            },
            confirmButton = {}
        ) }
    }
    ToshiakiSettingsPtmtDialogHost(
        cookieRepository = cookieRepository,
        saves = settingsSaves,
        settingsDialogs = settingsDialogs,
        settingsStorage = settingsStorage,
        path = path,
    )
    if (cookieReacquireConfirm) {
        val repository = cookieRepository
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { cookieReacquireConfirm = false },
            title = { Text("クッキーの再取得") },
            text = { Text(TOSHIAKI_COOKIE_REACQUIRE_TEXT) },
            confirmButton = {
                TextButton(
                    modifier = Modifier.testTag("compat-cookie-reacquire-ok"),
                    onClick = {
                        cookieReacquireConfirm = false
                        if (repository != null) launchSettingsSafely {
                            val removed = runSuspendCatchingPreservingCancellation { toshiakiReacquireFutabaCookies(repository) }.getOrNull()
                            tell(if (removed == null) "クッキーを再取得できませんでした" else "再取得しました") { transientNotice = it }
                        }
                    }
                ) { Text("再取得") }
            },
            dismissButton = { TextButton(onClick = { cookieReacquireConfirm = false }) { Text("キャンセル") } }
        ) }
    }
    if (customFontDialogOpen) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { customFontDialogOpen = false },
            title = { Text("カスタムフォント") },
            confirmButton = {
                TextButton(onClick = {
                    customFontDialogOpen = false
                    launchCustomFontPicker()
                }) { Text("選択") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        customFontDialogOpen = false
                        val asked = newSharedFontChange()
                        launchSettingsSafely {
                            runSuspendCatchingPreservingCancellation {
                                // The name first, then the files: a failed save of the name keeps the font.
                                changeCompatCustomFont(asked) { resetCompatCustomFont(store, fileSystem) }
                            }.onSuccess { made ->
                                if (made == null) return@onSuccess
                                customFontName = "デフォルト"
                                savedValues = savedValues + ("dummyCustomFont" to "デフォルト")
                                tell("アプリを再起動してください") { transientNotice = it }
                            }.onFailure {
                                tell("既存フォントの削除に失敗しました") { infoDialog = it }
                            }
                        }
                    }) { Text("リセット") }
                    TextButton(onClick = { customFontDialogOpen = false }) { Text("キャンセル") }
                }
            }
        ) }
    }
    with(settingsStorage.transientNoticeState) { EndsAfter { 2_000 } }
    transientNotice?.let { notice ->
        FutachaAppLockAwareWindow { Popup(
            alignment = Alignment.BottomCenter,
            offset = IntOffset(0, -96),
            properties = PopupProperties(focusable = false)
        ) {
            Surface(
                modifier = Modifier.testTag("compat-settings-transient-notice"),
                color = Color(0xE62B2B2B),
                contentColor = Color.White,
                shape = RoundedCornerShape(4.dp),
                shadowElevation = 6.dp
            ) {
                Text(notice, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
            }
        } }
    }
    backgroundAlwaysNotice?.let { entry ->
        val message = if (entry.preferenceKey == "backgroundThreadExistCheck") {
            "しばらく更新されていないスレッドを確認して履歴に反映させます\n" +
                "落ちたスレを明確にしておけば履歴の管理や更新の確認に役立ちます\n" +
                "常に確認する場合は通信量などに十分注意してください"
        } else {
            "カタログからレス数を取得して更新分を履歴やツールバーに反映させます\n" +
                "常に確認する場合は通信量などに十分注意してください"
        }
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { backgroundAlwaysNotice = null },
            title = { Text("注意事項") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { backgroundAlwaysNotice = null }) { Text("OK") }
            }
        ) }
    }
}

@Composable
internal fun ToshiakiCacheServerWarningDialog(
    onConfirm: () -> Unit
) {
    FutachaAppLockAwareWindow { AlertDialog(
        // reference app explicitly disables both Back and outside dismissal.
        onDismissRequest = {},
        title = { Text("確認") },
        text = {
            Text(
                "サーバーが事前に取得したスレッドのページを取得します\n" +
                    "実際のスレッドより少し古い事があります\n詳しい仕様と注意点はヘルプを確認して下さい"
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("OK") } }
    ) }
}

@Composable
internal fun ToshiakiHelpScreen(
    onBack: () -> Unit,
    onOpenChangeLog: (() -> Unit)? = null,
    appVersion: String = com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures.current?.appVersion.orEmpty()
) {
    val openUrl = rememberUrlLauncher()
    val palette = LocalCompatibilityPalette.current
    val helpHtml = remember(palette) { toshiakiReferenceHelpHtml(palette) }
    var reportOpen by remember { mutableStateOf(false) }
    var operationGuideOpen by remember { mutableStateOf(false) }
    if (operationGuideOpen) com.valoser.futacha.shared.ui.board.ModeOperationGuideDialog(
        com.valoser.futacha.shared.mode.LocalExperienceProfileUiController.current.activeProfile,
        onDismiss = { operationGuideOpen = false })
    // The mode's own scheme name when its theme gives one (L35: only としあき(仮)'s six schemes were matched).
    val modeThemeName = com.valoser.futacha.shared.ui.board.LocalBugReportThemeName.current
    if (reportOpen) com.valoser.futacha.shared.ui.board.BugReportDialog(appVersion,
        modeThemeName ?: listOf("default" to "標準", "mono" to "モノクロ", "futaba" to "ふたば", "blue" to "ブルー", "pink" to "ピンク", "black" to "ブラック")
            .firstOrNull { toshiakiPaletteFor(it.first).chrome == palette.chrome }?.second ?: "カスタム", onDismiss = { reportOpen = false })
    Scaffold(
        containerColor = palette.background,
        topBar = {
            TopAppBar(
                expandedHeight = 56.dp,
                title = { Text(CLASSIC_REFERENCE_HELP_TITLE, modifier = Modifier.padding(start = 16.dp)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                },
                actions = {
                    TextButton(onClick = { reportOpen = true }, modifier = Modifier.testTag("help-report-bug")) {
                        Text("不具合を報告", color = SecondaryChromeContent)
                    }
                    IconButton(onClick = {
                        onOpenChangeLog?.invoke()
                            ?: openUrl("https://github.com/inqueuet/futacha/releases")
                    }) {
                        Icon(Icons.Filled.History, contentDescription = "変更履歴")
                    }
                    IconButton(onClick = {
                        openUrl(toshiakiCurrentStoreUrl())
                    }) {
                        Icon(Icons.Filled.BusinessCenter, contentDescription = "ストア")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = SecondaryTeal,
                    titleContentColor = SecondaryChromeContent,
                    navigationIconContentColor = SecondaryChromeContent,
                    actionIconContentColor = SecondaryChromeContent
                )
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
        TextButton(onClick = { operationGuideOpen = true }, modifier = Modifier.fillMaxWidth().testTag("help-operation-guide")) {
            Text("操作ガイド：書き込み・添付・保存・戻る", color = toshiakiHelpEntryColor(palette))
        }
        SearchableHelpContent(
            html = helpHtml,
            modifier = Modifier
                .fillMaxWidth().weight(1f)
                .testTag("help-screen"),
            onLinkClicked = openUrl
        )
        }
    }
}

@Composable
internal fun ToshiakiPreferenceRow(
    modifier: Modifier = Modifier,
    title: String,
    summary: String,
    enabled: Boolean,
    checked: Boolean? = null,
    onCheckedChange: ((Boolean) -> Unit)? = null,
    onClick: () -> Unit
) {
    val palette = LocalCompatibilityPalette.current
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = if (summary.isBlank()) 54.dp else 73.dp).clickable(
            enabled = enabled,
            onClick = onClick
        ).padding(horizontal = 16.dp, vertical = if (checked == null) 11.dp else 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, color = if (enabled) palette.uiPrimaryText else palette.uiSecondaryText)
            if (summary.isNotBlank()) {
                Text(
                    summary,
                    fontSize = 12.sp,
                    color = palette.uiSecondaryText
                )
            }
        }
        if (checked != null) {
            Checkbox(
                checked = checked,
                onCheckedChange = if (enabled) onCheckedChange else null,
                modifier = Modifier.size(32.dp),
                colors = CheckboxDefaults.colors(
                    checkedColor = SecondaryTeal,
                    uncheckedColor = palette.uiPrimaryText,
                    checkmarkColor = SecondaryChromeContent
                )
            )
        }
    }
}

/**
 * What the shared settings screen has running (L165). Since L58 that work outlives the screen, so these are kept
 * beside it rather than in it: the screen opened again shows 「削除中…」 / 「復元中…」 and does not start the same
 * work a second time. Each is set when its work starts and cleared in its `finally`, so it is true only while the
 * work runs.
 */
/**
 * Runs [block] in [scope] with [running] on from this call until the work ends, however it ends: an answer, a failure
 * ([onFailure], not thrown on), a cancel while it runs, or a cancel before it starts (a `finally` inside the block never
 * runs then, and the flag, shared by every settings screen of the process, stayed on for good). The flag is cleared
 * once, on the scope's dispatcher ([launchAlwaysCleaning]).
 */
internal fun launchMarkedWork(
    scope: kotlinx.coroutines.CoroutineScope,
    running: androidx.compose.runtime.MutableState<Boolean>?,
    onFailure: (Throwable) -> Unit,
    block: suspend () -> Unit,
): kotlinx.coroutines.Job {
    running?.value = true
    return scope.launchAlwaysCleaning(cleanUp = { running?.value = false }) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            onFailure(failure)
        }
    }
}

internal object ToshiakiSettingsWork {
    val backup = mutableStateOf(false)
    val threadCacheClear = mutableStateOf(false)
    val imageCacheClear = mutableStateOf(false)
    val attachmentClear = mutableStateOf(false)
    val cacheLocationChange = mutableStateOf(false)
    val archiveReportSetting = mutableStateOf(false)
    val archiveReportClear = mutableStateOf(false)
}

/**
 * A clear the person asked for. Its failure goes on to the caller (the settings screen's safe launcher says it, and the
 * dialog stays open to try again); what is left is read again whether the clear went through or not, and is null when
 * it cannot be read (shown as 「使用量を計算できません」), so a clear that failed part way is never shown as done.
 */
internal suspend fun <T : Any> clearThenRecount(
    clear: suspend () -> Unit,
    recount: suspend () -> T,
    shown: (T?) -> Unit,
) {
    val cleared = runSuspendCatchingPreservingCancellation { clear() }
    shown(runSuspendCatchingPreservingCancellation { recount() }.getOrNull())
    cleared.getOrThrow()
}

/**
 * TalkBack (owner 2026-12-09): a switch, check box or radio button reads its row's label with its state. Semantics only: the
 * touch area, ripple and look stay as they are. (A merging row would not do it: the control is a merging node of its own.)
 */
internal fun Modifier.toshiakiControlLabel(label: String): Modifier =
    semantics { contentDescription = label }

/** TalkBack: the label is read with its control ([toshiakiControlLabel]), so it is not a stop of its own. */
internal fun Modifier.toshiakiLabelReadByControl(): Modifier =
    semantics { hideFromAccessibility() }

/**
 * Writes a settings backup so that the earlier one is replaced only by a whole new one. Returns the name written: a
 * chosen folder that cannot swap in one step keeps the new backup under a dated name of its own.
 */
internal suspend fun toshiakiWriteBackupFile(
    fileSystem: com.valoser.futacha.shared.util.FileSystem,
    location: com.valoser.futacha.shared.model.SaveLocation,
    name: String,
    payload: String,
): String {
    val bytes = payload.encodeToByteArray()
    return fileSystem.writeByteStreamReplacing(location, name) { sink -> sink.write(bytes, 0, bytes.size) }.getOrThrow()
}
