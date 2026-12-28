package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.ui.isMockBoard
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.appliesToThreadImage
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.futaber.FutaberMediaServices
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.classic.ftutter.ftutterCanonicalThreadUrl
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.ui.board.FolderUse

// The thread pane of the ftutter app: loads the thread, owns its dialogs and hands the screen its callbacks. Split out of FtutterApp.kt.

/** スレッド画面と、履歴・読み位置・既読・外部アーカイブ通知の保存をつなぐ。 */
@Composable
internal fun FtutterThreadHost(
    board: BoardSummary,
    ref: FtutterThreadRef,
    initialPage: com.valoser.futacha.shared.model.ThreadPage?,
    refreshOnOpen: Boolean,
    startAtTop: Boolean,
    openingVisit: com.valoser.futacha.shared.ui.board.thread.ThreadOpeningVisit,
    onPageSnapshot: (com.valoser.futacha.shared.model.ThreadPage) -> Unit,
    autoSavedThreadRepository: com.valoser.futacha.shared.repository.SavedThreadRepository?,
    @com.valoser.futacha.shared.util.OutlivesTheScreen onThreadPageRead: suspend (String, FtutterTabSeed) -> Unit,
    repository: BoardRepository,
    httpClient: com.valoser.futacha.shared.network.http.FutachaHttp?,
    stateStore: AppStateStore,
    history: List<ThreadHistoryEntry>,
    preferences: Map<String, String>,
    design: FtutterDesignSettings,
    selfPostMap: Map<String, List<String>>,
    store: com.valoser.futacha.shared.classic.ClassicStore?,
    onArchiveReportEnqueued: ((Int) -> Unit)?,
    savePreference: (String, String) -> Unit,
    savePreferencesTogether: FtutterSaveTogether,
    editPreference: (String, com.valoser.futacha.shared.classic.StoredEdit) -> Unit,
    onOpenThreadUrl: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit,
    onNotice: (String) -> Unit,
    onOpenDrawer: () -> Unit,
    onFallen: () -> Unit,
    tabOnTop: Boolean,
    tabStrip: @Composable () -> Unit,
    ngRules: List<FtutterNgRule>,
    boards: List<BoardSummary>,
    onSaveNgRules: FtutterNgEdit,
    manualMarks: List<com.valoser.futacha.shared.classic.ManualPostMark>,
    deleteKey: String,
    onReply: (String?) -> Unit,
    refreshSignal: Int,
    gesture: FtutterGestureSettings,
    onAppGesture: (FtutterGestureAction) -> Unit,
    onAppMenuGesture: (FtutterGestureAction) -> Unit,
    onSwipeTab: (Boolean) -> Unit,
    onEditToolbar: () -> Unit,
    mediaServices: FutaberMediaServices?,
    onSoudaneSent: () -> Unit,
    extensions: FtutterExtensions = FtutterExtensions(),
    commonNgWords: List<String> = emptyList(),
    commonNgHeaders: List<String> = emptyList(),
    compatNgRules: List<ClassicNgRule> = emptyList(),
    threadActions: FtutterThreadActions? = null
) {
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val colors = LocalFtutterColors.current
    // 画像の保存・画像検索・スレの保存は、ふたちゃ・ふたばー風と同じ共有の部品と保存先。
    val sharedFeatures = com.valoser.futacha.shared.ui.futaber.rememberFutaberSharedFeatures(mediaServices, repository)
    val mediaTab = remember(board, ref.threadId) {
        com.valoser.futacha.shared.ui.futaber.futaberMediaTab(
            board, com.valoser.futacha.shared.ui.futaber.FutaberThreadRef(board.id, ref.threadId, ref.title, ref.thumbnailUrl, 0), 0L
        )
    }
    val mediaStore = mediaServices?.store
    val saver = if (mediaStore != null) {
        com.valoser.futacha.shared.ui.futaber.rememberFutaberMediaSaver(
            mediaStore, preferences, mediaServices.httpClient, mediaServices.fileSystem, mediaTab.boardKey, mediaTab.key
        ) { onNotice(it) }
    } else null
    val destinationKey = com.valoser.futacha.shared.classic.classicPreferenceStorageKey("storage", "dummyDownloadDir")
    val chooseDestination = com.valoser.futacha.shared.ui.board.rememberDirectoryPickerLauncher(
        onDirectorySelected = { location ->
            val target = mediaStore ?: return@rememberDirectoryPickerLauncher
            com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
                target.savePreference(destinationKey, with(com.valoser.futacha.shared.model.SaveLocation.Companion) { location.toRawString() })
            }.onFailure { onNotice("保存先を記録できませんでした") }
        },
        use = FolderUse.SETTING,
    )
    val saveService = remember(mediaServices) {
        val client = mediaServices?.httpClient
        val fs = mediaServices?.fileSystem
        if (client != null && fs != null) com.valoser.futacha.shared.service.SingleMediaSaveService(client, fs) else null
    }
    val copyImage = com.valoser.futacha.shared.ui.image.rememberImageCopyAction(mediaServices?.httpClient) { onNotice(it) }
    val mediaTools = FtutterMediaSaveTools(
        destinationLabel = ftutterDestinationLabel(com.valoser.futacha.shared.ui.toshiaki.parseCompatSaveLocation(preferences[destinationKey])),
        chooseDestination = chooseDestination,
        // The saver asks "ファイルに保存／写真に保存" (API 29+) itself; asked here as well, one save asked twice. Batches stay
        // in the folder.
        saveOne = { url -> saver?.saveOrShare(url, shareAfterSave = false) ?: onNotice("保存機能を初期化できませんでした") },
        saveMany = { urls, location, onProgress ->
            val service = saveService
            val fs = mediaServices?.fileSystem
            if (service == null || fs == null) FtutterBatchSaveResult(0, urls, "保存機能を初期化できませんでした") else {
                ftutterSaveMediaBatch(service, fs, urls, mediaTab.boardKey, mediaTab.key, location, mediaTab.title, onProgress)
            }
        },
        isSaving = saver?.isSaving == true,
        copyImage = copyImage,
        withDestination = { start -> if (saver != null) saver.withSaveDestination(start) else start(null) }
    )
    val hostDialogs = remember { FtutterThreadHostState() }
    var searchUrl by hostDialogs.searchUrlState
    var searchStart by hostDialogs.searchStartState
    var savePage by hostDialogs.savePageState
    val features = sharedFeatures
    searchUrl?.let { url ->
        val client = mediaServices?.httpClient
        if (client != null && features != null) {
            androidx.compose.runtime.CompositionLocalProvider(
                com.valoser.futacha.shared.ui.toshiaki.LocalCompatibilityPalette provides ftutterMediaPalette(colors),
                com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures provides features
            ) {
                com.valoser.futacha.shared.ui.board.thread.ThreadImageSearchDialog(url, client, mediaServices.cookieRepository,
                    startTarget = searchStart,
                    onDismiss = { searchUrl = null; searchStart = null }, openExternal = rememberFtutterUrlLauncher(preferences), preferredTarget = if (preferences.ftutterBool(FtutterKeys.IMAGE_SEARCH_ASCII2D, false))
                        com.valoser.futacha.shared.ui.toshiaki.ToshiakiImageSearchTarget.ASCII2D_URL else com.valoser.futacha.shared.ui.toshiaki.ToshiakiImageSearchTarget.GOOGLE_URL)
            }
        } else {
            LaunchedEffect(url) { searchUrl = null; onNotice("画像検索は使えません") }
        }
    }
    savePage?.let { page ->
        if (features != null) {
            androidx.compose.runtime.CompositionLocalProvider(
                com.valoser.futacha.shared.ui.toshiaki.LocalCompatibilityPalette provides ftutterMediaPalette(colors)
            ) {
                FtutterHtmlSaveDialog(
                    preferences = preferences, save = savePreference,
                    features = features,
                    page = page,
                    boardKey = com.valoser.futacha.shared.classic.futaber.futaberCompatBoardKey(board),
                    boardName = board.name,
                    boardUrl = com.valoser.futacha.shared.classic.futaber.futaberCanonicalBoardUrl(board),
                    title = ref.title.ifBlank { page.posts.firstOrNull()?.let { com.valoser.futacha.shared.parser.resolveThreadTitle(it, "") }.orEmpty() },
                    onDismiss = { savePage = null }
                )
            }
        } else {
            LaunchedEffect(page) { savePage = null; onNotice("保存機能を初期化できませんでした") }
        }
    }
    // 拡張「画像の長押しメニュー」の画像NG登録（ふたちゃ・ふたばー風と共有のルール）と、似た画像の判定。
    val boardKeyForNg = remember(board) { com.valoser.futacha.shared.classic.futaber.futaberCompatBoardKey(board) }
    val tabKeyForNg = remember(board, ref.threadId) { com.valoser.futacha.shared.classic.futaber.futaberCompatTabKey(board, ref.threadId) }
    val imageMenuOn = FtutterExtension.IMAGE_MENU in extensions
    val phashRules = remember(compatNgRules, boardKeyForNg, tabKeyForNg, imageMenuOn) {
        if (!imageMenuOn) emptyList() else compatNgRules.filter {
            it.kind == com.valoser.futacha.shared.classic.ClassicNgKind.THREAD_IMAGE_PHASH &&
                it.appliesToThreadImage(boardKeyForNg, tabKeyForNg)
        }
    }
    // Made once per store: a fallback flow made at each composition was collected again at each composition.
    val sharedPreferencesFlow = mediaServices?.store?.preferences
    val sharedPreferences by androidx.compose.runtime.remember(sharedPreferencesFlow) {
        sharedPreferencesFlow ?: kotlinx.coroutines.flow.flowOf(emptyMap<String, String>())
    }.collectAsStateWithLifecycle(emptyMap())
    val phashThreshold = sharedPreferences[com.valoser.futacha.shared.ui.futaber.futaberImageNgThresholdKey]?.toIntOrNull()
        ?: com.valoser.futacha.shared.classic.ClassicImagePhash.DEFAULT_THRESHOLD
    var imageNgTarget by hostDialogs.imageNgTargetState
    imageNgTarget?.let { (imageUrl, postId) ->
        val registerStore = mediaServices?.store
        if (features != null && registerStore != null) {
            androidx.compose.runtime.CompositionLocalProvider(
                com.valoser.futacha.shared.ui.toshiaki.LocalCompatibilityPalette provides ftutterMediaPalette(colors)
            ) {
                com.valoser.futacha.shared.ui.board.FutachaImageNgRegistration(
                    features, boardKeyForNg, com.valoser.futacha.shared.classic.ClassicImageNgSource.THREAD, imageUrl, "No.$postId",
                    { imageNgTarget = null },
                    // 「この板のみ」の時は、このモードの板を共有ストアへ取り込んでから書く（ふたばー風と同じ）。
                    prepareBoardScope = com.valoser.futacha.shared.ui.futaber.futaberCatalogImageNgPreparation(registerStore, listOf(board))
                )
            }
        } else {
            LaunchedEffect(imageUrl) { imageNgTarget = null; onNotice("画像NGは使えません") }
        }
    }
    // 拡張「MHTで保存」：形式を選んで、ふたちゃ・ふたばー風と共有のMHTの保存へ。
    var mhtPage by hostDialogs.mhtPageState
    var mhtFull by hostDialogs.mhtFullState
    val mhtFileSystem = mediaServices?.fileSystem
    mhtPage?.let { page ->
        val full = mhtFull
        if (mhtFileSystem == null) {
            LaunchedEffect(page) { mhtPage = null; onNotice("MHTの保存は使えません") }
        } else if (full == null) {
            FutachaAppLockAwareWindow { androidx.compose.material3.AlertDialog(
                onDismissRequest = { mhtPage = null },
                title = { androidx.compose.material3.Text("MHTで保存") },
                text = {
                    androidx.compose.foundation.layout.Column(Modifier.verticalScroll(rememberScrollState())) {
                        androidx.compose.material3.TextButton(onClick = { mhtFull = false }, modifier = Modifier.testTag("ftutter-mht-thumbs")) {
                            androidx.compose.material3.Text("サムネイルのみ")
                        }
                        androidx.compose.material3.TextButton(onClick = { mhtFull = true }, modifier = Modifier.testTag("ftutter-mht-full")) {
                            androidx.compose.material3.Text("本体画像もダウンロードする")
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { androidx.compose.material3.TextButton(onClick = { mhtPage = null }) { androidx.compose.material3.Text("キャンセル") } },
                modifier = Modifier.testTag("ftutter-mht-choice")
            ) }
        } else {
            val mhtClient = mediaServices.httpClient
            val library = remember(mhtFileSystem, mhtClient) {
                com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtLibrary(mhtFileSystem, mhtClient)
            }
            val request = remember(page) {
                com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtSaveRequest(
                    boardKey = boardKeyForNg,
                    boardName = board.name,
                    boardUrl = com.valoser.futacha.shared.classic.futaber.futaberCanonicalBoardUrl(board),
                    threadId = ref.threadId,
                    title = ref.title.ifBlank { page.posts.firstOrNull()?.let { com.valoser.futacha.shared.parser.resolveThreadTitle(it, "") }.orEmpty() },
                    threadUrl = ftutterThreadUrl(board, ref.threadId),
                    page = page
                )
            }
            androidx.compose.runtime.CompositionLocalProvider(
                com.valoser.futacha.shared.ui.toshiaki.LocalCompatibilityPalette provides ftutterMediaPalette(colors)
            ) {
                com.valoser.futacha.shared.ui.board.FutachaMhtSaveRun(library, request, full) { mhtPage = null; mhtFull = null }
            }
        }
    }
    val entry = remember(history, board.id, ref.threadId) {
        com.valoser.futacha.shared.ui.futaber.findFutaberHistoryEntry(history, board, ref.threadId)
    }
    // 開いた時の履歴（読み位置）。開いている間に書き換わっても、復元には最初の値を使う。
    val openedEntry = remember(board.id, ref.threadId) { entry }
    val threadUrl = remember(board, ref.threadId) { ftutterCanonicalThreadUrl(ftutterThreadUrl(board, ref.threadId)) }
    val currentPreferences by rememberUpdatedState(preferences)
    // 保存は原作の`kokomade`と同じ「読んだ返信の数」（OPを含まない）。画面は「読んだレスの数」（OPを含む）で扱う。
    val storedRead = remember(board.id, ref.threadId) {
        parseFtutterReadCounts(preferences[FtutterKeys.READ_COUNTS])[threadUrl]?.let(::ftutterPostsReadFromStored)
    }
    openingVisit.initialize(storedRead) {
        ftutterReadBoundaryId(preferences[FTUTTER_READ_BOUNDARIES_KEY], threadUrl, storedRead)
            ?: openedEntry?.lastViewedSnapshot?.lastPostId?.takeIf { openedEntry.lastViewedSnapshot.postCount == storedRead }
    }
    val selfIds = remember(selfPostMap, board.id, ref.threadId) {
        com.valoser.futacha.shared.ui.board.thread.buildSelfPostIdentifierSet(
            com.valoser.futacha.shared.ui.board.thread.buildPersistedSelfPostIdentifiers(
                selfPostMap,
                com.valoser.futacha.shared.ui.board.thread.buildThreadScopedSelfPostKey(board.id, ref.threadId),
                ref.threadId
            )
        )
    }
    // The store's writes asked for here run on lasting work: leaving the thread never cuts them.
    fun launchStore(what: String, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit) {
        lastingWork.launch {
            try { block() } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Throwable) { com.valoser.futacha.shared.util.Logger.e("Ftutter", "Failed to $what", error) }
        }
    }
    // 画面を離れる時の書き込み（読み位置）。この画面ごと外れる時（設定を開く・戻る・モードの切り替え）も同じ破棄の中で
    // 画面の[scope]は取り消されるので、すぐに始めて取り消されない形で最後まで書く（2026-10-14の監査B：設定から戻ると読み位置が消えた）。
    fun launchLastingStore(what: String, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit) {
        lastingWork.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                try { block() } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (error: Throwable) { com.valoser.futacha.shared.util.Logger.e("Ftutter", "Failed to $what", error) }
            }
        }
    }
    val reportedPostNgRules = rememberFtutterReportedPostNgRules(compatNgRules)
    // スレッドごとに画面を作り直す（監査A2）。同じ位置のまま別のスレッドへ替えると、離れる時の保存が新しいスレッドの
    // ものへ差し替わってから呼ばれ、前のスレッドの読み位置・既読数が保存されなかった。作り直せば、前のスレッドの画面は
    // 前のスレッドの状態と保存先のまま破棄される。
    androidx.compose.runtime.key(board.id, ref.threadId) {
    val deviceCopy = remember(board, ref.threadId, threadUrl, autoSavedThreadRepository, mediaServices) {
        val bodies = store?.takeUnless { board.isMockBoard() }
        com.valoser.futacha.shared.ui.futaber.futaberDeviceCopyLoader(
            autoSavedThreadRepository, mediaServices?.fileSystem, bodies, board, ref.threadId, webAddresses = true
        )?.let { read ->
            FtutterDeviceCopy(read, keep = { page ->
                if (bodies != null) launchStore("keep the thread's copy") {
                    com.valoser.futacha.shared.ui.board.thread.keepDeviceThreadCopy(bodies, threadUrl, board.name, ref.title, page)
                }
            })
        }
    }
    FtutterThreadScreen(
        deviceCopy = deviceCopy,
        board = board,
        ref = ref,
        initialPage = initialPage,
        refreshOnOpen = refreshOnOpen,
        startAtTop = startAtTop,
        onPageSnapshot = onPageSnapshot,
        repository = repository,
        httpClient = httpClient,
        preferences = preferences,
        design = design,
        history = openedEntry,
        confirmedFallen = ftutterHistoryIsFallen(entry),
        selfIds = selfIds,
        storedReadCount = storedRead,
        openingTracker = openingVisit.tracker,
        onReadBoundary = { count, postId ->
            editPreference(FTUTTER_READ_BOUNDARIES_KEY) { stored ->
                ftutterReadBoundariesAfter(stored, threadUrl, count, postId, ftutterReadRecordsToKeep(preferences))
                    ?.let { com.valoser.futacha.shared.classic.StoredRewrite.fromDisposable(it, com.valoser.futacha.shared.classic.FTUTTER_READ_COUNTS_DISPOSABLE) }
            }
        },
        savePreference = savePreference,
        savePreferencesTogether = savePreferencesTogether,
        onReadCount = { count ->
            // 保存されている記録に当てる（監査M2：スレを切り替えた直後に、前のスレの記録が古い値で上書きされて消えていた）。
            editPreference(FtutterKeys.READ_COUNTS) { stored ->
                val counts = parseFtutterReadCounts(stored)
                val next = ftutterReadCountAfter(counts[threadUrl], ftutterStoredFromPostsRead(count))
                if (counts[threadUrl] == next) null else {
                    // 新しい記録を先頭に置き、保存値に入らない分は今のタブ・保護したスレ以外の古いものから落とす（L129）。
                    val updated = linkedMapOf(threadUrl to next).apply { counts.forEach { (k, v) -> if (k != threadUrl) put(k, v) } }
                    com.valoser.futacha.shared.classic.StoredRewrite.fromDisposable(
                        encodeFtutterReadCounts(ftutterTrimReadCounts(updated, ftutterReadRecordsToKeep(preferences) + threadUrl)),
                        com.valoser.futacha.shared.classic.FTUTTER_READ_COUNTS_DISPOSABLE,
                    )
                }
            }
        },
        onPageLoaded = { posts ->
            launchStore("update history after load") {
                val wrong = ftutterTitlesOfReplies(setOfNotNull(ref.title, openedEntry?.title), posts)
                stateStore.updateHistory { ftutterHistoryAfterLoad(it, board.id, ref.threadId, posts, wrong) }
            }
            if (posts.isNotEmpty()) launchStore("fill the tab from the page") {
                val wrong = ftutterTitlesOfReplies(setOfNotNull(ref.title, openedEntry?.title), posts)
                ftutterTabSeedFromPage(ref.title, posts, wrong)?.let { page ->
                    onThreadPageRead(ftutterCanonicalThreadUrl(ftutterThreadUrl(board, ref.threadId)), page)
                }
            }
        },
        onLivePageConfirmed = {
            launchStore("mark the thread alive") {
                val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
                stateStore.updateHistory { ftutterHistoryMarkAlive(it, board.id, ref.threadId, now) }
            }
            // 閲覧スレの外部アーカイブ通知（他の3モードと同じ共有キー・既定OFF）。
            launchStore("note the viewed thread") {
                com.valoser.futacha.shared.ui.futaber.futaberNoteViewedThread(store, board, ref.threadId, onArchiveReportEnqueued)
            }
        },
        onSavePosition = { index, offset, postId, total ->
            launchLastingStore("save reading position") {
                stateStore.updateHistoryScrollPositionImmediately(
                    com.valoser.futacha.shared.state.AppStateHistoryScrollUpdateRequest(
                        threadId = ref.threadId,
                        index = index,
                        offset = offset,
                        postId = postId,
                        boardId = board.id,
                        title = entry?.title ?: ref.title,
                        titleImageUrl = entry?.titleImageUrl ?: ref.thumbnailUrl,
                        boardName = board.name,
                        boardUrl = ftutterThreadUrl(board, ref.threadId),
                        replyCount = total
                    )
                )
            }
        },
        onOpenThreadUrl = onOpenThreadUrl,
        onOpenSettings = onOpenSettings,
        onBack = onBack,
        onNotice = onNotice,
        onOpenDrawer = onOpenDrawer,
        onFallen = onFallen,
        tabOnTop = tabOnTop,
        tabStrip = tabStrip,
        ngRules = ngRules,
        boards = boards,
        onSaveNgRules = onSaveNgRules,
        manualMarks = remember(manualMarks, threadUrl) {
            val markUrl = com.valoser.futacha.shared.classic.manualMarkThreadUrl(threadUrl)
            manualMarks.filter { it.threadUrl == markUrl }.map { it.postNo }.toSet()
        },
        onToggleMark = { postId, marked ->
            val markStore = store
            // The person asked for it: written to its end even when the screen goes meanwhile (it was dropped).
            if (markStore != null) launchLastingStore("toggle a mark") {
                com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
                    com.valoser.futacha.shared.classic.manualPostMarksDroppedNotice(
                        com.valoser.futacha.shared.classic.setManualPostMark(markStore, threadUrl, postId, marked)
                    )?.let(onNotice)
                }.onFailure { failure ->
                    com.valoser.futacha.shared.util.Logger.e("Ftutter", "Failed to toggle a mark", failure)
                    onNotice(com.valoser.futacha.shared.state.SETTING_NOT_SAVED_NOTICE)
                }
            }
        },
        deleteKey = deleteKey,
        onReply = onReply,
        refreshSignal = refreshSignal,
        gesture = gesture,
        onAppGesture = onAppGesture,
        onAppMenuGesture = onAppMenuGesture,
        onSwipeTab = onSwipeTab,
        onEditToolbar = onEditToolbar,
        mediaTools = mediaTools,
        onSearchImage = { searchStart = null; searchUrl = it },
        onSearchImageWith = { url, engine ->
            searchStart = when (engine) { FtutterViewerSearchEngine.ASCII2D -> com.valoser.futacha.shared.ui.toshiaki.ToshiakiImageSearchTarget.ASCII2D_URL }
            searchUrl = url
        },
        onSaveThread = { savePage = it },
        onSoudaneSent = onSoudaneSent,
        extensions = extensions,
        commonNgWords = if (FtutterExtension.COMMON_NG in extensions) commonNgWords else emptyList(),
        commonNgHeaders = if (FtutterExtension.COMMON_NG in extensions) commonNgHeaders else emptyList(),
        phashRules = phashRules,
        phashThreshold = phashThreshold,
        compatStore = mediaServices?.store,
        onRegisterImageNg = { url, postId -> imageNgTarget = url to postId },
        onSaveMht = { mhtPage = it; mhtFull = null },
        historyStateStore = stateStore,
        reportedPostNgRules = reportedPostNgRules,
        aiStateStore = if (FtutterExtension.AI in extensions) stateStore else null,
        threadActions = threadActions
    )
    }
}
