@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BusinessCenter
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY
import com.valoser.futacha.shared.classic.formatCompatCacheUsage
import com.valoser.futacha.shared.classic.formatCompatImageCacheUsage
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey
import com.valoser.futacha.shared.mode.ExperienceProfileUiController
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.util.StateRef

/**
 * The settings screens' saves: both run on the settings screen's lasting work, so a setting the person changed is written
 * also when the screen is left meanwhile. An interface rather than function values, so the blocks carry the mark Lint
 * reads (`WorkOutlivingTheScreen`).
 */
internal interface ToshiakiSettingsSaves {
    fun launchSave(running: androidx.compose.runtime.MutableState<Boolean>?, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit)
    fun saveShown(
        keys: Set<String>,
        shown: ToshiakiShownSetting,
        running: androidx.compose.runtime.MutableState<Boolean>?,
        tellFailure: ((Throwable) -> Unit)?,
        @com.valoser.futacha.shared.util.OutlivesTheScreen save: suspend () -> Unit,
    )
}

@Composable
internal fun ToshiakiSettingsScaffold(
    settingsDialogs: ToshiakiSettingsDialogState,
    appStateSettings: ToshiakiAppStateSettingsState,
    archiveReportEnabledRef: StateRef<Boolean>,
    archiveReportSettingInProgressRef: StateRef<Boolean>,
    settingsStorage: ToshiakiSettingsStorageState,
    attachmentClearInProgressRef: StateRef<Boolean>,
    backupDatesRef: StateRef<Map<String, String>>,
    backupDirectoryPicker: (ToshiakiFolderBackupPurpose) -> Unit,
    backupFilePicker: (ToshiakiFileBackupPurpose) -> Unit,
    backupInProgressRef: StateRef<Boolean>,
    cacheBaseUrlRef: StateRef<String>,
    cacheEnabledRef: StateRef<Boolean>,
    cacheStatusRef: StateRef<String?>,
    cookieRepository: CookieRepository?,
    customFontNameRef: StateRef<String>,
    fileSystem: FileSystem?,
    groups: List<Pair<String, List<ToshiakiSettingEntry>>>,
    imageCacheClearInProgressRef: StateRef<Boolean>,
    isUpdateCheckEnabled: Boolean,
    saves: ToshiakiSettingsSaves,
    modeDialogRef: StateRef<Boolean>,
    modernPresentation: Boolean,
    onArchiveReportEnabledChanged: (Boolean) -> Unit,
    onBack: () -> Unit,
    onNavigate: (String) -> Unit,
    onOpenAimogeCalendar: (() -> Unit)?,
    onOpenChangeLog: () -> Unit,
    onOpenHelp: () -> Unit,
    onOpenLicense: () -> Unit,
    onOpenSavedThreads: () -> Unit,
    onUpdateCheckChanged: (Boolean) -> Unit,
    openUrl: (String) -> Unit,
    path: String,
    preferences: Map<String, String>,
    profileController: ExperienceProfileUiController,
    savedValuesRef: StateRef<Map<String, String>>,
    selectedCustomSearchEnginesRef: StateRef<Set<ToshiakiImageSearchTarget>>,
    settingsListState: LazyListState,
    stateStore: AppStateStore?,
    store: ClassicStore,
    threadCacheClearInProgressRef: StateRef<Boolean>,
) {
    var appStateDialog by settingsDialogs.appStateDialogState
    var archiveReportEnabled by archiveReportEnabledRef
    var archiveReportInfoOpen by settingsDialogs.archiveReportInfoOpenState
    val archiveReportSettingInProgress by archiveReportSettingInProgressRef
    var archiveReportStats by settingsStorage.archiveReportStatsState
    var ascii2dEndpointDialog by settingsDialogs.ascii2dEndpointDialogState
    var attachmentCacheUsageBytes by settingsStorage.attachmentCacheUsageBytesState
    val attachmentClearInProgress by attachmentClearInProgressRef
    var autoSaveUsageBytes by settingsStorage.autoSaveUsageBytesState
    var backupDates by backupDatesRef
    var backupInProgress by backupInProgressRef
    var cacheBaseUrl by cacheBaseUrlRef
    var cacheEnabled by cacheEnabledRef
    val cacheEnabledShown = ToshiakiShownSetting.Copy { committed -> cacheEnabled = committed[TOSHIAKI_CACHE_ENABLED_KEY] == "ON" }
    var cacheEndpointDialogOpen by settingsDialogs.cacheEndpointDialogOpenState
    var cacheEndpointDraft by settingsDialogs.cacheEndpointDraftState
    var cacheStatus by cacheStatusRef
    var cacheWarningOpen by settingsDialogs.cacheWarningOpenState
    var confirmArchiveReportClear by settingsDialogs.confirmArchiveReportClearState
    var confirmAttachmentClear by settingsDialogs.confirmAttachmentClearState
    var confirmImageCacheClear by settingsDialogs.confirmImageCacheClearState
    var confirmThreadCacheClear by settingsDialogs.confirmThreadCacheClearState
    var cookieReacquireConfirm by settingsDialogs.cookieReacquireConfirmState
    val openAimogeAnnouncements = com.valoser.futacha.shared.ui.aimoge.rememberAimogeAnnouncementsOpener()
    var customFontDialogOpen by settingsDialogs.customFontDialogOpenState
    var customFontName by customFontNameRef
    var directoryMenuEntry by settingsDialogs.directoryMenuEntryState
    var editingEntry by settingsDialogs.editingEntryState
    val imageCacheClearInProgress by imageCacheClearInProgressRef
    var imageCacheUsage by settingsStorage.imageCacheUsageState
    var modeDialog by modeDialogRef
    var ptmtCheck by settingsDialogs.ptmtCheckState
    var ptmtConfigured by settingsDialogs.ptmtConfiguredState
    var ptmtDialogOpen by settingsDialogs.ptmtDialogOpenState
    var ptmtMessage by settingsDialogs.ptmtMessageState
    var ptmtValue by settingsDialogs.ptmtValueState
    var referenceVersionMessage by settingsStorage.referenceVersionMessageState
    var savedValues by savedValuesRef
    var selectedCustomSearchEngines by selectedCustomSearchEnginesRef
    val threadCacheClearInProgress by threadCacheClearInProgressRef
    var threadCacheUsageBytes by settingsStorage.threadCacheUsageBytesState
    var transientNotice by settingsStorage.transientNoticeState
    fun launchSettingsSafely(running: androidx.compose.runtime.MutableState<Boolean>? = null, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit): Unit = saves.launchSave(running, block)
    /** Saves a setting the person changed; [shown] says how the screen shows it (see the settings screen). */
    fun saveShownSetting(
        keys: Set<String>,
        shown: ToshiakiShownSetting,
        running: androidx.compose.runtime.MutableState<Boolean>? = null,
        tellFailure: ((Throwable) -> Unit)? = null,
        @com.valoser.futacha.shared.util.OutlivesTheScreen save: suspend () -> Unit,
    ): Unit = saves.saveShown(keys, shown, running, tellFailure, save)
    Scaffold(
        containerColor = SecondaryBackground,
        topBar = {
            TopAppBar(
                expandedHeight = 56.dp,
                title = { Text(if (path == "root") "設定" else if (path == "backup") "バックアップ・復元" else if (path == "design" && modernPresentation) "フォント・タブ一覧" else path.toshiakiSettingsTitle(), modifier = Modifier.padding(start = 16.dp)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る") } },
                actions = {
                    if (path == "root") {
                        Row {
                            Box(Modifier.width(56.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
                                IconButton(onClick = onOpenChangeLog) {
                                    Icon(Icons.Filled.History, contentDescription = "更新情報", tint = SecondaryChromeContent)
                                }
                            }
                            Box(Modifier.width(56.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
                                IconButton(onClick = {
                                    openUrl(toshiakiCurrentStoreUrl())
                                }) {
                                    Icon(Icons.Filled.BusinessCenter, contentDescription = "ストア", tint = SecondaryChromeContent)
                                }
                            }
                            Box(Modifier.width(56.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
                                IconButton(onClick = onOpenHelp) {
                                    Icon(Icons.AutoMirrored.Filled.HelpOutline, contentDescription = "ヘルプ", tint = SecondaryChromeContent)
                                }
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = SecondaryTeal,
                    titleContentColor = SecondaryChromeContent,
                    navigationIconContentColor = SecondaryChromeContent
                )
            )
        }
    ) { padding ->
        // 12-S1 (design part 2, 1-3): としあき(仮)'s settings top gets one row while the data has not been moved.
        val migrationNotice = if (path == "root" && !modernPresentation) com.valoser.futacha.shared.ui.board.rememberDataMigrationNotice() else null
        LazyColumn(
            state = settingsListState,
            modifier = Modifier.fillMaxSize().padding(padding).testTag("compat-settings-list-$path")
        ) {
            if (migrationNotice != null) item(key = "data-migration") {
                ToshiakiPreferenceRow(
                    modifier = Modifier.testTag(com.valoser.futacha.shared.ui.board.DATA_MIGRATION_ROW_TAG),
                    title = migrationNotice.notice.title,
                    summary = migrationNotice.notice.summary +
                        if (migrationNotice.notice.canRetry) "\n" + com.valoser.futacha.shared.ui.board.DATA_MIGRATION_RETRY_LABEL else "",
                    enabled = true,
                    onClick = migrationNotice.retry
                )
            }
            if (path == "image_search") item(key = "ascii2d-endpoint") {
                Column(Modifier.fillMaxWidth().clickable { ascii2dEndpointDialog = true }.padding(16.dp)
                    .testTag("compat-ascii2d-endpoint-setting")) {
                    Text("二次元画像類似検索のURL", color = MaterialTheme.colorScheme.onSurface)
                    Text(toshiakiAscii2dEndpoint(preferences), color = MaterialTheme.colorScheme.onSurface)
                    Text("タップして変更・初期値に戻す", color = MaterialTheme.colorScheme.onSurface)
                }
            }
            if (path == "privacy") item(key = "privacy-settings") {
                com.valoser.futacha.shared.ui.privacy.PrivacySettingsControls()
            }
            if (path == "ai") item(key = "ai-settings") { ToshiakiAiSettingsControls(stateStore) }
            if (path == "media") item(key = "media-settings") {
                com.valoser.futacha.shared.ui.image.PromptSettingsSection()
                HorizontalDivider()
                com.valoser.futacha.shared.ui.media.DeviceImageEditorSettings()
                HorizontalDivider()
                com.valoser.futacha.shared.ui.media.DeviceVideoEditorSettings()
                HorizontalDivider()
                com.valoser.futacha.shared.ui.media.MediaHelpButton()
            }
            if (path == "catalog") item(key = "catalog-layout-guide") {
                com.valoser.futacha.shared.ui.board.settings.CatalogLayoutGuide()
            }
            if (!modernPresentation && (path == "viewer" || path == "control")) item(key = "compat-review-display-option") {
                val viewer = path == "viewer"
                val key = if (viewer) TOSHIAKI_HIDE_NG_MEDIA_KEY else TOSHIAKI_DRAWER_RETURN_AT_BOTTOM_KEY
                val label = if (viewer) "NGレスの画像を画像一覧・ビューアで隠す" else "ドロワーの戻るボタンを下に置く"
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f).toshiakiLabelReadByControl())
                    androidx.compose.material3.Switch(preferences[key] == "ON", onCheckedChange = { enabled ->
                        saveShownSetting(setOf(key), ToshiakiShownSetting.FromStore) { store.savePreference(key, if (enabled) "ON" else "OFF") }
                    }, Modifier.toshiakiControlLabel(label))
                }
            }
            if (!modernPresentation && path == "thread") item(key = "ng-chain") {
                Row(Modifier.fillMaxWidth().padding(16.dp).testTag("compat-setting-ng-chain"), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("連鎖NG", Modifier.toshiakiLabelReadByControl())
                        Text("NGで隠したレスを引用しているレスも、続けて隠します。")
                    }
                    androidx.compose.material3.Switch(toshiakiNgChainEnabled(preferences), onCheckedChange = { enabled ->
                        saveShownSetting(setOf(TOSHIAKI_NG_CHAIN_KEY), ToshiakiShownSetting.FromStore) {
                            store.savePreference(TOSHIAKI_NG_CHAIN_KEY, if (enabled) "ON" else "OFF")
                        }
                    }, Modifier.toshiakiControlLabel("連鎖NG"))
                }
            }
            if (path == "control") item(key = "boards-from-bottom") {
                val key = com.valoser.futacha.shared.ui.board.boards.BOARDS_FROM_BOTTOM_KEY
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("板一覧を下寄せ", Modifier.weight(1f).toshiakiLabelReadByControl())
                    androidx.compose.material3.Switch(com.valoser.futacha.shared.ui.board.boards.boardsFromBottom(preferences), onCheckedChange = { enabled ->
                        saveShownSetting(setOf(key), ToshiakiShownSetting.FromStore) { store.savePreference(key, enabled.toString()) }
                    }, Modifier.toshiakiControlLabel("板一覧を下寄せ"))
                }
                Text(com.valoser.futacha.shared.ui.board.boards.BOARDS_FROM_BOTTOM_NOTE, Modifier.padding(horizontal = 16.dp))
            }
            if (!modernPresentation && (path == "thread" || path == "catalog")) item(key = "scroll-indicator") {
                val key = if (path == "thread") TOSHIAKI_THREAD_SCROLL_BAR_KEY else TOSHIAKI_CATALOG_SCROLL_BAR_KEY
                val stored = classicPreferenceStorageKey(path, key)
                Row(Modifier.fillMaxWidth().padding(16.dp).testTag("compat-setting-scroll-indicator-$path"), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("スクロールバーを表示", Modifier.toshiakiLabelReadByControl())
                        Text("画面の右側に、今の位置を示す細いバーを出します（スクロール中と止まった少しの間）。出ている間は右端を縦に引くと、その位置へ移動します。高速スクロールバーがONの時はそちらを出します。")
                    }
                    androidx.compose.material3.Switch(preferences[stored] == "ON", onCheckedChange = { enabled ->
                        saveShownSetting(setOf(stored), ToshiakiShownSetting.FromStore) { store.savePreference(stored, if (enabled) "ON" else "OFF") }
                    }, Modifier.toshiakiControlLabel("スクロールバーを表示"))
                }
            }
            if (path == "design") item(key = "settings-font-scale") {
                com.valoser.futacha.shared.ui.board.settings.SettingsFontScaleSetting(preferences) { value ->
                    val key = com.valoser.futacha.shared.ui.board.settings.SETTINGS_FONT_SCALE_KEY
                    saveShownSetting(setOf(key), ToshiakiShownSetting.FromStore) { store.savePreference(key, value) }
                }
            }
            if (path == "thread") item(key = "dice-color") {
                com.valoser.futacha.shared.ui.board.DiceColorSetting(preferences) { value ->
                    val key = com.valoser.futacha.shared.ui.board.DICE_COLOR_KEY
                    saveShownSetting(setOf(key), ToshiakiShownSetting.FromStore) { store.savePreference(key, value) }
                }
            }
            if (path == "thread") item(key = "thread-opening-summary") {
                val key = com.valoser.futacha.shared.ui.board.thread.THREAD_OPEN_SUMMARY_KEY
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("開いた時の新着・自分への返信件数", Modifier.weight(1f).toshiakiLabelReadByControl())
                    androidx.compose.material3.Switch(preferences[key] != "OFF", onCheckedChange = { enabled ->
                        saveShownSetting(setOf(key), ToshiakiShownSetting.FromStore) { store.savePreference(key, if (enabled) "ON" else "OFF") }
                    }, Modifier.toshiakiControlLabel("開いた時の新着・自分への返信件数"))
                }
            }
            if (path == "thread") item(key = "thread-settings-guide") {
                Column(Modifier.padding(16.dp)) {
                    Text(if (modernPresentation) "通常／ツリー表示は、共通設定の「スレ表示モード」で選べます。"
                        else "「レスの表示形式」で通常／ツリー表示を選べます。")
                    TextButton(onClick = { onNavigate("control") }) { Text("レスのタップ操作を設定") }
                }
            }
            if (path == "storage") item(key = "storage-usage-guide") {
                com.valoser.futacha.shared.ui.board.settings.StorageUsageGuide(imageCacheUsage, threadCacheUsageBytes,
                    attachmentCacheUsageBytes, autoSaveUsageBytes, onOpenSavedThreads)
            }
            groups.forEach { (group, entries) ->
                item(key = "group-$group") {
                    Text(
                        group,
                        // PreferenceCategory uses colorAccent in reference app.
                        // The black theme deliberately has a black chrome bar,
                        // so reusing chrome here made every section title vanish.
                        color = SecondaryAccent,
                        fontSize = 18.sp,
                        modifier = Modifier.padding(start = 16.dp, top = 25.dp, bottom = 2.dp)
                    )
                }
                itemsIndexed(entries, key = { index, entry -> "$group-${entry.preferenceKey}:$index" }) { _, entry ->
                    val isMode = path == "root" && entry.preferenceKey == "mode"
                    val appStateSetting = if (path == "root") ToshiakiAppStateSetting.fromPreferenceKey(entry.preferenceKey) else null
                    val isBoolean = toshiakiIsBooleanPreference(path, entry)
                    val options = if (path == "root" || isBoolean) emptyList() else toshiakiPreferenceOptions(path, entry)
                    val isThreadCacheClear = path == "storage" && entry.title == "スレッドキャッシュのクリア"
                    val isImageCacheClear = path == "storage" && entry.preferenceKey == "dummyImageCacheClear"
                    val isAttachmentClear = path == "storage" && entry.preferenceKey == "dummyAttachFileClear"
                    val isDirectoryPicker = path == "storage" && entry.preferenceKey in setOf("dummyDownloadDir", "dummyDrawingDir")
                    val isArchiveReportToggle = path == "root" && entry.preferenceKey == "archiveReportEnabled"
                    val isUpdateCheckToggle = path == "root" && entry.preferenceKey == "updateCheckEnabled"
                    val isArchiveReportClear = path == "root" && entry.preferenceKey == "archiveReportClear"
                    val isArchiveReportInfo = path == "root" && entry.preferenceKey == "archiveReportInfo"
                    val isCacheToggle = path == "network" && entry.preferenceKey == TOSHIAKI_CACHE_ENABLED_KEY
                    val isCacheEndpoint = path == "network" && entry.preferenceKey == TOSHIAKI_CACHE_BASE_URL_KEY
                    val isCacheStatus = path == "network" && entry.preferenceKey == TOSHIAKI_CACHE_STATUS_KEY
                    val isCustomImageSearch = path == "image_search" &&
                        entry.preferenceKey.startsWith("customSearchUriMulti.")
                    val isSettingsRestore = path in setOf("root", "backup") && entry.title == "基本的な設定の復元"
                    val isSettingsSave = path in setOf("root", "backup") && entry.title == "基本的な設定の保存"
                    val isNgRestore = path in setOf("root", "backup") && entry.title == "監視･ＮＧワードの復元"
                    val isNgSave = path in setOf("root", "backup") && entry.title == "監視･ＮＧワードの保存"
                    val backupDateKey = when {
                        isSettingsRestore -> TOSHIAKI_BACKUP_SETTING_IMPORT_DATE_KEY
                        isSettingsSave -> TOSHIAKI_BACKUP_SETTING_EXPORT_DATE_KEY
                        isNgRestore -> TOSHIAKI_BACKUP_KEYWORD_IMPORT_DATE_KEY
                        isNgSave -> TOSHIAKI_BACKUP_KEYWORD_EXPORT_DATE_KEY
                        else -> null
                    }
                    val isLegacyRestore = path in setOf("root", "backup") && entry.title == "旧版設定・NGの復元"
                    val isPtmtEditor = path in setOf("root", "backup", "ptmt") && entry.preferenceKey == "ptmtEditor"
                    val isCookieReacquire = entry.preferenceKey == TOSHIAKI_COOKIE_REACQUIRE_KEY
                    val isAimogeCalendar = entry.preferenceKey == TOSHIAKI_AIMOGE_CALENDAR_KEY && onOpenAimogeCalendar != null
                    val isAimogeAnnouncements = entry.preferenceKey == TOSHIAKI_AIMOGE_ANNOUNCEMENTS_KEY
                    val isCustomFont = path == "design" && entry.preferenceKey == "dummyCustomFont"
                    val dependencyEnabled = !(
                        path == "catalog" && entry.preferenceKey == "catalogAppendDropped" &&
                            (savedValues["catalogFindThreadDeleted"] ?: "OFF") != "ON"
                        )
                    val infoAction = path == "root" && entry.title in setOf(
                        "更新情報", "ライセンス", "保存済みスレッド", "Twitter", "@create_app_null", "開発情報", "バージョン"
                    )
                    val checkedValue = when {
                        isUpdateCheckToggle -> isUpdateCheckEnabled
                        isArchiveReportToggle -> archiveReportEnabled
                        isCacheToggle -> cacheEnabled
                        isBoolean -> (savedValues[entry.preferenceKey] ?: entry.summary) == "ON"
                        else -> false
                    }
                    val customImageSearchTarget = if (isCustomImageSearch) {
                        ToshiakiImageSearchTarget.entries.firstOrNull { it.label == entry.title }
                    } else {
                        null
                    }
                    val customImageSearchChecked = customImageSearchTarget?.let {
                        it in selectedCustomSearchEngines
                    } == true
                    val applyCustomImageSearch: (Boolean) -> Unit = { selected ->
                        customImageSearchTarget?.let { target ->
                            val next = if (selected) {
                                selectedCustomSearchEngines + target
                            } else {
                                selectedCustomSearchEngines - target
                            }
                            selectedCustomSearchEngines = next
                            saveShownSetting(setOf(TOSHIAKI_CUSTOM_IMAGE_SEARCH_KEY), ToshiakiShownSetting.Copy { committed ->
                                selectedCustomSearchEngines = parseCompatImageSearchTargets(committed[TOSHIAKI_CUSTOM_IMAGE_SEARCH_KEY]).toSet()
                            }) {
                                store.savePreference(
                                    TOSHIAKI_CUSTOM_IMAGE_SEARCH_KEY,
                                    serializeCompatImageSearchTargets(next)
                                )
                            }
                        }
                    }
                    val applyBoolean: (Boolean) -> Unit = { next ->
                        when {
                            isMode -> modeDialog = true
                            isUpdateCheckToggle -> onUpdateCheckChanged(next)
                            // A tap while the last change is still saved is let go: with the guard in this branch's
                            // condition it fell to the general branch below and wrote an unrelated key.
                            isArchiveReportToggle -> if (!archiveReportSettingInProgress) {
                                saveShownSetting(
                                    setOf(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY),
                                    ToshiakiShownSetting.AfterSave,
                                    running = ToshiakiSettingsWork.archiveReportSetting,
                                ) {
                                    // A save that failed is said; the switch stays as stored.
                                    store.savePreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY, if (next) "ON" else "OFF")
                                    archiveReportEnabled = next
                                    onArchiveReportEnabledChanged(next)
                                }
                            }
                            isCacheToggle -> {
                                if (next) {
                                    cacheWarningOpen = true
                                } else {
                                    cacheEnabled = false
                                    saveShownSetting(setOf(TOSHIAKI_CACHE_ENABLED_KEY), cacheEnabledShown) {
                                        store.savePreference(TOSHIAKI_CACHE_ENABLED_KEY, "OFF")
                                    }
                                }
                            }
                            else -> {
                                savedValues = savedValues + (entry.preferenceKey to if (next) "ON" else "OFF")
                                if (path == "design" && entry.preferenceKey == "designNavigationBar") {
                                    transientNotice = "画面の再描画時に反映されます"
                                }
                                saveShownSetting(
                                    setOf(classicPreferenceStorageKey(path, entry.preferenceKey)),
                                    ToshiakiShownSetting.SavedValue(entry.preferenceKey),
                                ) {
                                    store.savePreference(
                                        classicPreferenceStorageKey(path, entry.preferenceKey),
                                        if (next) "ON" else "OFF"
                                    )
                                }
                            }
                        }
                    }
                    val actionable = entry.enabled && dependencyEnabled && (
                        isMode || isBoolean || appStateSetting != null ||
                        entry.route != null || options.isNotEmpty() || isThreadCacheClear ||
                            isImageCacheClear || isAttachmentClear || isDirectoryPicker ||
                            isUpdateCheckToggle || isArchiveReportToggle || isArchiveReportClear || isArchiveReportInfo ||
                            isCacheToggle || isCacheEndpoint || isCacheStatus || isCustomImageSearch ||
                            ((isSettingsRestore || isSettingsSave || isNgRestore || isNgSave || isLegacyRestore) && fileSystem != null) ||
                            infoAction ||
                            ((isPtmtEditor || isCookieReacquire) && cookieRepository != null) || isCustomFont || isAimogeCalendar || isAimogeAnnouncements
                        )
                    ToshiakiPreferenceRow(
                        modifier = Modifier.testTag("compat-setting-${entry.preferenceKey}"),
                        title = entry.title,
                        summary = when {
                            isMode -> "現在: ${profileController.activeProfile.displayName}"
                            appStateSetting != null -> appStateSettings.summary(appStateSetting)
                            isUpdateCheckToggle -> if (isUpdateCheckEnabled) {
                                "ON・起動時に最新リリースを確認"
                            } else {
                                "OFF・通常通知を停止（緊急更新は表示）"
                            }
                            isBoolean -> toshiakiBooleanPreferenceSummary(entry.preferenceKey)
                            isThreadCacheClear && threadCacheClearInProgress -> "削除中…"
                            isThreadCacheClear && threadCacheUsageBytes != null ->
                                "現在の使用量:${formatCompatCacheUsage(checkNotNull(threadCacheUsageBytes))}"
                            isThreadCacheClear -> "使用量を計算できません"
                            isImageCacheClear && imageCacheClearInProgress -> "削除中…"
                            isImageCacheClear && imageCacheUsage != null ->
                                "現在の使用量:${formatCompatImageCacheUsage(checkNotNull(imageCacheUsage))}"
                            isImageCacheClear -> "使用量を計算できません"
                            isAttachmentClear && attachmentClearInProgress -> "削除中…"
                            isAttachmentClear && attachmentCacheUsageBytes != null ->
                                "現在の使用量:${formatCompatCacheUsage(checkNotNull(attachmentCacheUsageBytes))}"
                            isAttachmentClear -> "使用量を計算できません"
                            isArchiveReportToggle && archiveReportSettingInProgress -> "変更中…"
                            isArchiveReportToggle -> if (archiveReportEnabled) {
                                "ON・取得成功した対応板のスレURLだけを15秒後に通知"
                            } else {
                                "OFF・新規登録と送信を停止（既存データは端末内に保持）"
                            }
                            isArchiveReportClear -> archiveReportStats?.let { stats ->
                                "端末内 ${stats.total}件（送信待ち ${stats.pendingOrRetry}件）"
                            } ?: "端末内の通知データを確認できません"
                            isArchiveReportInfo -> "HTML本文・画像・レス・利用者ID・端末IDは送信しません"
                            isCacheToggle -> if (cacheEnabled) {
                                "ON・キャッシュGETを先に試し、失敗時は元サイトへ戻します"
                            } else {
                                "OFF・元サイトを優先します"
                            }
                            isCacheEndpoint -> cacheBaseUrl.ifBlank { "板ごとのinqueuet.com endpoint" }
                            isCacheStatus -> cacheStatus ?: " - "
                            isCustomImageSearch -> ""
                            isSettingsRestore || isNgRestore -> if (backupInProgress) {
                                "復元中…"
                            } else {
                                backupDateKey?.let(backupDates::get).orEmpty()
                            }
                            isLegacyRestore -> if (backupInProgress) "復元中…" else entry.summary
                            isSettingsSave || isNgSave -> if (backupInProgress) {
                                "保存中…"
                            } else {
                                backupDateKey?.let(backupDates::get).orEmpty()
                            }
                            isPtmtEditor && !actionable -> "Cookie管理を初期化できません"
                            isPtmtEditor -> if (ptmtConfigured) "設定済み（値は表示しません）" else ""
                            isCustomFont -> customFontName
                            isDirectoryPicker -> toshiakiStorageDirectorySummary(
                                entry.preferenceKey,
                                savedValues[entry.preferenceKey]
                            )
                            savedValues[entry.preferenceKey] != null -> toshiakiPreferenceSummaryValue(
                                entry.preferenceKey,
                                savedValues.getValue(entry.preferenceKey)
                            )
                            options.isNotEmpty() -> toshiakiPreferenceSummaryValue(
                                entry.preferenceKey,
                                entry.summary
                            )
                            !actionable && entry.enabled -> "未実装: ${entry.summary}"
                            else -> entry.summary
                        },
                        enabled = actionable,
                        checked = when {
                            isBoolean || isUpdateCheckToggle -> checkedValue
                            isCustomImageSearch -> customImageSearchChecked
                            else -> null
                        },
                        onCheckedChange = when {
                            isBoolean || isUpdateCheckToggle -> applyBoolean
                            isCustomImageSearch -> applyCustomImageSearch
                            else -> null
                        },
                        onClick = {
                            if (isMode) {
                                modeDialog = true
                            } else if (appStateSetting != null) {
                                appStateDialog = appStateSetting
                            } else if (isBoolean || isUpdateCheckToggle) {
                                applyBoolean(!checkedValue)
                            } else if (isPtmtEditor) {
                                // Opening the reference dialog must never wait on cookie disk I/O.
                                // iOS can serialize NSFileManager access behind other startup work;
                                // waiting here made the row appear inert until that read completed.
                                ptmtValue = ""
                                ptmtCheck = ""
                                ptmtMessage = null
                                ptmtDialogOpen = true
                                launchSettingsSafely {
                                    val loadedValue = cookieRepository?.listCookies()
                                        ?.firstOrNull { it.name == "ptmt" && it.domain.trimStart('.').endsWith("2chan.net") }
                                        ?.value.orEmpty()
                                    // Do not overwrite text entered while the background read was pending.
                                    if (ptmtDialogOpen && ptmtValue.isEmpty()) ptmtValue = loadedValue
                                }
                            }
                            else if (isCookieReacquire) cookieReacquireConfirm = true
                            else if (isAimogeCalendar) onOpenAimogeCalendar.invoke()
                            else if (isAimogeAnnouncements) openAimogeAnnouncements()
                            else if (isCustomFont) customFontDialogOpen = true
                            else if (entry.route != null) onNavigate(entry.route)
                            else if (isThreadCacheClear) confirmThreadCacheClear = true
                            else if (isImageCacheClear) confirmImageCacheClear = true
                            else if (isAttachmentClear) confirmAttachmentClear = true
                            else if (isDirectoryPicker) directoryMenuEntry = entry
                            else if (isArchiveReportClear) confirmArchiveReportClear = true
                            else if (isArchiveReportInfo) archiveReportInfoOpen = true
                            else if (isCacheToggle) {
                                if (cacheEnabled) {
                                    cacheEnabled = false
                                    saveShownSetting(setOf(TOSHIAKI_CACHE_ENABLED_KEY), cacheEnabledShown) {
                                        store.savePreference(TOSHIAKI_CACHE_ENABLED_KEY, "OFF")
                                    }
                                } else {
                                    // reference app asks for confirmation before cache-server
                                    // requests are enabled. Do not persist the switch until
                                    // the user accepts the explanation.
                                    cacheWarningOpen = true
                                }
                            }
                            else if (isCacheEndpoint) {
                                cacheEndpointDraft = cacheBaseUrl
                                settingsDialogs.cacheEndpointErrorState.value = null
                                cacheEndpointDialogOpen = true
                            }
                            // The reference status row is read-only. Main,
                            // Catalog and Thread hosts refresh it automatically.
                            else if (isCacheStatus) Unit
                            else if (isCustomImageSearch) {
                                applyCustomImageSearch(!customImageSearchChecked)
                            }
                            else if (isSettingsRestore || isNgRestore) {
                                // The guard is inside each branch: in its condition, a tap while one runs fell to the last
                                // branch and opened an empty dialog.
                                if (!backupInProgress) backupFilePicker(if (isSettingsRestore) ToshiakiFileBackupPurpose.SETTINGS else ToshiakiFileBackupPurpose.NG)
                            }
                            else if (isLegacyRestore) {
                                if (!backupInProgress) backupDirectoryPicker(ToshiakiFolderBackupPurpose.LEGACY)
                            }
                            else if (isSettingsSave || isNgSave) {
                                if (!backupInProgress) backupDirectoryPicker(
                                    if (isSettingsSave) ToshiakiFolderBackupPurpose.SAVE_SETTINGS else ToshiakiFolderBackupPurpose.SAVE_NG
                                )
                            }
                            else if (infoAction) {
                                when (entry.title) {
                                    "更新情報" -> onOpenChangeLog()
                                    "ライセンス" -> onOpenLicense()
                                    "保存済みスレッド" -> onOpenSavedThreads()
                                    "Twitter" -> openUrl(TOSHIAKI_REFERENCE_AUTHOR_URL)
                                    "@create_app_null" -> openUrl(FUTACHA_AUTHOR_URL)
                                    "開発情報" -> openUrl("https://github.com/inqueuet/futacha")
                                    "バージョン" -> referenceVersionMessage = toshiakiReferenceVersionMessage()
                                }
                            }
                            else editingEntry = entry
                        }
                    )
                }
                if (path == "root") {
                    item(key = "divider-$group") {
                        HorizontalDivider(color = Color(0x22000000))
                    }
                }
            }
        }
    }
}
