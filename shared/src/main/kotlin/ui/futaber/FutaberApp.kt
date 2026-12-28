package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.util.heldOnFailure
import com.valoser.futacha.shared.util.inTurn
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.valoser.futacha.shared.util.restoredText
import com.valoser.futacha.shared.util.boundedSavedText
import com.valoser.futacha.shared.util.boundedListSaver
import com.valoser.futacha.shared.util.BoundedSavedNullableText
import com.valoser.futacha.shared.util.BoundedSavedText
import com.valoser.futacha.shared.classic.shownSiteTabs
import com.valoser.futacha.shared.model.CatalogMode
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.valoser.futacha.shared.ui.ScreenMoves
import com.valoser.futacha.shared.ui.rememberMovedBy
import androidx.compose.runtime.produceState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.FlowPreview
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.buildCompatCatalogRuleIndex
import com.valoser.futacha.shared.classic.classicCatalogRulesForBoard
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.ui.board.FutachaSharedBoardRepository
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.ui.toshiaki.toshiakiManualSaveLocation
import com.valoser.futacha.shared.ui.toshiaki.createCompatSavedThreadRepository
import com.valoser.futacha.shared.classic.ClassicWatchResult
import com.valoser.futacha.shared.classic.ClassicWatcherRepository
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiWatcherManager
import com.valoser.futacha.shared.ui.toshiaki.LocalCompatibilityPalette
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.ui.toshiaki.rememberCompatShareLauncher
import com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtBox
import com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtEntry
import com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtLibrary
import com.valoser.futacha.shared.ui.futaber.mht.futaberClearSavedBox
import com.valoser.futacha.shared.ui.futaber.mht.rememberFutaberMhtPickerLauncher
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.isMockBoard
import com.valoser.futacha.shared.ui.board.thread.requireWritableThreadBoard
import com.valoser.futacha.shared.ui.board.thread.performThreadAction
import com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult
import androidx.compose.runtime.rememberUpdatedState
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.ui.dismissHistoryEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys
import com.valoser.futacha.shared.classic.futaber.futaberNgScopeKey
import com.valoser.futacha.shared.classic.futaber.futaberTabsFromStore
import com.valoser.futacha.shared.classic.futaber.futaberConsumedTabs
import com.valoser.futacha.shared.classic.futaber.futaberCanonicalBoardUrl
import com.valoser.futacha.shared.classic.futaber.futaberCompatTabKey
import com.valoser.futacha.shared.classic.futaber.FutaberTabKey
import com.valoser.futacha.shared.util.StateRef
import com.valoser.futacha.shared.util.launchAlwaysCleaning

internal const val FUTABER_TAG = "FutaberApp"

/** Share of the width the board list takes; the main screen slides right by the same amount. */
internal const val FUTABER_DRAWER_WIDTH_FRACTION = 0.7f

internal val FutaberThreadRefSaver = boundedListSaver<FutaberThreadRef?>(
    save = { ref ->
        if (ref == null) emptyList()
        else listOf(
            ref.boardId, ref.threadId, ref.title, ref.thumbnailUrl, ref.replyCount.toString(),
            ref.seenCount.toString(), ref.resumePostId, ref.resumeIndex.toString(), ref.resumeOffset.toString(), ref.seenLastPostId.orEmpty(), ref.keepPosition.toString()
        ).map(::boundedSavedText)
    },
    restore = { saved ->
        val parts = saved.map { restoredText(it).orEmpty() }
        if (parts.size !in 9..11) null
        else FutaberThreadRef(
            parts[0], parts[1], parts[2], parts[3], parts[4].toIntOrNull() ?: 0,
            parts[5].toIntOrNull() ?: 0, parts[6], parts[7].toIntOrNull() ?: 0, parts[8].toIntOrNull() ?: 0, parts.getOrNull(9)?.takeIf { it.isNotEmpty() }, parts.getOrNull(10) == "true"
        )
    }
)

internal val FutaberPostTargetSaver = boundedListSaver<FutaberPostTarget?>(
    save = { futaberPostTargetToStrings(it).map(::boundedSavedText) },
    restore = { saved -> futaberPostTargetFromStrings(saved.map { restoredText(it).orEmpty() }) }
)

/**
 * Root of the ふたばー mode: board drawer -> catalog -> thread. It reads and writes the
 * same boards and history as ふたちゃ (AppStateStore); its own choices (layout, sort,
 * theme, last board) live under `compat.futaber.*`.
 */
@OptIn(ExperimentalTime::class, FlowPreview::class)
@Composable
internal fun FutaberApp(
    boards: List<BoardSummary>,
    history: List<ThreadHistoryEntry>,
    repository: BoardRepository,
    stateStore: AppStateStore,
    preferences: Map<String, String>,
    ngRules: List<ClassicNgRule>,
    savePreference: (key: String, value: String) -> Unit,
    mediaServices: FutaberMediaServices? = null,
    appVersion: String = "1.0",
    /** Refreshes the threads of the history (the history band's "一括更新"); null when the host cannot. */
    onRefreshHistory: (suspend () -> FutaberHistoryRefresh)? = null,
    /** The auto-saved copies of the threads: deleting a history row deletes its copy too (as in ふたちゃ); null = none to clean. */
    autoSavedThreadRepository: SavedThreadRepository? = null,
    /** A thread link from another app (a `*.2chan.net/…/res/N.htm` URL); [onThreadDeepLinkConsumed] is called once it was handled. */
    initialThreadDeepLink: String? = null,
    onThreadDeepLinkConsumed: (String) -> Unit = {},
    /** A board link from another app; opens the board's catalog. */
    initialBoardDeepLink: String? = null,
    onBoardDeepLinkConsumed: (String) -> Unit = {},
    /** The host's handling of the watch-word alert switch (it asks for the notification permission); null = just store it. */
    onWatchAlertSettingChangeRequested: ((Boolean) -> Unit)? = null,
    /** A line for the person from the host (e.g. an AI command this mode does not run); shown once, then [onExternalNoticeShown]. */
    externalNotice: String? = null,
    onExternalNoticeShown: () -> Unit = {},
    /**
     * Wraps everything inside the mode's theme, so the dialogs of the shared media editors (picked from the operation
     * menu or the settings) take this mode's colours. The default draws the content as it is.
     */
    mediaHost: @Composable (content: @Composable () -> Unit) -> Unit = { it() },
    /** "閲覧スレ通知": the host's sender (the number waiting to be sent); null = nothing is sent from here. */
    onArchiveReportEnqueued: ((Int) -> Unit)? = null,
    onArchiveReportEnabledChanged: (Boolean) -> Unit = {},
    /** B8: the AI commands received at the app root (FutaberAiCommands.kt); null runs none here. */
    aiInbox: FutaberAiInbox? = null
) {
    val scope = rememberCoroutineScope()
    // The manage panel's history rows outlive the panel (re-audit M9).
    val manageHistoryRowsMemo = remember { com.valoser.futacha.shared.ui.OffMainMemo<List<Any?>, List<ThreadHistoryEntry>?>() }
    val mockRepository = remember { futaberTutorialRepository() }
    val clipboardManager = com.valoser.futacha.shared.ui.rememberPlainTextClipboard()
    val themeMode = FutaberThemeMode.fromPersistedValue(preferences[FutaberPreferenceKeys.THEME])
    // Read again only when the settings change (re-audit M22: it was made again on every composition of the app).
    val displaySettings = remember(preferences) { FutaberDisplaySettings.from(preferences) }
    val displayStyle = FutaberCatalogDisplayStyle.fromPersistedValue(preferences[FutaberPreferenceKeys.CATALOG_DISPLAY_STYLE])

    // The screen's states (the board, the thread, the copy shown offline, the mix, the manage panel, the settings):
    // each change is a move, after which a saved thread or an MHT file still being opened shows nothing (ScreenMoves).
    val screenMoves = remember { ScreenMoves() }
    var selectedBoardId by rememberSaveable(stateSaver = BoundedSavedNullableText) { mutableStateOf<String?>(null) }.rememberMovedBy(screenMoves)
    val selectedBoardIdRef = StateRef({ selectedBoardId }, { selectedBoardId = it })
    var openThread by rememberSaveable(stateSaver = FutaberThreadRefSaver) { mutableStateOf<FutaberThreadRef?>(null) }.rememberMovedBy(screenMoves)
    val openThreadRef = StateRef({ openThread }, { openThread = it })
    var drawerOpen by rememberSaveable { mutableStateOf(false) }
    // L-B10: the alerts and sheets of the board list and the manage panel, drawn over the whole screen.
    val screenOverlay = remember { FutaberScreenOverlay() }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }.rememberMovedBy(screenMoves)
    var managePanelOpen by rememberSaveable { mutableStateOf(false) }.rememberMovedBy(screenMoves)
    val managePanelOpenRef = StateRef({ managePanelOpen }, { managePanelOpen = it })
    // A line at the bottom for what the person should know (a failed save, a full tab list); it goes away by itself.
    val appPanels = remember { FutaberAppPanelState() }
    var appNotice by appPanels.appNoticeState
    val notify: (String) -> Unit = { appNotice = it }
    // Work that outlives the screen that started it (re-audit M19).
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val appTasks = remember(lastingWork) { FutaberAppTasks(lastingWork) { appNotice = it } }
    LaunchedEffect(externalNotice) {
        val text = externalNotice ?: return@LaunchedEffect
        appNotice = text
        onExternalNoticeShown()
    }
    val openInBrowser = com.valoser.futacha.shared.ui.rememberUrlLauncher()
    val urlSchemeOpener = rememberFutaberUrlSchemeOpener(displaySettings.urlSchemes)
    var catalogReport by appPanels.catalogReportState
    var reportingCatalog by appPanels.reportingCatalogState
    catalogReport?.let { (reportBoard, item) ->
        com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { if (!reportingCatalog) catalogReport = null },
            title = { Text("スレッドを通報") },
            text = { Text("No.${item.id} のスレッドをふたば☆ちゃんねるの掲示板管理者へ削除依頼します。") },
            confirmButton = { TextButton(enabled = !reportingCatalog, onClick = {
                reportingCatalog = true
                // Closes however it ended: the words of a failure are told by the screen, behind this window.
                lastingWork.asScope.launchAlwaysCleaning(cleanUp = { reportingCatalog = false; catalogReport = null }) {
                    run {
                        val result = com.valoser.futacha.shared.ui.board.thread.performThreadAction {
                            com.valoser.futacha.shared.ui.board.thread.requireWritableThreadBoard(reportBoard.url)
                            (if (reportBoard.isMockBoard()) mockRepository else repository).requestDeletion(
                                reportBoard.url, item.id, item.id, com.valoser.futacha.shared.ui.board.thread.DEFAULT_DEL_REASON_CODE)
                        }
                        when (result) {
                            is com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult.Success -> notify("削除依頼を送りました")
                            is com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult.Failure -> notify(result.error.message ?: "削除依頼を送れませんでした")
                        }
                    }
                }
            }) { Text(if (reportingCatalog) "送信中…" else "通報する") } },
            dismissButton = { TextButton(enabled = !reportingCatalog, onClick = { catalogReport = null }) { Text("キャンセル") } }) }
    }

    val board = boards.firstOrNull { it.id == selectedBoardId }
        ?: boards.firstOrNull { it.id == preferences[FutaberPreferenceKeys.LAST_BOARD_ID] }
        ?: boards.firstOrNull()
    // The catalog's sort: one value for every board, or (an extension) each board's own with that value as the fallback.
    val sortMode = futaberCatalogSortFor(
        preferences, board?.id, displaySettings.extSortByBoard, displaySettings.extCatalogModes, board?.let(::futaberStoredBoardId)
    )
    // A thread of a board that was deleted or is no longer selected is closed.
    val thread = openThread?.takeIf { it.boardId == board?.id }
    // Applied to the latest stored list, not the one the drawer showed.
    /** [editBoards] that also tells the caller when it was not saved. */
    val reorderBoards: (ids: List<String>, onNotSaved: () -> Unit) -> Unit = { ids, onNotSaved ->
        scope.launch {
            val saved = try {
                stateStore.updateBoards { futaberReorderBoards(it, ids) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Logger.e(FUTABER_TAG, "Failed to reorder boards", error)
                false
            }
            if (!saved) {
                onNotSaved()
                notify(FUTABER_STORE_FAILURE_NOTICE)
            }
        }
    }
    val editBoards: (transform: (List<BoardSummary>) -> List<BoardSummary>) -> Unit = { transform ->
        scope.launch {
            try {
                // The store records a failed save instead of throwing it: the result is what says it was not saved.
                if (!stateStore.updateBoards(transform)) notify(FUTABER_STORE_FAILURE_NOTICE)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Logger.e(FUTABER_TAG, "Failed to edit boards", error)
                notify(FUTABER_STORE_FAILURE_NOTICE)
            }
        }
    }

    // The catalog NG rules (threads, words, images) made in the other modes apply to this board's catalog too.
    val catalogNgIndex = remember(ngRules, board) {
        // A board with no key of its own (the tutorial board) still gets the rules made for every board ("*").
        board?.let { buildCompatCatalogRuleIndex(classicCatalogRulesForBoard(ngRules, futaberNgScopeKey(it).orEmpty())) }
    }
    val registerNgThread: (CatalogItem) -> Unit = remember(board, boards, mediaServices, notify, scope) {
        futaberRegisterNgThreadAction(
            board = board,
            boards = boards,
            mediaServices = mediaServices,
            notify = notify,
            scope = lastingWork,
        )
    }
    // C33 (L-B9): 設定→NG→NGスレッドURL adds a thread by its address, the same rule as the catalog's 「スレッドをNG」.
    val registerNgThreadTarget: (FutaberNgThreadTarget) -> Unit = remember(boards, mediaServices, notify, scope) {
        futaberRegisterNgThreadTargetAction(
            boards = boards,
            mediaServices = mediaServices,
            notify = notify,
            scope = lastingWork,
        )
    }
    val catalogThreadRules = remember(ngRules) {
        ngRules.filter { it.kind == ClassicNgKind.CATALOG_REFUSE || it.kind == ClassicNgKind.CATALOG_THREAD }
            .sortedByDescending { it.createdAtEpochMillis }
    }
    // The rules of the other modes that hide catalog threads by a word of the title or by their picture also apply here,
    // so they are listed in the settings and can be taken back there.
    val catalogSharedNg = remember(preferences[com.valoser.futacha.shared.classic.ftutter.FtutterKeys.NG_LIST], preferences[com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_COMMON_NG_APPLY_STORAGE_KEY], board) {
        futaberSharedNgMatcher(
            preferences[com.valoser.futacha.shared.classic.ftutter.FtutterKeys.NG_LIST],
            com.valoser.futacha.shared.ui.toshiaki.toshiakiCommonNgApplyEnabled(preferences),
            board?.let(::futaberCanonicalBoardUrl)
        )
    }
    val catalogWordRules = remember(ngRules) { futaberCatalogWordRules(ngRules) }
    val catalogImageRules = remember(ngRules) { futaberCatalogImageRules(ngRules) }
    // The rules by look of the picture that apply to this board's catalog (checked by hashing the catalog's pictures).
    val catalogPhashRules = remember(ngRules, board) {
        board?.let { classicCatalogRulesForBoard(ngRules, futaberNgScopeKey(it).orEmpty()) }
            .orEmpty().filter { it.kind == ClassicNgKind.CATALOG_IMAGE_PHASH }
    }
    val catalogPhashThreshold = preferences[futaberImageNgThresholdKey]?.toIntOrNull()
        ?: com.valoser.futacha.shared.classic.ClassicImagePhash.DEFAULT_THRESHOLD
    val imageNgRules = remember(ngRules) {
        ngRules.filter { it.kind == ClassicNgKind.THREAD_IMAGE_PHASH }.sortedByDescending { it.createdAtEpochMillis }
    }
    // The other thread rules (post number, poster id, words, picture address) also hide posts here; they are listed too.
    val threadDetailRules = remember(ngRules) { futaberThreadDetailNgRules(ngRules) }
    val deleteNgRule: (String) -> Unit = { ruleId ->
        val store = mediaServices?.store
        if (store != null) lastingWork.launch {
            try { store.deleteNgRule(ruleId) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Throwable) {
                Logger.e(FUTABER_TAG, "Failed to delete an NG rule", error)
                notify(FUTABER_STORE_FAILURE_NOTICE)
            }
        }
    }
    val deleteNgRules: (Collection<String>) -> Unit = { ruleIds ->
        val store = mediaServices?.store
        if (store != null) lastingWork.launch {
            try { store.deleteNgRules(ruleIds) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Throwable) {
                Logger.e(FUTABER_TAG, "Failed to delete NG rules", error)
                notify(FUTABER_STORE_FAILURE_NOTICE)
            }
        }
    }
    // Threads are fetched through the shared layer ふたちゃ uses: the cache server when the user turned
    // 通信の軽量化 on (off by default), and the archives fill in posts a long thread's page is missing.
    // The catalog keeps the plain repository, so its layout and size stay as they are.
    val threadRepository = remember(repository, mediaServices?.store, mediaServices?.httpClient) {
        mediaServices?.let { FutachaSharedBoardRepository(repository, it.store, it.httpClient, entryRefreshOffered = false) } ?: repository
    }
    // The shared features the borrowed dialogs read (image NG, image search, page save), made once for the catalog and the thread.
    val sharedFeatures = rememberFutaberSharedFeatures(mediaServices, threadRepository)
    // B7a (FutaberCatalogModes.kt): the catalog's extensions (そ順・監視, watch words, reply priority, generations, cache search).
    val catalogExtras = rememberFutaberCatalogExtras(
        board, sortMode, displaySettings, preferences, ngRules, boards, mediaServices?.store, openInBrowser, notify
    )
    // B7b (FutaberNgDetail.kt): the request of "NGの詳細管理" (thread menu / catalog refresh sheet).
    val parityB7b = remember { FutaberNgDetailState() }
    // The catalog thread whose picture is being registered as an image NG (the catalog long-press extension).
    // "板一覧から一括追加": the official list's boards that are not registered yet (the list ふたちゃ uses).
    val bulkAddBoards: (suspend () -> Result<Int>)? = remember(boards, mediaServices, stateStore) {
        futaberBulkAddBoardsAction(
            boards = boards,
            mediaServices = mediaServices,
            stateStore = stateStore,
        )
    }
    val ngWords by stateStore.observedNgWords.collectAsStateWithLifecycle(emptyList<String>())
    val ngHeaders by stateStore.observedNgHeaders.collectAsStateWithLifecycle(emptyList<String>())
    val catalogNgWords by stateStore.observedCatalogNgWords.collectAsStateWithLifecycle(emptyList<String>())
    // The posts this person wrote, per thread (written when a post succeeds): "レスを抽出" → 自分の書き込み.
    val selfPostMap by stateStore.selfPostIdentifiersByThread.collectAsStateWithLifecycle(emptyMap<String, List<String>>())
    // A store write a person asked for runs on lasting work: leaving a page or the mode never stops it half way.
    fun launchStore(what: String, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit): kotlinx.coroutines.Job =
        lastingWork.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Logger.e(FUTABER_TAG, "Failed to $what", error)
                notify(FUTABER_STORE_FAILURE_NOTICE)
            }
        }
    // Settings of this mode are written one at a time, in the order they were asked for, straight to the shared store
    // (futaberPreferenceWrites; a failure is shown to the person); without the store, the host's own writer is used.
    val askedSettings = remember { FutaberAskedSettings() }
    val storedPreferences by androidx.compose.runtime.rememberUpdatedState(preferences)
    val writePreference: (key: String, value: String) -> Unit = { key, value ->
        val store = mediaServices?.store
        // A setting a post is sent with counts from now on, not once it is stored and read back.
        val asked = if (store != null && key in FUTABER_POST_SETTING_KEYS) askedSettings.ask(key, value) else null
        if (store == null) savePreference(key, value) else lastingWork.launch {
            try {
                futaberPreferenceWrites.inTurn { store.savePreference(key, value) }
                asked?.let { askedSettings.settle(it) { storedPreferences[key] } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Logger.e(FUTABER_TAG, "Failed to save $key", error)
                notify(FUTABER_STORE_FAILURE_NOTICE)
            }
        }.invokeOnCompletion { asked?.end() }
    }
    // A list kept in one setting (the tabs, the favourites) is changed by a function applied to the value stored at that
    // moment, not to the one the screen last showed: two quick changes ("×" twice) both count. A null result writes nothing.
    // [afterSaved] runs only once the changed value is stored (not when nothing changed or the save failed).
    val editPreferenceOrElse: (String, com.valoser.futacha.shared.classic.StoredEdit, () -> Unit, () -> Unit) -> Unit = remember(mediaServices, notify, preferences, savePreference, lastingWork) {
        futaberEditPreferenceThenAction(
            mediaServices = mediaServices,
            notify = notify,
            preferences = preferences,
            savePreference = savePreference,
            lastingWork = lastingWork,
        )
    }
    val editPreferenceThen: (key: String, transform: com.valoser.futacha.shared.classic.StoredEdit, afterSaved: () -> Unit) -> Unit = remember(editPreferenceOrElse) {
        { key, transform, afterSaved -> editPreferenceOrElse(key, transform, afterSaved) {} }
    }
    val editPreference: (key: String, transform: com.valoser.futacha.shared.classic.StoredEdit) -> Unit = { key, transform -> editPreferenceThen(key, transform) {} }
    // ---- The writing screen's "ペーストボード" (FutaberPasteboard.kt): kept texts and pictures of this device ----
    val pasteboardFileSystem = mediaServices?.fileSystem
    val pasteboardItems = remember(preferences[FutaberPreferenceKeys.PASTEBOARD]) {
        decodeFutaberPasteboard(preferences[FutaberPreferenceKeys.PASTEBOARD])
    }
    // Changed against the stored list; the pictures of the rows that were removed are
    // deleted once the list without them is saved.
    val editPasteboardOrElse: ((List<FutaberPasteItem>) -> List<FutaberPasteItem>, () -> Unit) -> Unit = remember(editPreferenceOrElse, pasteboardFileSystem) {
        futaberEditPasteboardAction(
            editPreferenceThen = editPreferenceOrElse,
            pasteboardFileSystem = pasteboardFileSystem,
            files = FutaberPasteboardFiles.shared,
        )
    }
    val editPasteboard: ((List<FutaberPasteItem>) -> List<FutaberPasteItem>) -> Unit = remember(editPasteboardOrElse) {
        { transform -> editPasteboardOrElse(transform) {} }
    }
    val pasteboardLink = rememberFutaberPasteboardLink(
        editPasteboard = editPasteboard,
        editPasteboardOrElse = editPasteboardOrElse,
        notify = notify,
        pasteboardFileSystem = pasteboardFileSystem,
        pasteboardItems = pasteboardItems,
        files = FutaberPasteboardFiles.shared,
    )
    // ---- Writing: a reply to the open thread, or a new thread on the board ----
    var postTarget by rememberSaveable(stateSaver = FutaberPostTargetSaver) { mutableStateOf<FutaberPostTarget?>(null) }
    val postTargetRef = StateRef({ postTarget }, { postTarget = it })
    var postSubject by rememberSaveable(stateSaver = BoundedSavedText) { mutableStateOf("") }
    val postSubjectRef = StateRef({ postSubject }, { postSubject = it })
    var postComment by rememberSaveable(stateSaver = BoundedSavedText) { mutableStateOf("") }
    val postCommentRef = StateRef({ postComment }, { postComment = it })
    // Quote mode: the thread is shown for tapping lines while the draft waits in a card.
    var quoteMode by rememberSaveable { mutableStateOf(false) }
    val quoteModeRef = StateRef({ quoteMode }, { quoteMode = it })
    val postAttachment = remember { FutaberAttachment(scope, com.valoser.futacha.shared.ui.picker.PostFormWork("futaber:post") { postTarget?.draftKey.orEmpty() }) }
    // The Cookie page opened from the write screen's guidance after a failed post (the extension "書き込みツール").
    var cookiesOpen by appPanels.cookiesOpenState
    val appPosting = remember { FutaberAppPostState() }
    val pickerPreference by stateStore.attachmentPickerPreference.collectAsStateWithLifecycle(com.valoser.futacha.shared.util.AttachmentPickerPreference.MEDIA)
    val preferredFileManager by stateStore.getPreferredFileManager().collectAsStateWithLifecycle(null)
    var catalogRefreshSignal by appPanels.catalogRefreshSignalState
    val storedDeleteKey by stateStore.observedLastUsedDeleteKey.collectAsStateWithLifecycle("")
    val deleteKey = askedSettings.value(FUTABER_ASKED_DELETE_KEY, storedDeleteKey).orEmpty()
    val changeDeleteKey: (String) -> Unit = { key ->
        val asked = askedSettings.ask(FUTABER_ASKED_DELETE_KEY, key.trim())
        launchStore("save the delete key") {
            check(stateStore.setLastUsedDeleteKey(key)) { "the delete key was not stored" }
            askedSettings.settle(asked) { storedDeleteKey }
        }.invokeOnCompletion { asked.end() }
    }
    val deleteKeyRef = StateRef({ deleteKey })
    val askedPostRows = FUTABER_POST_SETTING_KEYS.mapNotNull { key -> askedSettings.value(key, preferences[key])?.let { key to it } }.toMap()
    val postSettings = remember(askedPostRows) { FutaberPostSettings.from(askedPostRows) }
    // M42 (L-B8): what × cleared last, kept while the same writing is up (through quote mode), forgotten with it.
    val postCleared = remember(postTarget) { mutableStateOf<FutaberClearedText?>(null) }
    val drafts = remember(preferences[FutaberPreferenceKeys.DRAFTS]) { decodeFutaberDrafts(preferences[FutaberPreferenceKeys.DRAFTS]) }
    val quoteTarget = (postTarget as? FutaberPostTarget.Reply)?.takeIf { quoteMode && thread?.threadId == it.threadId }
    /** Opens the write screen with the saved draft for [target], plus [quote] on its own line. */
    /**
     * Leaves the write screen, then runs [then]: only once its text is in the drafts (written, or there already), saved
     * again while more was typed meanwhile. A draft that could not be kept leaves the screen open, says so, and [then]
     * does not run. Before, every way out (閉じる, another board, a thread or catalog opened from a link or an AI command,
     * another post's screen) saved without waiting and closed whatever the answer, and the text could be lost.
     */
    val writeScreenLeaving = remember { FutaberWriteScreenLeaving() }
    val leaveWriteScreenAnswered: (answer: (FutaberLeave) -> Unit) -> Unit = { answer ->
        writeScreenLeaving.leave(
            postTargetRef = postTargetRef,
            postSubjectRef = postSubjectRef,
            postCommentRef = postCommentRef,
            saveText = { target, subject, comment, onNotSaved, onStored ->
                val now = Clock.System.now().toEpochMilliseconds()
                futaberEditDrafts(
                    editPreferenceOrElse,
                    { dropped -> futaberDeleteDraftFiles(scope, mediaServices?.fileSystem, dropped) },
                    onNotSaved = onNotSaved,
                    onStored = onStored,
                ) { futaberDraftsWithText(it, target, boards, subject, comment, now) }
            },
            // The answer comes inside the store's turn: what follows (a thread opened, a setting written) runs after it.
            afterTurn = { step -> val _ = scope.launch { step() } },
            notify = notify,
            answer = answer,
        )
    }
    val leaveWriteScreen: (then: () -> Unit) -> Unit = { then -> leaveWriteScreenAnswered { left -> if (left == FutaberLeave.Left) then() } }
    val openPostNow: (FutaberPostTarget, String) -> Unit = remember(appPosting, boards, drafts, mediaServices, notify, postAttachment, postCommentRef, postSubjectRef, postTargetRef, quoteModeRef, scope) {
        futaberOpenPostAction(
            appPosting = appPosting,
            boards = boards,
            drafts = drafts,
            mediaServices = mediaServices,
            notify = notify,
            postAttachment = postAttachment,
            postCommentRef = postCommentRef,
            postSubjectRef = postSubjectRef,
            postTargetRef = postTargetRef,
            quoteModeRef = quoteModeRef,
            scope = scope,
        )
    }
    // Another post's write screen over an open one leaves the open one first (its text kept), as every way out does.
    // A send in flight refuses the switch before anything is left (openPostNow says so); quote mode keeps its own flow.
    // The answer comes once the screen is open on [target] (Moved), or says why it is not.
    val openPostAnswered: (FutaberPostTarget, String, (FutaberMove) -> Unit) -> Unit = { target, quote, answer ->
        fun openNow() {
            openPostNow(target, quote)
            answer(if (postTarget == target) FutaberMove.Moved else FutaberMove.Refused)
        }
        val current = postTarget
        if (current != null && current.draftKey != target.draftKey && !quoteMode &&
            !futaberPostRefusedWhileSending(appPosting.postsInFlight.draftKey, target)
        ) leaveWriteScreenAnswered { left -> if (left == FutaberLeave.Left) openNow() else answer(left.asMove()) }
        else openNow()
    }
    val openPost: (FutaberPostTarget, String) -> Unit = { target, quote -> openPostAnswered(target, quote) {} }
    // Applied to the drafts stored now, so saving this one does not bring back a draft another screen just cleared. The
    // files of drafts that no longer note them go (the extension "下書きに添付も残す").
    val editDraftsOrElse: ((List<FutaberDraft>) -> List<FutaberDraft>, () -> Unit) -> Unit = { transform, onNotSaved ->
        futaberEditDrafts(editPreferenceOrElse, { dropped -> futaberDeleteDraftFiles(scope, mediaServices?.fileSystem, dropped) }, onNotSaved, transform = transform)
    }
    val editDrafts: ((List<FutaberDraft>) -> List<FutaberDraft>) -> Unit = { transform -> editDraftsOrElse(transform) {} }
    // A post that went: its draft goes, and once the drafts say so its send's record goes too. A draft that could not be
    // cleared keeps the record, told at the next opening as a post that went.
    val clearSentDraft: (FutaberPostTarget, com.valoser.futacha.shared.ui.picker.SentText) -> Unit = { target, sent ->
        futaberEditDrafts(
            editPreferenceOrElse,
            { dropped -> futaberDeleteDraftFiles(scope, mediaServices?.fileSystem, dropped) },
            onStored = {
                mediaServices?.store?.let { store ->
                    val _ = lastingWork.launch { com.valoser.futacha.shared.ui.picker.PostSendMarks(store).sentDraftCleared(futaberPostSendKey(target)) }
                }
            },
        ) { futaberDiscardSentDraft(it, target, boards, sent) }
    }
    // Once per opening of this mode: draft files no draft notes go (audit M14). Done in the settings' turn and only while
    // nothing is attached on the write screen, so a file being kept right now is never taken.
    LaunchedEffect(mediaServices?.fileSystem, mediaServices?.store) {
        val fileSystem = mediaServices?.fileSystem ?: return@LaunchedEffect
        val store = mediaServices.store
        try {
            futaberPreferenceWrites.inTurn {
                val raw = store.loadPreference(FutaberPreferenceKeys.DRAFTS)
                if (futaberDraftSweepAllowed(raw, store::loadPreference)) {
                    val _ = futaberSweepDraftFiles(fileSystem, decodeFutaberDrafts(raw)) {
                        postTarget == null && postAttachment.image == null && !postAttachment.processing
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Logger.e(FUTABER_TAG, "Failed to sweep stale draft files", error)
        }
        // The other folders of this mode's own files: what no stored entry names and this run did not make goes.
        try {
            val _ = futaberSweepWallpapers(fileSystem, store::loadPreference)
            val sweptBoards = boards
            val _ = futaberPreferenceWrites.inTurn {
                futaberSweepFavoriteFolders(fileSystem, store.loadPreference(FutaberPreferenceKeys.FAVORITES), sweptBoards, store::loadPreference)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Logger.e(FUTABER_TAG, "Failed to sweep leftover files", error)
        }
        FutaberPasteboardFiles.shared.runToTheEnd("sweep the pictures no row names") {
            val _ = futaberSweepPasteboardPictures(fileSystem, store.loadPreference(FutaberPreferenceKeys.PASTEBOARD), store::loadPreference)
        }
    }
    val saveDraftNow: (FutaberPostTarget, String, String) -> Unit = { target, subject, comment ->
        val now = Clock.System.now().toEpochMilliseconds()
        editDrafts { futaberDraftsWithText(it, target, boards, subject, comment, now) }
    }
    // The draft follows the text shortly after typing stops, in the write screen and in quote mode alike.
    FutaberPostDraftEffects(
        appPosting = appPosting,
        boards = boards,
        displaySettings = displaySettings,
        editDrafts = editDrafts,
        editDraftsOrElse = editDraftsOrElse,
        mediaServices = mediaServices,
        notify = notify,
        postAttachment = postAttachment,
        postCommentRef = postCommentRef,
        postSubjectRef = postSubjectRef,
        postTargetRef = postTargetRef,
        preferences = preferences,
        repository = repository,
        saveDraftNow = saveDraftNow,
        scope = scope,
    )
    val sendPostNow: suspend (FutaberPostTarget, FutaberPostInput) -> Result<String?> = remember(boards, deleteKeyRef, mockRepository, notify, postSettings, repository, stateStore, mediaServices) {
        futaberSendPostNowAction(
            boards = boards,
            deleteKeyRef = deleteKeyRef,
            mockRepository = mockRepository,
            notify = notify,
            postSettings = postSettings,
            repository = repository,
            stateStore = stateStore,
            marks = mediaServices?.store?.let { com.valoser.futacha.shared.ui.picker.PostSendMarks(it) },
        )
    }
    // 送信は書き込み画面のスコープでなく、この画面のスコープで動かす（監査M13：板が消える・AIの命令などで書き込み画面が外れると、
    // 送信が途中で取り消され、結果も「送れたか分からない」案内も出ず、送り直すと二重に投稿されることがあった）。書き込み画面が
    // 残っていれば結果はそちらが受け、外れていればここで知らせる（成功なら下書きを消す）。
    val currentPostTarget by rememberUpdatedState(postTarget)
    val currentPostTargetRef = StateRef({ currentPostTarget })
    // Read at the end of a send: the newest step of this composition clears the sent draft.
    val latestClearSentDraft by rememberUpdatedState(clearSentDraft)
    val sendPost: suspend (FutaberPostTarget, FutaberPostInput) -> Result<String?> = remember(appPosting, boards, currentPostTargetRef, editDrafts, notify, postAttachment, postCommentRef, postSubjectRef, scope, sendPostNow) {
        futaberSendPostAction(
            appPosting = appPosting,
            boards = boards,
            currentPostTargetRef = currentPostTargetRef,
            clearSentDraft = { target, sent -> latestClearSentDraft(target, sent) },
            notify = notify,
            postAttachment = postAttachment,
            postCommentRef = postCommentRef,
            postSubjectRef = postSubjectRef,
            scope = lastingWork,
            sendPostNow = sendPostNow,
            sharedStore = mediaServices?.store,
        )
    }

    // Plan B8a: the strip is a view of the shared tabs (this mode's order under its mark, then the tabs the other modes
    // opened, Q1); the old row `compat.futaber.tabs` is only read for the threads with no shared place and the tabs the
    // migration stage has not taken in yet.
    val tabStore = mediaServices?.store
    val sharedTabSource = remember(tabStore) { tabStore?.tabs?.shownSiteTabs() ?: kotlinx.coroutines.flow.flowOf(emptyList()) }
    val sharedTabs by sharedTabSource.collectAsStateWithLifecycle(emptyList())
    val tabViewSource = remember(tabStore) { tabStore?.tabViews ?: kotlinx.coroutines.flow.flowOf(emptyList()) }
    val allTabViews by tabViewSource.collectAsStateWithLifecycle(emptyList())
    val migrationsSettled by (tabStore?.sharedMigrationsSettled ?: remember { kotlinx.coroutines.flow.MutableStateFlow(true) }).collectAsStateWithLifecycle()
    var consumedTabs by remember(tabStore) { mutableStateOf<Set<String>?>(if (tabStore == null) emptySet() else null) }
    LaunchedEffect(tabStore, migrationsSettled, preferences[FutaberPreferenceKeys.TABS]) {
        val store = tabStore ?: return@LaunchedEffect
        if (!migrationsSettled) return@LaunchedEffect
        try {
            consumedTabs = futaberConsumedTabs(store.loadSharedData())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Logger.e(FUTABER_TAG, "Failed to read the tab migration record", error)
        }
    }
    val tabSnapshot = remember(sharedTabs, allTabViews, preferences[FutaberPreferenceKeys.TABS], boards, consumedTabs) {
        futaberTabSnapshot(sharedTabs, allTabViews, futaberTabsFromStore(preferences[FutaberPreferenceKeys.TABS], boards), consumedTabs, boards)
    }
    val tabKeys = tabSnapshot.keys
    val tabViews = remember(tabSnapshot, history, displaySettings.extTabStatus) {
        futaberTabViews(tabKeys, history, displaySettings.extTabStatus, tabSnapshot.shared)
    }
    val latestBoardsForTabs by rememberUpdatedState(boards)
    val latestHistoryForTabs by rememberUpdatedState(history)
    val latestConsumedTabs by rememberUpdatedState(consumedTabs)
    val latestTabKeys by rememberUpdatedState(tabKeys)
    val tabWriter = remember(tabStore) {
        FutaberStoreTabWriter(
            tabStore, { latestBoardsForTabs }, { latestHistoryForTabs },
            editRow = { transform ->
                futaberEditHolds(editPreferenceOrElse, FutaberPreferenceKeys.TABS) { stored ->
                    val current = futaberTabsFromStore(stored, latestBoardsForTabs)
                    val next = transform(current)
                    if (next == current) null
                    else com.valoser.futacha.shared.classic.StoredRewrite.from(com.valoser.futacha.shared.classic.futaber.readFutaberTabs(stored), futaberTabsToStore(next, latestBoardsForTabs))
                }
            },
            notice = notify
        )
    }
    // Changes the strip by a function applied to the strip the stores hold at that moment (two quick changes both count).
    val saveTabs: ((List<FutaberTabKey>) -> List<FutaberTabKey>) -> Unit = { transform ->
        lastingWork.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                try {
                    futaberTabWrites.inTurn {
                        val current = tabStore?.let { futaberStoreTabSnapshot(it, latestBoardsForTabs, latestConsumedTabs).keys } ?: latestTabKeys
                        tabWriter.apply(current, transform(current))
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    Logger.e(FUTABER_TAG, "Failed to change the tabs", error)
                    notify(FUTABER_STORE_FAILURE_NOTICE)
                }
            }
        }
    }
    val toggleTab: (FutaberTabKey) -> Unit = { key -> saveTabs { current -> futaberToggleTab(current, key) } }
    // "閉じたタブを元に戻す" (an extension): the shared record of the tabs this mode closed or showed (plan B6), and this
    // run's closes of threads with no shared place.
    var restorableTabCount by appPanels.restorableTabCountState
    LaunchedEffect(tabWriter, sharedTabs, preferences[FutaberPreferenceKeys.TABS]) {
        restorableTabCount = try {
            tabWriter.restorableCount()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Logger.e(FUTABER_TAG, "Failed to count the closed tabs", error)
            0
        }
    }
    val restoreTab: () -> Unit = {
        lastingWork.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                try {
                    // The tab brought back shows through the stores' next snapshot, as it did before.
                    val _ = futaberTabWrites.inTurn { tabWriter.restore() }
                    restorableTabCount = tabWriter.restorableCount()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    Logger.e(FUTABER_TAG, "Failed to bring back a tab", error)
                    notify(FUTABER_STORE_FAILURE_NOTICE)
                }
            }
        }
    }
    val favorites = remember(preferences[FutaberPreferenceKeys.FAVORITES], boards) {
        futaberFavoritesFromStore(preferences[FutaberPreferenceKeys.FAVORITES], boards)
    }
    val favoriteViews = remember(favorites, history) { futaberFavoriteViews(favorites, history) }
    // M14: the pictures kept for a favourite go when the favourite does (a star taken off, a board deleted, the list edited).
    var keptFavoriteKeys by appPanels.keptFavoriteKeysState
    LaunchedEffect(favorites) {
        val now = favorites.mapTo(HashSet()) { it.key }
        val before = keptFavoriteKeys
        keptFavoriteKeys = now
        val files = mediaServices?.fileSystem
        // The whole loop finishes even when a newer favourites change restarts this effect: keptFavoriteKeys has already
        // moved on, so nothing would delete the rest later (audit 36).
        if (before != null && files != null) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            (before - now).forEach { futaberDeleteFavoriteImages(files, it.boardId, it.threadId) }
        }
    }
    // B4: the thread open here is held from the shared tab trim while it is shown.
    val heldThread = openThread
    val heldTabKey = remember(heldThread, boards) {
        heldThread?.let { ref -> boards.firstOrNull { it.id == ref.boardId }?.takeIf { futaberNgScopeKey(it) != null }?.let { futaberCompatTabKey(it, ref.threadId) } }
    }
    DisposableEffect(mediaServices?.store, heldTabKey) {
        val store = mediaServices?.store
        store?.setScreenHeldTabs(ExperienceProfile.FUTABER, setOfNotNull(heldTabKey))
        onDispose { store?.setScreenHeldTabs(ExperienceProfile.FUTABER, emptySet()) }
    }
    // D-B6: the reply drafts too (the other modes' write screens show them; their own drafts are not overwritten).
    LaunchedEffect(drafts, boards, mediaServices?.store) {
        val store = mediaServices?.store ?: return@LaunchedEffect
        delay(1_800)
        try {
            futaberMirrorSharedDrafts(store, drafts, boards)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Logger.e(FUTABER_TAG, "Failed to share the drafts", error)
        }
    }
    // Closing several tabs at once keeps the starred threads' tabs with the extension on (they are not "closed" either).
    // Plan B5 (Q7): a shared tab with a ★ is kept too, wherever the star was set.
    // Read only while the app is started (the starred keys are used by a close the person makes on screen).
    val starLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val sharedStarredKeys by produceState(emptySet<String>(), mediaServices?.store) {
        val store = mediaServices?.store ?: return@produceState
        store.tabs.map(::futaberStarredTabKeys).distinctUntilChanged().flowWithLifecycle(starLifecycle).collect { value = it }
    }
    val closeTabsInBulk: ((List<FutaberTabKey>) -> List<FutaberTabKey>) -> Unit = { transform ->
        val starred = sharedStarredKeys
        saveTabs { current ->
            futaberKeepFavoriteTabs(current, transform(current), favorites, displaySettings.extTabsManage) { key ->
                boards.firstOrNull { it.id == key.boardId }?.takeIf { futaberNgScopeKey(it) != null }
                    ?.let { futaberCompatTabKey(it, key.threadId) in starred } == true
            }
        }
    }
    // [afterSaved] runs only once the changed list is stored (not when nothing changed, nor when the save failed).
    val editFavoritesThen: ((List<FutaberFavorite>) -> List<FutaberFavorite>, () -> Unit) -> Unit = { transform, afterSaved ->
        editPreferenceThen(FutaberPreferenceKeys.FAVORITES, { stored ->
            val current = futaberFavoritesFromStore(stored, boards)
            val next = transform(current)
            if (next == current) null else com.valoser.futacha.shared.classic.StoredRewrite.from(readFutaberFavorites(stored), futaberFavoritesToStore(next, boards))
        }, afterSaved)
    }
    val editFavorites: ((List<FutaberFavorite>) -> List<FutaberFavorite>) -> Unit = { transform -> editFavoritesThen(transform) {} }
    // Patrol results (keyword matches) are shared with the other modes; this mode only lists them.
    val watcher = remember(mediaServices?.store) { mediaServices?.store?.let(::ClassicWatcherRepository) }
    // The shown results on every change, and again when one passes its 7 days (before, read again only when the result
    // rows changed, so a result past its days stayed listed).
    val watchResults by produceState(emptyList<ClassicWatchResult>(), watcher) {
        if (watcher == null) return@produceState
        // Only while the app is started: the list is read again on each change and when a result passes its days.
        watcher.observeShown { Clock.System.now().toEpochMilliseconds() }
            .heldOnFailure { error ->
                Logger.e(FUTABER_TAG, "Failed to read the patrol results", error)
                notify("巡回の結果を読み込めませんでした")
            }
            .flowWithLifecycle(starLifecycle)
            .collect { value = it }
    }
    var watcherOpen by rememberSaveable { mutableStateOf(false) }
    // The extension "外部にじろぐ" (Android): the patrol manager offers it, and "通知" lists its results while chosen.
    val externalWatcher = rememberFutaberExternalWatcher(
        displaySettings.extExternalWatcher, mediaServices?.store, managePanelOpen to watcherOpen
    )
    // ---- Saved threads (保存箱): the shared manual-save index, wherever the user chose to save ----
    val saveLocation = preferences.toshiakiManualSaveLocation()
    val savedFileSystem = mediaServices?.fileSystem
    val savedRepository = remember(savedFileSystem, saveLocation) {
        savedFileSystem?.let { createCompatSavedThreadRepository(it, saveLocation) }
    }
    val appSaved = remember { FutaberAppSavedState(screenMoves) }
    var savedBox by appSaved.savedBoxState
    var savedTick by appSaved.savedTickState
    var savedNotice by appSaved.savedNoticeState
    var offlineView by appSaved.offlineViewState
    // A saved [] means that the last board really was deleted; an unloaded / invalid list must keep favourites.
    val boardsExplicitlyEmpty by stateStore.boardsExplicitlyEmpty.collectAsStateWithLifecycle(false)
    LaunchedEffect(favorites, boards, boardsExplicitlyEmpty) {
        val pruned = if (boardsExplicitlyEmpty && boards.isEmpty()) emptyList() else futaberPruneFavorites(favorites, boards)
        if (pruned != favorites) editFavorites {
            if (boardsExplicitlyEmpty && boards.isEmpty()) emptyList() else futaberPruneFavorites(it, boards)
        }
    }
    // Plan B8a: a removed board's shared tabs go with the board in the shared store, and the strip shows only tabs of
    // registered boards; the old row is left alone (taking a shared tab's key out of it would close the tab everywhere).
    val openKey = thread?.let { FutaberTabKey(it.boardId, it.threadId) }
    // Opening a screen (from the catalog, a tab or the history) is what writes the history.
    val viewedLastPostIds = remember { mutableMapOf<FutaberTabKey?, Pair<Int, String>>() }
    // L-B7 (S22・F03, FutaberOpenRefresh.kt): a catalog row loads its thread first; a tab's opening shows 「新着 N」.
    val catalogOpener = remember { FutaberCatalogOpener() }
    var mixId by rememberSaveable(stateSaver = BoundedSavedNullableText) { mutableStateOf<String?>(null) }.rememberMovedBy(screenMoves)
    val mixIdRef = StateRef({ mixId }, { mixId = it })
    LaunchedEffect(com.valoser.futacha.shared.site.MixAvailability.enabled) {
        if (!com.valoser.futacha.shared.site.MixAvailability.enabled) mixId = null
    }
    val openRefNow: (BoardSummary, FutaberThreadRef) -> Unit = remember(catalogOpener, history, managePanelOpenRef, mixIdRef, appSaved, openThreadRef, preferences, scope, selectedBoardIdRef, stateStore, writePreference) {
        futaberOpenRefAction(
            catalogOpener = catalogOpener,
            history = history,
            managePanelOpenRef = managePanelOpenRef,
            mixIdRef = mixIdRef,
            appSaved = appSaved,
            openThreadRef = openThreadRef,
            preferences = preferences,
            scope = scope,
            selectedBoardIdRef = selectedBoardIdRef,
            stateStore = stateStore,
            writePreference = writePreference,
        )
    }
    // A thread opened over the write screen (a link, an AI command) leaves it first, its text kept; quote mode, where
    // the thread is read under the strip, keeps its own flow. Before, the thread opened behind the write screen.
    // The answer says whether the thread opened (a command tells its done message only then).
    val openRefAnswered: (BoardSummary, FutaberThreadRef, (FutaberMove) -> Unit) -> Unit = { target, ref, answer ->
        if (postTarget != null && !quoteMode) leaveWriteScreenAnswered { left ->
            if (left == FutaberLeave.Left) openRefNow(target, ref)
            answer(left.asMove())
        } else {
            openRefNow(target, ref)
            answer(FutaberMove.Moved)
        }
    }
    val openRef: (BoardSummary, FutaberThreadRef) -> Unit = { target, ref -> openRefAnswered(target, ref) {} }
    // A row or a link of a board that is not registered asks to add it, then opens it (official boards only).
    val boardAdder = remember { FutaberBoardAddController() }
    val openBoardCatalogAnswered: (BoardSummary, (FutaberMove) -> Unit) -> Unit = open@{ target, answer ->
        fun openNow() {
            mixId = null
            selectedBoardId = target.id
            openThread = null
            offlineView = null
            managePanelOpen = false
            writePreference(FutaberPreferenceKeys.LAST_BOARD_ID, target.id)
        }
        // Over the write screen: it is left first, its text kept (as a thread opened over it).
        if (postTarget != null && !quoteMode) return@open leaveWriteScreenAnswered { left ->
            if (left == FutaberLeave.Left) openNow()
            answer(left.asMove())
        }
        openNow()
        answer(FutaberMove.Moved)
    }
    val openBoardCatalog: (BoardSummary) -> Unit = { target -> openBoardCatalogAnswered(target) {} }
    // F-B6 E3: a command that opens the panel on one category; forgotten when the panel closes.
    var manageStartCategory by appPanels.manageStartCategoryState
    LaunchedEffect(managePanelOpen) { if (!managePanelOpen) manageStartCategory = null }
    val addBoardAndOpen: (FutaberBoardAddRequest) -> Unit = { request ->
        boardAdder.openRequest(request, boards, openRef, openBoardCatalog)
    }
    val mixStateHolder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val confirmMixMembers = com.valoser.futacha.shared.ui.board.mix.rememberMixR18Confirmation(mediaServices?.store)
    FutaberAimogeCalendarHost(
        addBoardAndOpen = addBoardAndOpen,
        appPanels = appPanels,
        boards = boards,
        initialBoardDeepLink = initialBoardDeepLink,
        initialThreadDeepLink = initialThreadDeepLink,
        notify = notify,
        onBoardDeepLinkConsumed = onBoardDeepLinkConsumed,
        onThreadDeepLinkConsumed = onThreadDeepLinkConsumed,
        openBoardCatalog = openBoardCatalog,
        openRef = openRef,
    )
    val openTab: (FutaberTabView) -> Unit = { tab ->
        boards.firstOrNull { it.id == tab.key.boardId }?.let { target ->
            openRef(target, FutaberThreadRef(target.id, tab.key.threadId, tab.title, tab.thumbnailUrl, tab.replyCount, keepPosition = true))
            catalogOpener.openedFromTab(FutaberTabKey(target.id, tab.key.threadId))
        }
    }
    var tabSheet by appPanels.tabSheetState
    // "全タブを確認" (the extension "タブの管理（お気に入りのタブを残す・全タブを確認）", FutaberHistoryAndTabCheck.kt).
    val tabChecker = rememberFutaberTabChecker(stateStore, repository)
    val tabStrip: @Composable () -> Unit = {
        FutaberTabStrip(tabViews, openKey, openTab, scale = displaySettings.tabScale, onLongPress = { tabSheet = it })
    }

    LaunchedEffect(managePanelOpen, savedRepository, savedTick) {
        val repo = savedRepository
        if (!managePanelOpen || repo == null) return@LaunchedEffect
        savedBox = savedBox.copy(isLoading = true, errorMessage = null)
        savedBox = try {
            FutaberSavedBoxState(futaberSavedOrder(repo.getAllThreads()), isLoading = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Logger.e(FUTABER_TAG, "Failed to list the saved threads", error)
            FutaberSavedBoxState(emptyList(), isLoading = false, errorMessage = futaberFriendlyLoadError(error, "保存箱", "保存箱を読み込めませんでした"))
        }
    }
    val openSaved: (SavedThread) -> Unit = remember(boards, managePanelOpenRef, appSaved, saveLocation, savedFileSystem, savedRepository, scope) {
        futaberOpenSavedAction(
            boards = boards,
            managePanelOpenRef = managePanelOpenRef,
            appSaved = appSaved,
            saveLocation = saveLocation,
            savedFileSystem = savedFileSystem,
            savedRepository = savedRepository,
            scope = scope,
        )
    }
    val deleteSaved: (SavedThread) -> Unit = { saved ->
        val repo = savedRepository
        if (repo != null) lastingWork.launch {
            try {
                repo.deleteThread(saved.threadId, saved.boardId).getOrThrow()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Logger.e(FUTABER_TAG, "Failed to delete a saved thread", error)
                savedNotice = futaberFriendlyLoadError(error, "保存したスレッド", "削除できませんでした")
            }
            savedTick += 1
        }
    }

    // ---- MHT files: one file per thread, listed in the same box, opened in the app or handed to another app ----
    val mhtLibrary = remember(savedFileSystem, mediaServices?.httpClient) {
        savedFileSystem?.let { FutaberMhtLibrary(it, mediaServices.httpClient) }
    }
    var mhtEntries by appSaved.mhtEntriesState
    var mhtBusy by appSaved.mhtBusyState
    var mhtTick by appSaved.mhtTickState
    LaunchedEffect(managePanelOpen, mhtLibrary, mhtTick) {
        val library = mhtLibrary
        if (!managePanelOpen || library == null) return@LaunchedEffect
        mhtEntries = try {
            library.list() // read off the main thread by the library itself
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            // Not "no files": what was listed stays, and the failure is told.
            Logger.e(FUTABER_TAG, "Failed to list the MHT files", error)
            savedNotice = "MHTファイルの一覧を読み込めませんでした"
            mhtEntries
        }
    }
    val shareFile = rememberCompatShareLauncher()
    val openMht: (FutaberMhtEntry) -> Unit = remember(boards, managePanelOpenRef, appSaved, mhtLibrary, scope, thread) {
        futaberOpenMhtAction(
            boards = boards,
            managePanelOpenRef = managePanelOpenRef,
            appSaved = appSaved,
            mhtLibrary = mhtLibrary,
            scope = scope,
            thread = thread,
        )
    }
    val importMht: (com.valoser.futacha.shared.util.ImageData) -> Unit = { picked ->
        val library = mhtLibrary
        // The mark is set before the launch (a second pick before it started ran a second import) and goes however the
        // import ends.
        if (library != null && mhtBusy == null) {
            mhtBusy = "取り込んでいます…"
            val _ = lastingWork.launchAlwaysCleaning(cleanUp = { mhtBusy = null }) {
                library.import(picked.bytes, picked.fileName, Clock.System.now().toEpochMilliseconds())
                    .onSuccess { savedNotice = com.valoser.futacha.shared.ui.futaber.mht.futaberMhtImportedNotice(it); mhtTick += 1 }
                    .onFailure { error -> savedNotice = futaberFriendlyLoadError(error, "MHTファイル", "MHTファイルを取り込めませんでした") }
            }
        }
    }
    val pickMht = rememberFutaberMhtPickerLauncher(onSelected = importMht, onError = { savedNotice = it })
    val mhtBox = FutaberMhtBox(
        available = mhtLibrary != null,
        entries = mhtEntries,
        busyMessage = mhtBusy,
        onOpen = openMht,
        onShare = { entry -> mhtLibrary?.let { shareFile(entry.title, "multipart/related", it.absolutePath(entry)) } },
        onDelete = { entry ->
            val library = mhtLibrary
            if (library != null) lastingWork.launch {
                library.delete(entry).onFailure { savedNotice = futaberFriendlyLoadError(it, "MHTファイル", "削除できませんでした") }
                mhtTick += 1
            }
        },
        onImport = pickMht,
        thumbnailOf = { entry -> mhtLibrary?.thumbnail(entry) }
    )

    val clearSavedBox: (List<FutaberMhtEntry>, List<SavedThread>) -> Unit = { mhtNow, savedNow ->
        val library = mhtLibrary
        val repo = savedRepository
        lastingWork.launch {
            val failed = futaberClearSavedBox(
                mht = if (library != null) mhtNow else emptyList(),
                saved = if (repo != null) savedNow else emptyList(),
                deleteMht = { entry -> library!!.delete(entry).map { } },
                deleteSaved = { thread -> repo!!.deleteThread(thread.threadId, thread.boardId) }
            )
            if (failed > 0) savedNotice = "${failed}件を削除できませんでした"
            mhtTick += 1
            savedTick += 1
        }
    }

    // What Back and the left-edge swipe of the thread screens do depends on what is on top of it.
    val dialogOpen = savedNotice != null || watcherOpen
    val drawerGestureEnabled = futaberDrawerGestureAllowed(
        drawerOpen = drawerOpen,
        managePanelOpen = managePanelOpen,
        settingsOpen = settingsOpen,
        writing = postTarget != null,
        tabSheetOpen = tabSheet != null,
        dialogOpen = dialogOpen
    )
    // Back on a thread closes the board list first when it is open (it is on top of the thread).
    val threadBack: () -> Unit = {
        if (futaberThreadBack(drawerOpen) == FutaberThreadBack.CloseDrawer) drawerOpen = false else openThread = null
    }
    // The catalog is kept (list, scroll, search) while a thread is open over it.
    val catalogSearch = remember(board?.id) { FutaberCatalogSearchState() }
    val catalogView = remember(board?.id, sortMode) { FutaberCatalogViewState() }
    // Writing is dropped when its board is gone (state is not written while composing, so it is done here).
    LaunchedEffect(postTarget, boards) {
        val target = postTarget
        if (target != null && boards.none { it.id == target.boardId }) postTarget = null
    }
    // The write screen is restored after the screen was rebuilt, the attached file is not (its bytes are not kept): say so.
    var attachmentWasKept by rememberSaveable { mutableStateOf(false) }
    var attachmentChecked by appPosting.attachmentCheckedState
    val hasAttachment = postAttachment.image != null
    LaunchedEffect(hasAttachment) {
        if (!attachmentChecked) {
            attachmentChecked = true
            // With the draft keeping its file, the file comes back from the draft instead (and says so if it cannot).
            val keptByDraft = displaySettings.extDraftAttachment && mediaServices?.fileSystem != null
            if (!keptByDraft && futaberAttachmentLostNoticeDue(attachmentWasKept, postTarget != null, hasAttachment)) notify(FUTABER_ATTACHMENT_LOST_NOTICE)
        }
        attachmentWasKept = hasAttachment
    }
    // The history archive and "全件削除" of the history band (FutaberHistoryAndTabCheck.kt).
    val historyController = rememberFutaberHistoryController(
        stateStore, savedFileSystem, autoSavedThreadRepository, savedRepository, mediaServices?.store, appVersion, notify
    )
    // Deleting a history row cleans up as ふたちゃ does: the other modes' copy of the row (or the bridge would bring it back
    // at the next start), the person's own post numbers of the thread, and the auto-saved copy.
    val deleteHistory: (ThreadHistoryEntry) -> Unit = { entry ->
        launchStore("delete a history row") {
            when (
                val deleted = dismissHistoryEntry(
                    stateStore = stateStore,
                    autoSavedThreadRepository = autoSavedThreadRepository,
                    // The copy an imported archive brought for the row goes with it too.
                    importedHistoryRepository = historyController.importedHistoryRepository,
                    compatibilityStore = mediaServices?.store,
                    entry = entry,
                )
            ) {
                com.valoser.futacha.shared.ui.HistoryDeletion.Done -> Unit
                com.valoser.futacha.shared.ui.HistoryDeletion.NotWritten ->
                    notify(com.valoser.futacha.shared.ui.HISTORY_DELETION_NOT_WRITTEN_MESSAGE)
                is com.valoser.futacha.shared.ui.HistoryDeletion.SavedCopiesLeft -> {
                    deleted.failures.forEach { Logger.e(FUTABER_TAG, "Failed to delete the auto-saved copy", it) }
                    notify(FUTABER_AUTO_SAVE_DELETE_FAILED_NOTICE)
                }
            }
        }
    }

    // B8 (FutaberAiHost.kt): the AI commands forwarded to the thread screen and the catalog.
    val aiScreens = rememberFutaberAiScreens()
    FutaberTheme(themeMode, statusFollowsNavBar = !(settingsOpen || postTarget != null),
        fontFamily = rememberFutaberCustomFontFamily(displaySettings.extCustomFont, mediaServices?.fileSystem, preferences)) {
        CompositionLocalProvider(
            LocalFutaberDisplaySettings provides displaySettings, LocalFutaberAppTasks provides appTasks,
            LocalFutaberWallpaperFiles provides mediaServices?.fileSystem,
            com.valoser.futacha.shared.ui.LocalAppNotice provides notify,
        ) {
        mediaHost {
        FutaberMainLayout(
            addBoardAndOpen = addBoardAndOpen,
            aiScreens = aiScreens,
            appPanels = appPanels,
            appVersion = appVersion,
            autoSavedThreadRepository = autoSavedThreadRepository,
            boards = boards,
            bulkAddBoards = bulkAddBoards,
            catalogNgWordsRef = StateRef({ catalogNgWords }),
            catalogOpener = catalogOpener,
            catalogPhashThreshold = catalogPhashThreshold,
            clearSavedBox = clearSavedBox,
            clipboardManager = clipboardManager,
            closeTabsInBulk = closeTabsInBulk,
            confirmMixMembers = confirmMixMembers,
            deleteHistory = deleteHistory,
            deleteKeyRef = StateRef({ deleteKey }),
            deleteSaved = deleteSaved,
            displaySettings = displaySettings,
            displayStyle = displayStyle,
            drawerGestureEnabled = drawerGestureEnabled,
            drawerOpenRef = StateRef({ drawerOpen }, { drawerOpen = it }),
            editBoards = editBoards,
            reorderBoards = reorderBoards,
            editDrafts = editDrafts,
            clearSentDraft = clearSentDraft,
            editFavorites = editFavorites,
            editFavoritesThen = editFavoritesThen,
            editPreference = editPreference,
            externalWatcher = externalWatcher,
            favoriteViews = favoriteViews,
            favorites = favorites,
            history = history,
            historyController = historyController,
            launchStore = { what, block -> launchStore(what, block) },
            changeDeleteKey = changeDeleteKey,
            manageHistoryRowsMemo = manageHistoryRowsMemo,
            managePanelOpenRef = StateRef({ managePanelOpen }, { managePanelOpen = it }),
            mediaServices = mediaServices,
            mhtBox = mhtBox,
            mixIdRef = StateRef({ mixId }, { mixId = it }),
            mixStateHolder = mixStateHolder,
            mockRepository = mockRepository,
            ngHeadersRef = StateRef({ ngHeaders }),
            ngRules = ngRules,
            ngWordsRef = StateRef({ ngWords }),
            notify = notify,
            appSaved = appSaved,
            onArchiveReportEnqueued = onArchiveReportEnqueued,
            onRefreshHistory = onRefreshHistory,
            openBoardCatalog = openBoardCatalog,
            openInBrowser = openInBrowser,
            openPost = openPost,
            openRef = openRef,
            openSaved = openSaved,
            openTab = openTab,
            openThreadRef = StateRef({ openThread }, { openThread = it }),
            parityB7b = parityB7b,
            pasteboardLink = pasteboardLink,
            pickerPreferenceRef = StateRef({ pickerPreference }),
            postAttachment = postAttachment,
            appPosting = appPosting,
            postCleared = postCleared,
            postCommentRef = StateRef({ postComment }, { postComment = it }),
            postSettings = postSettings,
            postSubjectRef = StateRef({ postSubject }, { postSubject = it }),
            postTargetRef = StateRef({ postTarget }, { postTarget = it }),
            preferences = preferences,
            preferredFileManagerRef = StateRef({ preferredFileManager }),
            quoteModeRef = StateRef({ quoteMode }, { quoteMode = it }),
            quoteTarget = quoteTarget,
            registerNgThread = registerNgThread,
            repository = repository,
            restoreTab = restoreTab,
            leaveWriteScreen = leaveWriteScreen,
            saveTabs = saveTabs,
            savedFileSystem = savedFileSystem,
            savedRepository = savedRepository,
            scope = scope,
            screenOverlay = screenOverlay,
            selectedBoardIdRef = StateRef({ selectedBoardId }, { selectedBoardId = it }),
            selfPostMapRef = StateRef({ selfPostMap }),
            sendPost = sendPost,
            settingsOpenRef = StateRef({ settingsOpen }, { settingsOpen = it }),
            sharedFeatures = sharedFeatures,
            stateStore = stateStore,
            tabChecker = tabChecker,
            tabKeys = tabKeys,
            tabStrip = tabStrip,
            tabViews = tabViews,
            threadBack = threadBack,
            threadRepository = threadRepository,
            toggleTab = toggleTab,
            urlSchemeOpener = urlSchemeOpener,
            viewedLastPostIds = viewedLastPostIds,
            watchResultsRef = StateRef({ watchResults }),
            watcher = watcher,
            watcherOpenRef = StateRef({ watcherOpen }, { watcherOpen = it }),
            writePreference = writePreference,
            board = board,
            thread = thread,
            sortMode = sortMode,
            catalogNgIndex = catalogNgIndex,
            catalogSharedNg = catalogSharedNg,
            catalogPhashRules = catalogPhashRules,
            catalogSearch = catalogSearch,
            catalogView = catalogView,
            catalogExtras = catalogExtras,
        )
        // Registered while the list is open, so it is the newest handler and Back closes the list before the screen under it
        // (a handler composed once at the start would be older than the thread screen's and lose to it). S27: iOS's edge
        // swipe does not close it (futaber's); Android's system Back does (look doc §1.6).
        if (drawerOpen) BackHandler(enabled = true) { drawerOpen = false }
        // First launch without a board choice: show the board list straight away.
        LaunchedEffect(boards.isEmpty()) {
            if (boards.isNotEmpty() && selectedBoardId == null && preferences[FutaberPreferenceKeys.LAST_BOARD_ID] == null) {
                drawerOpen = true
            }
        }
        val manageStore = mediaServices?.store
        if (watcherOpen && manageStore != null) {
            // The patrol scans the boards of the shared store; make sure this mode's boards are in it.
            LaunchedEffect(boards) { launchStore("share the boards with the patrol") { manageStore.importModernBoards(boards) } }
            CompositionLocalProvider(LocalCompatibilityPalette provides futaberMediaPalette(LocalFutaberColors.current)) {
                ToshiakiWatcherManager(
                    store = manageStore,
                    repository = repository,
                    onDismiss = { watcherOpen = false },
                    onResultsChanged = {},
                    onOpenExternal = externalWatcher?.let { it::openManager },
                    resultsLocation = "管理画面の「通知」"
                )
            }
        }
        FutaberBoardAddHost(boardAdder, boards, stateStore, openRef, openBoardCatalog, notify)
        FutaberAiCatalogReceiver(aiScreens, board, catalogView, catalogSearch, shown = (!com.valoser.futacha.shared.site.MixAvailability.enabled || mixId == null) && offlineView == null && thread == null)
        FutaberAiCommandHost(
            screens = aiScreens,
            inbox = aiInbox,
            stateStore = stateStore,
            context = FutaberAiContext(
                boards = boards, history = history,
                currentBoard = if (!com.valoser.futacha.shared.site.MixAvailability.enabled || mixId == null) offlineView?.board ?: board else null,
                currentThread = if (!com.valoser.futacha.shared.site.MixAvailability.enabled || mixId == null) offlineView?.ref ?: thread else null,
                mixVisible = com.valoser.futacha.shared.site.MixAvailability.enabled && mixId != null,
                historyRefreshAvailable = onRefreshHistory != null,
                cookiesAvailable = mediaServices?.cookieRepository != null,
                savedThreadsAvailable = savedRepository != null,
                appVersion = appVersion
            ),
            actions = FutaberAiAppActions(
                setDrawerOpen = { drawerOpen = it },
                closeOverlays = { settingsOpen = false; parityB7b.settingsAtNg = false; managePanelOpen = false },
                openBoard = openBoardCatalogAnswered,
                refreshCatalog = { catalogRefreshSignal += 1 },
                openManage = { managePanelOpen = true },
                refreshHistory = onRefreshHistory,
                openThread = openRefAnswered,
                addBoardAndOpen = addBoardAndOpen,
                openSettings = { settingsOpen = true },
                openManageAt = { category -> manageStartCategory = category; managePanelOpen = true },
                openNgSettings = { parityB7b.settingsAtNg = true; settingsOpen = true },
                setCatalogMode = { target, mode ->
                    val offered = mode in futaberCatalogSortsFor(displaySettings.extCatalogModes).map { it.mode }
                    if (offered) {
                        if (displaySettings.extSortByBoard) {
                            val boardIds = boards.map { it.id } + boards.map(::futaberStoredBoardId)
                            editPreference(FutaberPreferenceKeys.CATALOG_SORT_BY_BOARD) { stored ->
                                com.valoser.futacha.shared.classic.StoredRewrite.fromDisposable(
                                    futaberSortByBoardAfter(stored, target.id, mode, boardIds, futaberStoredBoardId(target)),
                                    com.valoser.futacha.shared.classic.FUTABER_SORT_BY_BOARD_DISPOSABLE,
                                )
                            }
                        } else writePreference(FutaberPreferenceKeys.CATALOG_SORT, mode.name)
                    }
                    offered
                },
                openCookies = if (mediaServices?.cookieRepository != null) { { cookiesOpen = true } } else null,
                openUrl = openInBrowser,
                // Carried out within the command, so its "しました" is told only once the change is stored (audit L18).
                deleteHistory = { entry ->
                    dismissHistoryEntry(
                        stateStore = stateStore,
                        autoSavedThreadRepository = autoSavedThreadRepository,
                        importedHistoryRepository = historyController.importedHistoryRepository,
                        compatibilityStore = mediaServices?.store,
                        entry = entry,
                    ).also { deleted ->
                        if (deleted is com.valoser.futacha.shared.ui.HistoryDeletion.SavedCopiesLeft) {
                            deleted.failures.forEach { Logger.e(FUTABER_TAG, "Failed to delete the auto-saved copy", it) }
                        }
                    }
                },
                clearHistory = { historyController.clearAll() },
                editBoards = { transform -> stateStore.updateBoards(transform) },
                openDraft = { target, subject, comment, answer ->
                    // The comment is added to what is typed (openPost); a subject typed already stays and that is told.
                    openPostAnswered(target, comment) { opened ->
                        if (opened == FutaberMove.Moved) {
                            val next = futaberSubjectWithAiDraft(typed = postSubject, offered = subject)
                            if (subject.isNotEmpty() && next != subject) notify(FUTABER_AI_SUBJECT_KEPT_NOTICE)
                            postSubject = next
                        }
                        answer(opened)
                    }
                },
                draftRefused = { _ -> futaberAiDraftRefusedWhileSending(appPosting.postsInFlight.draftKey) },
                savedRepository = savedRepository,
                onSavedChanged = { savedTick += 1 }
            ),
            notify = notify
        )
        FutaberHistoryDialogs(historyController)
        FutaberForegroundPatrol(
            displaySettings.extForegroundPatrol, mediaServices?.store, repository, boards, preferences, notify
        )
        val cookieServices = mediaServices
        if (cookiesOpen && cookieServices != null) {
            FutaberSharedSettingsHost("cookies", cookieServices, appVersion, stateStore) { cookiesOpen = false }
        }
        savedNotice?.let { text ->
            val colors = LocalFutaberColors.current
            FutachaAppLockAwareWindow {
                AlertDialog(
                    onDismissRequest = { savedNotice = null },
                    containerColor = colors.bar,
                    titleContentColor = colors.body,
                    textContentColor = colors.body,
                    text = { Text(text) },
                    confirmButton = { TextButton(onClick = { savedNotice = null }) { Text("閉じる", color = colors.link) } }
                )
            }
        }
        FutaberSettingsHost(
            appVersion = appVersion,
            boards = boards,
            catalogImageRules = catalogImageRules,
            catalogNgWordsRef = StateRef({ catalogNgWords }),
            catalogThreadRules = catalogThreadRules,
            catalogWordRules = catalogWordRules,
            deleteKeyRef = StateRef({ deleteKey }),
            deleteNgRule = deleteNgRule,
            deleteNgRules = deleteNgRules,
            displaySettings = displaySettings,
            history = history,
            imageNgRules = imageNgRules,
            launchStore = { what, block -> launchStore(what, block) },
            changeDeleteKey = changeDeleteKey,
            mediaServices = mediaServices,
            ngHeadersRef = StateRef({ ngHeaders }),
            ngWordsRef = StateRef({ ngWords }),
            notify = notify,
            onArchiveReportEnabledChanged = onArchiveReportEnabledChanged,
            onWatchAlertSettingChangeRequested = onWatchAlertSettingChangeRequested,
            parityB7b = parityB7b,
            postSettings = postSettings,
            preferences = preferences,
            registerNgThreadTarget = registerNgThreadTarget,
            settingsOpenRef = StateRef({ settingsOpen }, { settingsOpen = it }),
            stateStore = stateStore,
            themeMode = themeMode,
            threadDetailRules = threadDetailRules,
            watcherOpenRef = StateRef({ watcherOpen }, { watcherOpen = it }),
            writePreference = writePreference,
        )
        // The notice goes over everything, the settings screen included.
        appNotice?.let { text ->
            com.valoser.futacha.shared.ui.board.HideNoticeAfter(text, FUTABER_NOTICE_MILLIS) {
                if (appNotice == text) appNotice = null
            }
            val noticeColors = LocalFutaberColors.current
            // Above the bottom bar (and the tab strip) of the catalog and the thread; the other screens have none.
            val aboveBars = if (settingsOpen || postTarget != null) 0 else
                FUTABER_BOTTOM_BAR_HEIGHT_DP + if (tabViews.isNotEmpty()) FUTABER_TAB_STRIP_HEIGHT_DP else 0
            Box(Modifier.fillMaxSize()) {
                Text(
                    text = text,
                    color = noticeColors.onAccent,
                    fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = aboveBars.dp)
                        .fillMaxWidth().background(noticeColors.accent)
                        .clickable(onClickLabel = "閉じる") { appNotice = null }
                        .padding(8.dp).testTag("futaber-app-notice")
                )
            }
        }
        }
        }
    }
}

/**
 * The screen with no board: a top bar with the settings (which also hold the mode switch) and the way to add one. The
 * board list opens in its edit mode, which has the "板を追加" row.
 */
@Composable
internal fun FutaberNoBoards(onAddBoard: () -> Unit, onOpenSettings: () -> Unit) {
    val colors = LocalFutaberColors.current
    Column(Modifier.fillMaxSize().background(colors.background).testTag("futaber-no-boards")) {
        Row(
            Modifier.fillMaxWidth().background(colors.navBar).statusBarsPadding().height(FUTABER_TOP_BAR_HEIGHT_DP.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "ふたばー", color = colors.navTitle, fontSize = 17.sp,
                modifier = Modifier.weight(1f).padding(start = 16.dp)
            )
            FutaberNavButton(Icons.Outlined.Settings, "設定", "futaber-open-settings", 50, onOpenSettings)
        }
        HorizontalDivider(color = colors.navSeparator, thickness = 0.5.dp)
        Column(
            Modifier.weight(1f).fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text("板が登録されていません", color = colors.body, fontSize = 14.sp, textAlign = TextAlign.Center)
            TextButton(onClick = onAddBoard, modifier = Modifier.testTag("futaber-no-boards-add")) {
                Text("板を追加", color = colors.link)
            }
            TextButton(onClick = onOpenSettings, modifier = Modifier.testTag("futaber-no-boards-settings")) {
                Text("設定を開く", color = colors.link)
            }
        }
    }
}

/**
 * How far below the status area the manage panel starts: under the catalog's navigation bar, or under the thread's
 * title row (the thread has no bar at the top).
 */
internal fun futaberManagePanelTopDp(threadShown: Boolean): Int =
    if (threadShown) FUTABER_THREAD_TITLE_ROW_DP else FUTABER_TOP_BAR_HEIGHT_DP

/** Its own recomposition scope: state read in [content] composes only [content] again (re-audit M22). */
@Composable
internal fun FutaberRecomposeScope(content: @Composable () -> Unit) {
    content()
}

/** What one screen of the catalog ⇄ thread slide draws, kept while it slides out. */
internal data class FutaberShownScreen(
    val mixId: String?,
    val offline: FutaberOfflineView?,
    val board: BoardSummary?,
    val thread: FutaberThreadRef?,
    val catalog: FutaberShownCatalog? = null
)

internal data class FutaberShownCatalog(
    val sortMode: com.valoser.futacha.shared.model.CatalogMode,
    val ngIndex: com.valoser.futacha.shared.classic.ClassicCatalogRuleIndex?,
    val sharedNg: com.valoser.futacha.shared.ui.ftutter.FtutterNgMatcher?,
    val phashRules: List<com.valoser.futacha.shared.classic.ClassicNgRule>,
    val search: FutaberCatalogSearchState,
    val view: FutaberCatalogViewState,
    val extras: FutaberCatalogExtras
)
