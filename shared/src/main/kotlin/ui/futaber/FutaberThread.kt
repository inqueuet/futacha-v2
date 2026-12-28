package com.valoser.futacha.shared.ui.futaber

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.valoser.futacha.shared.util.launchAlwaysCleaning
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.VerticalAlignBottom
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.em
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.LocalPlatformContext
import com.valoser.futacha.shared.audio.createTextSpeaker
import com.valoser.futacha.shared.classic.ClassicImagePhash
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.PictureNgInput
import com.valoser.futacha.shared.classic.WithheldFromAi
import com.valoser.futacha.shared.classic.appliesToThreadImage
import com.valoser.futacha.shared.classic.toCompatThreadSnapshot
import com.valoser.futacha.shared.ui.toshiaki.judgeCompatPictures
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.ui.SameInstance
import com.valoser.futacha.shared.ui.board.FutachaSharedFeatures
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.ui.board.thread.PosterIdLabel
import com.valoser.futacha.shared.ui.board.thread.ThreadTreeNode
import com.valoser.futacha.shared.ui.board.thread.buildThreadTreeNodes
import com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtLibrary
import com.valoser.futacha.shared.ui.board.thread.DEFAULT_DEL_REASON_CODE
import com.valoser.futacha.shared.ui.board.thread.buildThreadActionFailureMessage
import com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult
import com.valoser.futacha.shared.ui.board.thread.requireWritableThreadBoard
import com.valoser.futacha.shared.ui.board.thread.performThreadAction
import com.valoser.futacha.shared.ui.board.thread.buildPosterIdLabels
import com.valoser.futacha.shared.parser.messageHtmlToLines
import com.valoser.futacha.shared.ui.board.aimogeSpoilerAt
import com.valoser.futacha.shared.ui.board.toggleAimogeSpoiler
import com.valoser.futacha.shared.ui.board.withAimogeDecorations
import com.valoser.futacha.shared.ui.board.aimogeHiddenTextSemantics
import com.valoser.futacha.shared.ui.board.BodyLink
import com.valoser.futacha.shared.ui.board.BodyLinkTouches
import com.valoser.futacha.shared.ui.board.rememberBodyLinks
import com.valoser.futacha.shared.ui.board.rememberBodyLongPress
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.ui.util.ThreadDrawerBackGestureHandler
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.classic.futaber.futaberCompatBoardKey
import com.valoser.futacha.shared.classic.futaber.futaberCanonicalBoardUrl
import com.valoser.futacha.shared.classic.futaber.futaberCompatTabKey
import com.valoser.futacha.shared.classic.futaber.futaberCompatThreadUrl
import com.valoser.futacha.shared.classic.futaber.futaberHistoryThreadUrl
import com.valoser.futacha.shared.util.StateRef

/** What the thread screen currently holds. The page survives a failed refresh. */
internal data class FutaberThreadLoad(
    val page: ThreadPage? = null,
    val isLoading: Boolean = true,
    val errorMessage: String? = null
)

@OptIn(FlowPreview::class, ExperimentalFoundationApi::class)
@Composable
internal fun FutaberThreadScreen(
    board: BoardSummary,
    ref: FutaberThreadRef,
    repository: BoardRepository,
    isTabbed: Boolean,
    onToggleTab: () -> Unit,
    isFavorite: Boolean = false,
    /** Adds or removes the favourite; the given action runs once the change is stored. */
    onToggleFavorite: (afterSaved: () -> Unit) -> Unit = {},
    onOpenManage: () -> Unit,
    onOpenPost: (quote: String) -> Unit,
    refreshSignal: Int,
    quoteMode: Boolean,
    onQuoteLine: (line: String) -> Unit,
    onOpenDrawer: () -> Unit,
    drawerGestureEnabled: Boolean,
    onPageLoaded: (List<Post>) -> Unit,
    /** Called when the page just loaded is the live thread (not an archived copy), so its history row can be marked alive. */
    onLivePageConfirmed: () -> Unit = {},
    /** The thread was confirmed gone (404/410) while shown (L108). */
    onConfirmedGone: () -> Unit = {},
    onScrollSettled: (index: Int, offset: Int, postId: String?, total: Int) -> Unit,
    ngWords: List<String>,
    ngHeaders: List<String>,
    ngRules: List<ClassicNgRule>,
    onChangeNgWords: ((List<String>) -> List<String>) -> Unit,
    onChangeNgHeaders: ((List<String>) -> List<String>) -> Unit,
    onBack: () -> Unit,
    mediaServices: FutaberMediaServices? = null,
    /** Set while a saved copy is shown: the thread may be older than the live one, and the visit is not recorded. */
    offlineNotice: String? = null,
    /** The delete key of the write settings, used by "レス削除". */
    deleteKey: String = "",
    /** The numbers of the posts this person wrote in this thread ("レスを抽出" → 自分の書き込み). */
    selfPostIds: Set<String> = emptySet(),
    /**
     * The auto-saved copy of this thread, shown (with a notice) when the live page cannot be read and no page is on
     * screen; null when there is none to fall back to.
     */
    loadOfflineCopy: (suspend () -> ThreadPage?)? = null,
    /** Keeps a page read from the board as the device's copy of the thread. */
    onKeepCopy: ((ThreadPage) -> Unit)? = null,
    /** True while something covers the thread (the writing screen, the settings): the auto-scroll, the volume keys and the read-aloud wait. */
    paused: Boolean = false,
    /** Something drawn over the thread by the host (the board drawer, the manage panel); the volume keys then do nothing. */
    volumeKeysCovered: Boolean = false,
    /** The shared features the borrowed dialogs read, made once by the mode (null: made here, as before). */
    features: FutachaSharedFeatures? = null,
    /** The volume keys' "タブのスレッドを切り替え": opens the next ([forward]) or previous tab's thread. */
    onVolumeKeyThread: ((forward: Boolean) -> Unit)? = null,
    /** F-B3 E16: writes one preference (the tree view's switch from the operation menu). */
    onWritePreference: ((key: String, value: String) -> Unit)? = null,
    tabStrip: @Composable () -> Unit = {},
    /** B7a: the operation menu's "過去スレ検索" (the extension "過去スレ検索・ブラウザ"); null leaves it out. */
    onOpenCacheSearch: (() -> Unit)? = null,
    /** False on a board that is not an official one: "過去スレ検索" is shown disabled. */
    cacheSearchEnabled: Boolean = true,
    /** B7b: the operation menu's "NGの詳細管理" (the extension "NGの詳細管理"); null leaves it out. */
    ngDetail: FutaberNgDetailEntry? = null,
    /** B8: the shared AI switches (summary, hiding) are read from it; null runs no AI. */
    stateStore: com.valoser.futacha.shared.state.AppStateStore? = null,
    /** B8: the AI command forwarded to this thread (FutaberAiHost.kt); null receives none. */
    ai: FutaberAiThreadLink? = null,
    /** B9: auto-saves the live page as ふたちゃ does (the extension "閲覧中のスレッドを自動保存"); null saves nothing. */
    autoSave: FutaberAutoSaveLink? = null,
    initialKnownPostCount: Int? = null,
    initialKnownLastPostId: String? = null,
    /** L-B6 (M16): the menu's 「NG編集」 opens the full-screen NG settings; null opens the NG dialog as before. */
    onOpenNgSettings: (() -> Unit)? = null,
    /** L-B7 (S22・F03): the page the catalog loaded before opening, and whether a tab opened it; null fetches as before. */
    handoff: FutaberThreadHandoff? = null
) {
    val compositionLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val colors = LocalFutaberColors.current
    val threadLoad = remember(board.id, ref.threadId) { FutaberThreadLoadState() }
    var load by threadLoad.loadState
    var liveConfirmed by threadLoad.liveConfirmedState
    var confirmedGone by threadLoad.confirmedGoneState
    var refreshTick by threadLoad.refreshTickState
    // Set by the automatic re-reads (auto-scroll) so the あいもげ repository can hold them back; Futaba ignores it.
    val nextReloadAutomatic = remember(board.id, ref.threadId) { booleanArrayOf(false) }
    // One list state per thread: switching threads (tabs, history) must not carry the previous thread's scroll position over.
    val listState = key(board.id, ref.threadId) { rememberLazyListState() }
    // The picture list keeps its place while this thread is open (closing and reopening it no longer goes to the top).
    val galleryState = key(board.id, ref.threadId) { androidx.compose.foundation.lazy.grid.rememberLazyGridState() }
    val scope = rememberCoroutineScope()
    // On iOS the left edge of this screen opens the board list (the swipes below), so the system back swipe stays off there.
    BackHandler(onBack = onBack)
    val threadMenus = remember(board.id, ref.threadId) { FutaberThreadMenuState() }
    var filter by threadMenus.filterState
    var extractOpen by threadMenus.extractOpenState
    // The menu of a long-pressed picture ("画像検索" / "画像NGに登録"), apart from the menu of the post.
    var imagePost by threadMenus.imagePostState
    val threadView = remember(board.id, ref.threadId) { FutaberThreadViewState() }
    var autoScrolling by threadView.autoScrollingState
    // "URL・アーカイブ" (an extension): the external archives' sheet.
    var archiveOpen by threadMenus.archiveOpenState

    // The page that was on screen before the last reload changed it ("更新前に戻す"); null when nothing changed.
    val shareText = com.valoser.futacha.shared.ui.toshiaki.rememberCompatShareLauncher()
    val openInBrowser = com.valoser.futacha.shared.ui.rememberUrlLauncher()
    // L-B12 (C05): the person's URL schemes (the browser's, and the action's).
    val urlSchemeOpener = rememberFutaberUrlSchemeOpener(LocalFutaberDisplaySettings.current.urlSchemes)
    // Set while a dead thread is shown from an archive: the thread fell off the board (404/410) and an archive had it.
    var archiveNotice by threadLoad.archiveNoticeState
    // Set while the auto-saved copy is shown because the live page could not be read (no connection, a timeout).
    var offlineCopyNotice by threadLoad.offlineCopyNoticeState
    val archiveSearchJson = remember { kotlinx.serialization.json.Json { ignoreUnknownKeys = true } }
    val archiveHttpClient = mediaServices?.httpClient
    val autoSaver = rememberFutaberThreadAutoSaver(board.id, ref.threadId)
    // S22: the page loaded before opening stands for the first fetch only; F03: 「新着 N」 after a refresh / a tab's opening.
    val prefetched = remember(board.id, ref.threadId) { arrayOf(handoff?.content) }
    val newCount = remember(board.id, ref.threadId) { FutaberNewCountNotice(ref.seenCount.takeIf { handoff?.fromTab == true }) }
    val pageListeners by rememberUpdatedState(
        FutaberPageListeners(onPageLoaded, onLivePageConfirmed, onConfirmedGone, loadOfflineCopy, offlineNotice, onKeepCopy)
    )
    val pages = remember(threadLoad, board, repository, archiveHttpClient) {
        FutaberThreadPages(threadLoad, board, ref, repository, archiveHttpClient, archiveSearchJson, autoSaver, newCount) { pageListeners }
    }
    val latestPages by rememberUpdatedState(pages)
    LaunchedEffect(board.id, board.url, ref.threadId, refreshTick, refreshSignal) {
        val handed = prefetched[0].also { prefetched[0] = null }
        val automatic = nextReloadAutomatic[0].also { nextReloadAutomatic[0] = false }
        latestPages.refresh(handed, automatic)
    }
    FutaberThreadAutoSaveEffect(
        autoSave, autoSaver, board, ref, load.page,
        showingCopy = offlineNotice != null || archiveNotice != null || offlineCopyNotice != null
    )
    val posts = load.page?.posts.orEmpty()
    val mediaPostCount = remember(posts) { futaberMediaPostCount(posts) }
    // The title row: the first post's first line once the page is read (as futaber), the opened title before (L-B1).
    val titleRow = remember(ref.title, posts.firstOrNull()) { futaberThreadTitle(ref.title, posts.firstOrNull()) }
    val idLabels = remember(posts) { buildPosterIdLabels(posts) }
    val ipCounts = remember(posts) { futaberIpCountLabels(posts) }
    val replyIndex = remember(posts) { futaberReplyIndex(posts) }
    var menuOpen by threadMenus.menuOpenState
    var pendingScrollOrdinal by threadView.pendingScrollOrdinalState
    val speechRuntime = com.valoser.futacha.shared.audio.LocalSpeechRuntime.current
    val platformContext = LocalPlatformContext.current
    val liveSpeechSettings = rememberUpdatedState(com.valoser.futacha.shared.audio.speechSettingsFromPreferences(
        (mediaServices?.store?.preferences ?: kotlinx.coroutines.flow.flowOf(emptyMap<String, String>())).collectAsStateWithLifecycle(emptyMap()).value))
    // C24: the quoted lines are read at this pitch (null while the engine is not the system voice, which alone has a pitch).
    val liveQuotePitch = rememberUpdatedState(LocalFutaberDisplaySettings.current.quotePitchTenths / 10f)
    val reader = remember(board.id, ref.threadId) {
        FutaberReadAloud(scope, { createTextSpeaker(platformContext, speechRuntime).asFutaberEngine(quotePitch = { liveQuotePitch.value }) { liveSpeechSettings.value } })
    }
    // Leaving the screen, or locking the app, stops the voice and releases the speaker.
    DisposableEffect(reader) { onDispose { reader.dispose() } }
    FutaberReadAloudAppLockEffect(reader)
    var markTarget by threadMenus.markTargetState
    var actionPost by threadMenus.actionPostState
    // L-B5: the copy panel, the report's sheet, the IP's sheet and the direct picture searches (FutaberThreadSheets.kt).
    val sheets = remember(board.id, ref.threadId) { FutaberThreadSheetState() }
    // The poster's ID (else the name) of the post whose "NG登録" opened the NG dialog, ready to add.
    val longPressHaptic = rememberFutaberLongPressHaptic()
    var remoteNotice by threadMenus.remoteNoticeState
    var remoteBusyHere by threadMenus.remoteBusyHereState
    // Sends the action through the shared repository calls ふたちゃ uses; the result is shown as a notice. It runs in the
    // app's scope and tells its result as the app's notice when this thread has been left meanwhile (re-audit L3: leaving
    // cancelled it, and after moving to another thread the result never showed).
    val appTasks = LocalFutaberAppTasks.current
    val currentThreadKey by rememberUpdatedState(board.id to ref.threadId)
    var threadScreenShown by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { threadScreenShown = false } }
    // A result goes to the state of the thread shown now when it is the one that sent it (L109: it was written to the
    // state captured when sending, which is replaced when the thread changes, so after A→B→A it never showed and A was
    // not reloaded), else to the app's notice.
    val deliverHere by rememberUpdatedState { message: String, reload: Boolean ->
        remoteNotice = message
        if (reload) refreshTick += 1
    }
    fun deliverThreadResult(sentFrom: Pair<String, String>, message: String, reload: Boolean = false) {
        if (threadScreenShown && currentThreadKey == sentFrom) deliverHere(message, reload) else appTasks?.notify(message)
    }
    // Read when pressed, so a second press before the next frame is refused too.
    fun isRemoteBusy(thread: Pair<String, String>): Boolean = appTasks?.let { thread in it.busyThreads } ?: remoteBusyHere
    fun setRemoteBusy(thread: Pair<String, String>, busy: Boolean) {
        if (appTasks != null) { if (busy) appTasks.busyThreads[thread] = true else appTasks.busyThreads.remove(thread) }
        else remoteBusyHere = busy
    }
    val runRemoteAction: (FutaberRemoteAction, Post, Boolean) -> Unit = { action, target, imageOnly ->
        val sentFrom = board.id to ref.threadId
        if (!isRemoteBusy(sentFrom)) {
            setRemoteBusy(sentFrom, true)
            remoteNotice = "処理中です…"
            // The thread's busy mark goes however the work ends (it was cleared only at the end, which a failure or a
            // cancel skipped, and the thread's actions stayed refused).
            (appTasks?.scope ?: compositionLastingWork).asScope.launchAlwaysCleaning(cleanUp = { setRemoteBusy(sentFrom, false) }) {
                var reportResult: String? = null
                val result = performThreadAction {
                    requireWritableThreadBoard(board.url)
                    if (action == FutaberRemoteAction.Report) {
                        reportResult = com.valoser.futacha.shared.ui.board.sendReportAndOptionalNg(
                            alsoNg = imageOnly,
                            send = { repository.requestDeletion(board.url, ref.threadId, target.id, DEFAULT_DEL_REASON_CODE) },
                            registerNg = {
                                val store = mediaServices?.store ?: features?.store ?: error("設定の保存先を利用できません")
                                com.valoser.futacha.shared.ui.board.registerReportedThreadPostNg(store, board, ref.threadId, target.id)
                            }
                        )
                    }
                    when (action) {
                        FutaberRemoteAction.Saidane -> repository.voteSaidane(board.url, ref.threadId, target.id)
                        FutaberRemoteAction.DeleteOwn -> repository.deleteByUser(
                            board = board.url, threadId = ref.threadId, postId = target.id,
                            password = deleteKey, imageOnly = imageOnly
                        )
                        FutaberRemoteAction.Report -> Unit
                    }
                }
                val message = when (result) {
                    is ThreadActionRunResult.Success -> reportResult ?: futaberRemoteSuccessMessage(action, imageOnly)
                    is ThreadActionRunResult.Failure -> buildThreadActionFailureMessage(futaberRemoteFailurePrefix(action, imageOnly), result.error)
                }
                deliverThreadResult(sentFrom, message,
                    reload = result is ThreadActionRunResult.Success && action != FutaberRemoteAction.Report)
            }
        }
    }
    BackHandler(enabled = actionPost != null) { actionPost = null }
    BackHandler(enabled = extractOpen) { extractOpen = false }
    BackHandler(enabled = imagePost != null) { imagePost = null }
    // The auto-scroll (an extension): the same loop ふたちゃ and としあき(仮) run, with the amount and the
    // interval they share. It waits while the app is in the background and while a finger drags the list,
    // reloads at the bottom, and stops when the thread is gone.
    // Behind the writing screen or the settings the thread neither scrolls by itself nor reads aloud.
    LaunchedEffect(paused) { if (paused) reader.stop() }
    FutaberAutoScrollEffect(
        active = autoScrolling && !paused,
        pixel = LocalFutaberDisplaySettings.current.autoScrollPixel,
        intervalMillis = LocalFutaberDisplaySettings.current.autoScrollSpeedMillis.toLong(),
        isDead = archiveNotice != null,
        listState = listState,
        onReload = { nextReloadAutomatic[0] = true; refreshTick += 1 },
        onStop = { autoScrolling = false }
    )
    var ngDisabled by threadMenus.ngDisabledState
    var mediaOpen by threadMenus.mediaOpenState
    // The picture "ビューアで表示" (the image menu extension) opens the viewer on; null opens the picture list.
    var saveOpen by threadMenus.saveOpenState
    // M15: the MHT format chosen in the alert over the menu (false: thumbnails only, true: the pictures too); null = none.
    // M14: the alert asking whether the favourite keeps the thread's pictures.
    // M19: the address the player window opens with while it is up (null = closed).
    val mhtLibrary = remember(mediaServices) {
        mediaServices?.fileSystem?.let { FutaberMhtLibrary(it, mediaServices.httpClient) }
    }
    val display = LocalFutaberDisplaySettings.current
    val privacyMode = com.valoser.futacha.shared.ui.privacy.LocalPrivacyMode.current
    // The device image / video editors of the media features (null while switched off in the settings: no menu entry then).
    val launchImageEditor = com.valoser.futacha.shared.ui.media.LocalLaunchDeviceImageEditor.current
    val launchVideoEditor = com.valoser.futacha.shared.ui.media.LocalLaunchDeviceVideoEditor.current
    // M10's 「画像を小さくする」 for this thread; the settings give the usual size itself (C21: the ratio, L-B9).
    // NG is matched on the thread's own keys, so rules made in other modes hide the same posts.
    // Pictures that look like a registered NG image (the perceptual-hash rules shared with the other modes) are found
    // by hashing the thread's pictures; the posts are hidden as the hashes arrive.
    val tabKeyForNg = futaberCompatTabKey(board, ref.threadId)
    val boardKeyForNg = futaberCompatBoardKey(board)
    val phashRules = remember(ngRules, tabKeyForNg, boardKeyForNg) {
        ngRules.filter { it.kind == ClassicNgKind.THREAD_IMAGE_PHASH && it.appliesToThreadImage(boardKeyForNg, tabKeyForNg) }
    }
    val sharedPreferencesFlow = mediaServices?.store?.preferences
    val sharedPreferencesState = remember(sharedPreferencesFlow) { sharedPreferencesFlow ?: kotlinx.coroutines.flow.flowOf(emptyMap<String, String>()) }
        .collectAsStateWithLifecycle(emptyMap<String, String>())
    val sharedPreferences by sharedPreferencesState
    val markedPostNos = remember(sharedPreferences[com.valoser.futacha.shared.classic.MANUAL_POST_MARKS_KEY], board, ref.threadId) {
        com.valoser.futacha.shared.classic.decodeManualPostMarks(sharedPreferences[com.valoser.futacha.shared.classic.MANUAL_POST_MARKS_KEY])
            .filter { it.threadUrl == com.valoser.futacha.shared.classic.manualMarkThreadUrl(futaberHistoryThreadUrl(board, ref.threadId)) }.mapTo(mutableSetOf()) { it.postNo }
    }
    // The shared features the borrowed screens (image search, image NG, page save) read; one instance per services/repository.
    val sharedFeatures = features ?: remember(mediaServices, repository) {
        mediaServices?.let {
            FutachaSharedFeatures(
                store = it.store,
                preferencesState = sharedPreferencesState,
                httpClient = it.httpClient,
                repository = repository,
                fileSystem = it.fileSystem,
                cookieRepository = it.cookieRepository,
                appVersion = "",
                openSettings = {}
            )
        }
    }
    // Saving / sharing a post's picture from its long-press menu (the image menu extension), the way the viewer does it.
    val imageSaver = rememberFutaberThreadImageSaver(
        display.extImageMenu, mediaServices, sharedPreferences, boardKeyForNg, ref.threadId,
        onHandedOver = { if (remoteNotice == futaberMediaSaveStartedNotice(sharing = true)) remoteNotice = null }
    ) { remoteNotice = it }
    val phashThreshold = sharedPreferences[futaberImageNgThresholdKey]?.toIntOrNull() ?: ClassicImagePhash.DEFAULT_THRESHOLD
    val pictureNg = threadView.pictureNg
    val phashHidden = pictureNg.hidden
    val judgePictures by rememberUpdatedState {
        pictureNg.judge(scope, load.page.takeIf { mediaServices != null }, phashRules, phashThreshold) { page, onUpdate ->
            // Building the snapshot walks every post, so it is not done on the main thread.
            val snapshotPosts = withContext(AppDispatchers.parsing) { page.toCompatThreadSnapshot(tabKeyForNg, 0).posts }
            judgeCompatPictures(
                mediaServices?.httpClient, mediaServices?.store, snapshotPosts, phashRules, phashThreshold, madeFrom = page.posts, onUpdate = onUpdate
            )
        }
    }
    LaunchedEffect(load.page, phashRules, phashThreshold, mediaServices) { val _ = judgePictures() }
    // The word / header / rule part is worked out apart from the picture hashes, which arrive one batch after another:
    // a new batch of hashes must not match every post against every NG word again. It is also worked out off the main
    // thread (a long NG list over a long thread takes seconds): what the last result hid stays hidden meanwhile, the
    // posts it did not know wait, and with no earlier result the list waits for the first one (a small job is done at once).
    val sharedNgRaw = sharedPreferences[com.valoser.futacha.shared.classic.ftutter.FtutterKeys.NG_LIST]
    val sharedNgOn = com.valoser.futacha.shared.ui.toshiaki.toshiakiCommonNgApplyEnabled(sharedPreferences)
    val sharedNgMatcher = remember(sharedNgRaw, sharedNgOn, board) {
        futaberSharedNgMatcher(sharedNgRaw, sharedNgOn, futaberCanonicalBoardUrl(board))
    }
    val ngPrepared = remember(ngWords, ngHeaders, ngRules, tabKeyForNg, boardKeyForNg, sharedNgMatcher) {
        futaberNgPrepare(ngWords, ngHeaders, ngRules, tabKeyForNg, boardKeyForNg, sharedNgMatcher)
    }
    var ngSnapshot by threadView.ngSnapshotState
    // The list itself, as the check below: an equal list of a refresh is another one, and must be looked at to be ready.
    val postsKey = SameInstance(posts)
    val ngQuick = remember(postsKey, ngPrepared) { futaberNgQuick(ngSnapshot, posts, ngPrepared) }
    LaunchedEffect(postsKey, ngPrepared) {
        val hiddenNow = if (ngQuick.complete) ngQuick.hidden else {
            val context = currentCoroutineContext()
            val previous = ngSnapshot
            withContext(AppDispatchers.parsing) {
                futaberNgResolve(previous, posts, ngPrepared) { context.ensureActive() }
            }
        }
        ngSnapshot = FutaberNgSnapshot(posts, ngPrepared, hiddenNow)
    }
    val ngCurrent = ngSnapshot?.takeIf { it.posts === posts && it.prepared === ngPrepared }
    val ngBaseHidden = ngCurrent?.hidden ?: ngQuick.hidden
    val ngWaiting = ngCurrent == null && ngQuick.hold && !ngDisabled
    // B8 (FutaberThreadAi.kt): the posts the AI hides join the NG ones.
    val threadAi = rememberFutaberThreadAiHolder(board.id, ref.threadId)
    val hidden = remember(ngBaseHidden, phashHidden, threadAi.hidden, display.extNgChain, replyIndex) {
        // F-B3 E12: with the chain on, whoever replies to a hidden post is hidden too.
        futaberHiddenPosts(ngBaseHidden, phashHidden, threadAi.hidden, display.extNgChain) { replyIndex }
    }
    val activeHidden = if (ngDisabled) emptySet() else hidden
    val visibleReplyIndex = remember(replyIndex, activeHidden) {
        if (activeHidden.isEmpty()) replyIndex else replyIndex.mapValues { (_, replies) ->
            replies.filterNot { it.id in activeHidden }
        }
    }
    com.valoser.futacha.shared.ui.board.thread.ThreadStatusObservationEffect(
        stateStore, board.id, board.url, ref.threadId, load.page, liveConfirmed && offlineNotice == null,
        gone = confirmedGone && offlineNotice == null
    )
    com.valoser.futacha.shared.ui.board.thread.ThreadOpeningSummaryEffect(
        tabKeyForNg, initialKnownPostCount, posts, selfPostIds, activeHidden,
        enabled = display.extOpenSummary,
        live = liveConfirmed && !load.isLoading && !ngWaiting && offlineNotice == null && archiveNotice == null && offlineCopyNotice == null,
        truncated = load.page?.let { it.isTruncated || !it.quoteReferencesComplete } == true,
        onNotice = { remoteNotice = it }, baselineLastPostId = initialKnownLastPostId
    )
    com.valoser.futacha.shared.ui.board.thread.ThreadViewedObservationEffect(
        stateStore, board.id, ref.threadId, load.page,
        live = liveConfirmed && !paused && !load.isLoading && offlineNotice == null && archiveNotice == null && offlineCopyNotice == null
    )
    // The tree view (an extension, off by default): replies listed under the post they quote.
    val treeNodes by produceState(emptyList<ThreadTreeNode>(), posts, display.extTree) {
        value = if (display.extTree) buildThreadTreeNodes(posts) else emptyList()
    }
    // The search word takes effect a moment after the last key, so a fast typist does not search after every letter.
    val appliedQuery = rememberFutaberDebouncedQuery(filter.query)
    val appliedFilter = remember(filter, appliedQuery) { if (filter.query == appliedQuery) filter else filter.copy(query = appliedQuery) }
    // The found post the "▲ n/N ▼" of the search chip is on (an extension); a new search starts before the first one.
    var searchHit by remember(board.id, ref.threadId, appliedQuery) { mutableIntStateOf(-1) }
    // Each post's text for the search, worked out once off the main thread (when the search menu opens, or a search or
    // the "URLを含むレス" extract is on) and kept while the thread only grows.
    val wantPostTexts = menuOpen || filter.query.isNotBlank() || filter.extract == FutaberExtract.Url
    val postTexts by produceState<FutaberPostTexts?>(null, postsKey, wantPostTexts) {
        if (!wantPostTexts || posts.isEmpty()) return@produceState
        val previous = value
        if (previous != null && previous.posts === posts) return@produceState
        val context = currentCoroutineContext()
        value = withContext(AppDispatchers.parsing) { futaberBuildPostTexts(previous, posts) { context.ensureActive() } }
    }
    val hideDeletedRows = sharedPreferences["compat.thread.threadAdminDeleteShow"] == "HIDE"
    // F-B3 E10: the popular posts are worked out only while that extract is on.
    val popularIds = remember(posts, appliedFilter.extract, display.manyRepliesThreshold, display.saidaneThreshold) {
        if (appliedFilter.extract == FutaberExtract.Popular) futaberPopularIds(posts, display.manyRepliesThreshold, display.saidaneThreshold) else emptySet()
    }
    val rows = remember(posts, appliedFilter, replyIndex, activeHidden, hidden, display.manyRepliesThreshold, display.saidaneThreshold, popularIds, selfPostIds, display.extTree, treeNodes, postTexts, ngWaiting, hideDeletedRows) {
        if (ngWaiting) emptyList() else {
            // "NGで隠したレス" lists what NG hides even while NG is switched off for the thread.
            val listed = futaberVisibleRows(
                posts, appliedFilter, replyIndex, activeHidden, display.manyRepliesThreshold, selfPostIds, postTexts, ngHidden = hidden,
                saidaneThreshold = display.saidaneThreshold, popular = popularIds
            )
            val visible = if (hideDeletedRows) listed.filterNot { it.post.isDeleted || it.post.isIsolated } else listed
            if (display.extTree) futaberApplyTree(visible, treeNodes) else visible
        }
    }
    val latestRows by rememberUpdatedState(rows)
    // What the reading aloud may say: asked post by post, right before each is spoken.
    val hidingNow by rememberUpdatedState {
        FutaberHidingNow(ngDisabled, ngPrepared, pictureNg.verdicts, phashRules.takeIf { mediaServices != null }.orEmpty(), phashThreshold,
            threadAi.hidden, display.extNgChain, hideDeletedRows)
    }
    val shownPosts = remember(threadLoad) { FutaberShownPosts(page = { threadLoad.load.page }, hiding = { hidingNow() }) }
    val shownNow: suspend (String) -> Post? = shownPosts::shownNow
    val loadNewPosts: suspend () -> List<Post>? = {
        latestPages.postsForReading()?.also { if (!ngDisabled) futaberAwaitJudged { judgePictures() } }
    }
    // Play from the media session with nothing paused starts as 読み上げを開始 does (from the first visible post).
    FutaberReadAloudMediaControlEffect(reader, ref.title, board.name, com.valoser.futacha.shared.audio.readAloudThreadUrl(board.url, ref.threadId)) {
        if (!reader.isReading && latestRows.isNotEmpty()) {
            futaberStartReadAloudFollowing(reader, latestRows, listState.firstVisibleItemIndex, { latestRows }, shownNow) {
                listState.animateScrollToItem(it)
            }
        }
    }
    // What the summary may read: the posts NG, look-alike pictures and the switch for deleted rows leave. Not the AI's own
    // hiding: it changes with every batch, and each change would make the summary again.
    val hiddenByRules = remember(postsKey, ngBaseHidden, ngCurrent, ngQuick, ngDisabled, phashHidden, display.extNgChain, replyIndex, hideDeletedRows) {
        if (!ngDisabled && ngCurrent == null && !ngQuick.complete) null else {
            val chained = if (ngDisabled) emptySet() else futaberHiddenPosts(ngBaseHidden, phashHidden, emptySet(), display.extNgChain) { replyIndex }
            if (hideDeletedRows) chained + posts.filter { it.isDeleted || it.isIsolated }.map { it.id } else chained
        }
    }
    val outgoingPictures = PictureNgInput(posts, if (ngDisabled || mediaServices == null) emptyList() else phashRules, phashThreshold)
    val withheld = remember(hiddenByRules, pictureNg.verdicts, outgoingPictures, display.extNgChain) {
        WithheldFromAi.of(hiddenByRules, pictureNg.verdicts, outgoingPictures, display.extNgChain)
    }
    FutaberThreadAi(threadAi, stateStore, load.page, tabKeyForNg, ref.title, selfPostIds, listState, rows, withheld)
    // Back to where reading stopped, once per opened thread, after its first page arrives.
    var restored by threadView.restoredState
    val postsReady = posts.isNotEmpty() && !ngWaiting
    LaunchedEffect(postsReady, restored) {
        if (!postsReady || restored) return@LaunchedEffect
        // F-B3 E14: with "open at the top" on, only a tab switch brings the reading position back.
        if (!display.extOpenAtTop || ref.keepPosition) futaberRestoreRowPosition(posts, latestRows, ref)
            ?.let { com.valoser.futacha.shared.util.scrollUnlessHeld { listState.scrollToItem(it, ref.resumeOffset) } }
        restored = true
    }
    com.valoser.futacha.shared.ui.board.thread.ThreadSearchJumpEffect(
        threadUrl = { futaberCompatThreadUrl(board, ref.threadId) },
        rows = rows,
        ready = { !load.isLoading && !ngWaiting && (restored || rows.isEmpty()) },
        onUnavailable = { remoteNotice = com.valoser.futacha.shared.ui.board.thread.THREAD_SEARCH_JUMP_UNAVAILABLE },
        matchesPost = { request, row -> request.matchesPost(row.post) },
        onJump = { listState.requestScrollToItem(it) }
    )
    // The position is saved after scrolling settles, never while a restore is pending.
    val latestSettled by rememberUpdatedState(onScrollSettled)
    val latestPosts by rememberUpdatedState(posts)
    val latestNarrowed by rememberUpdatedState(filter.isActive)
    // The newest position the list reached and that is not saved yet. Leaving the screen writes it, so the last
    // half second of reading is not lost.
    val pendingSave = remember(board.id, ref.threadId) { FutaberPendingScrollSave() }
    LaunchedEffect(restored) {
        if (!restored) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .onEach { (index, offset) ->
                // A search or "many replies" list shows other rows than the thread, so nothing is saved then.
                // The saved number is the post's own number, which stays valid when NG hides posts.
                pendingSave.record(futaberScrollPositionToSave(latestRows, index, offset, latestPosts.size, latestNarrowed))
            }
            .debounce(500)
            .collect {
                pendingSave.take()?.let { latestSettled(it.ordinal, it.offset, it.postId, it.total) }
            }
    }
    // Taken now, not at dispose time: by then the callback and the state already belong to the next thread.
    DisposableEffect(board.id, ref.threadId) {
        val holder = pendingSave
        // The thread's own callback is meant: the newest one would save this thread's place as the next thread's.
        @Suppress("StaleCaptureInEffect")
        val save = onScrollSettled
        onDispose { holder.take()?.let { save(it.ordinal, it.offset, it.postId, it.total) } }
    }
    // Posts that arrived since the previous visit; the baseline is what the history said on opening.
    val firstNewOrdinal = remember(posts.size, ref.seenCount) { futaberFirstNewIndex(ref.seenCount, posts.size) }
    // Scrolling to a post number waits until any narrowing is cleared, then lands on the next listed row.
    // The rows follow appliedFilter, whose typed words come a little after filter's.
    LaunchedEffect(pendingScrollOrdinal, rows, filter, appliedFilter) {
        val target = pendingScrollOrdinal ?: return@LaunchedEffect
        if (filter.isActive || appliedFilter.isActive) return@LaunchedEffect
        futaberRowPositionAtOrAfter(rows, target)?.let { com.valoser.futacha.shared.util.scrollUnlessHeld { listState.animateScrollToItem(it) } }
        pendingScrollOrdinal = null
    }
    // A post chosen in マーク一覧, waiting the same way: read at once, the rows were still the narrowed ones, and the
    // place of the post among them was another post's in the whole thread, or none ("hidden by NG").
    var pendingMarkedPost by remember(board.id, ref.threadId) { mutableStateOf<String?>(null) }
    LaunchedEffect(pendingMarkedPost, rows, filter, appliedFilter) {
        val no = pendingMarkedPost ?: return@LaunchedEffect
        if (filter.isActive || appliedFilter.isActive) return@LaunchedEffect
        val at = futaberRowPositionOfPost(rows, no)
        if (at == null) remoteNotice = "NG設定で、このレスは非表示です"
        else com.valoser.futacha.shared.util.scrollUnlessHeld { listState.animateScrollToItem(at) }
        pendingMarkedPost = null
    }
    FutaberThreadAiCommands(
        link = ai, boardId = board.id, threadId = ref.threadId, ready = restored,
        // A load that ended with no post (and no error) fails the command at once instead of after 90 s (audit L20).
        failed = !load.isLoading && posts.isEmpty() && (load.errorMessage != null || load.page != null),
        listState = listState, reader = reader, rows = rows, shownNow = shownNow, query = appliedFilter.query, searchHit = searchHit,
        onSearchHit = { searchHit = it }, onSearch = { filter = filter.copy(query = it) }, onOpenMenu = { menuOpen = true },
        onOpenGallery = { (mediaServices != null && mediaPostCount > 0).also { if (it) mediaOpen = true } },
        onRefresh = { refreshTick += 1 },
        onOpenSave = { (mediaServices != null && offlineNotice == null && offlineCopyNotice == null && posts.isNotEmpty()).also { if (it) saveOpen = true } }
    )
    val clipboard = com.valoser.futacha.shared.ui.rememberPlainTextClipboard()
    // B7b (FutaberNgDetail.kt): the post detail operations' picker and the anchor of their bubbles.
    val postDetailOps = rememberFutaberPostDetailOps(board.id, ref.threadId)
    var quoteStack by threadMenus.quoteStackState
    // A refreshed thread can drop posts a bubble showed, so bubbles are closed with it.
    LaunchedEffect(refreshTick, refreshSignal) { quoteStack = emptyList() }
    BackHandler(enabled = quoteStack.isNotEmpty()) { quoteStack = quoteStack.dropLast(1) }
    // Something over the thread (a bubble, the menu, a sheet, 抽出, URL・アーカイブ): the edge gestures and volume keys
    // leave it alone, so back closes it first (L114: Android's left-edge back opened the board list under the menu).
    val threadOverlayOpen = quoteStack.isNotEmpty() || menuOpen || actionPost != null || extractOpen || imagePost != null || archiveOpen ||
        sheets.anyOpen
    FutaberVolumeKeyEffect(
        // Not while something covers the thread: the picture list / viewer, the menus, the drawer or the panel (audit L17:
        // the keys scrolled the hidden thread, and "タブのスレッドを切り替え" closed the viewer), nor under "URL・アーカイブ"
        // or a quote popup (re-audit L2; the tab sheet comes with volumeKeysCovered).
        enabled = LocalFutaberDisplaySettings.current.extVolumeKeys && !paused && !volumeKeysCovered &&
            !mediaOpen && !threadOverlayOpen,
        listState = listState,
        mode = LocalFutaberDisplaySettings.current.volumeKeyMode, onSwitchThread = onVolumeKeyThread
    )
    // A swipe in from the left edge opens the board list; while a bubble is open it must not.
    ThreadDrawerBackGestureHandler(enabled = drawerGestureEnabled && !threadOverlayOpen, onOpenDrawer = onOpenDrawer)
    val openQuote: (FutaberQuoteKind, List<Post>, FutaberAnchor) -> Unit = { kind, related, anchor ->
        val shown = related.filter { it.id !in activeHidden }
        if (shown.isNotEmpty()) quoteStack = quoteStack + FutaberQuoteLayer(kind, shown, anchor)
    }

    // Swipes on the posts, as in the original: from the left edge the board list (Android's gesture navigation keeps that
    // edge for its back gesture, which opens the board list above), further in back to the catalog, to the left the
    // writing screen. Not while something is open on top (a bubble, the menu, a sheet, the board list, the panel, the
    // writing screen and its quote mode): a swipe must not act on the thread behind those.
    // Tapping the upper / lower third of the list scrolls a page (the gestures settings; off by default). Quote mode's taps quote lines.
    val tapScroll = rememberFutaberTapScroll(listState, display.tapScroll && !quoteMode)
    val swipeModifier = rememberFutaberSwipeModifier(drawerGestureEnabled && !threadOverlayOpen && !quoteMode) { swipe ->
        when (swipe) {
            FutaberSwipe.EdgeRight -> onOpenDrawer()
            FutaberSwipe.Right -> onBack()
            FutaberSwipe.Left -> onOpenPost("")
        }
    }
    // V32: the thin bar at the right while the list scrolls; F22: the end of the thread.
    val scrollIndicator = rememberFutaberScrollIndicator(listState)
    // G21・F03: the refresh button and the pull at the end refresh by hand, and 「新着 N」 follows.
    val refreshByHand = { newCount.arm(load.page?.posts?.size); refreshTick += 1 }
    val endPull = rememberFutaberEndPull(listState, enabled = true, onRefresh = refreshByHand)
    val threadEnd = futaberThreadEndLabel(load.page)
    // Made once per page (audit A5: every redraw walked all the posts for it).
    val markPosts = remember(posts) { posts.map { it.id to it.messageHtml } }
    val markContext = mediaServices?.store?.let { store ->
        com.valoser.futacha.shared.ui.board.PostMarkContext(store, futaberHistoryThreadUrl(board, ref.threadId),
            markPosts, { no ->
                actionPost = null
                markTarget = null
                filter = FutaberViewFilter()
                pendingMarkedPost = no
            })
    }
    // The screen, and over it the sheets (M47: they cover the tab strip and the bottom bar too).
    Box(Modifier.fillMaxSize()) {
    FutaberThreadMainColumn(
        threadMenus = threadMenus,
        activeHidden = activeHidden,
        appliedFilter = appliedFilter,
        threadLoad = threadLoad,
        threadView = threadView,
        board = board,
        clipboard = clipboard,
        colors = colors,
        display = display,
        endPull = endPull,
        firstNewOrdinal = firstNewOrdinal,
        galleryState = galleryState,
        hidden = hidden,
        idLabels = idLabels,
        ipCounts = ipCounts,
        isTabbed = isTabbed,
        latestRowsRef = StateRef({ latestRows }),
        listState = listState,
        longPressHaptic = longPressHaptic,
        markedPostNos = markedPostNos,
        mediaPostCount = mediaPostCount,
        mediaServices = mediaServices,
        newCount = newCount,
        ngHeaders = ngHeaders,
        ngWords = ngWords,
        offlineNotice = offlineNotice,
        onBack = onBack,
        onChangeNgHeaders = onChangeNgHeaders,
        onChangeNgWords = onChangeNgWords,
        onOpenManage = onOpenManage,
        onQuoteLine = onQuoteLine,
        onToggleTab = onToggleTab,
        openInBrowser = openInBrowser,
        openQuote = openQuote,
        postDetailOps = postDetailOps,
        posts = posts,
        quoteMode = quoteMode,
        reader = reader,
        ref = ref,
        refreshByHand = refreshByHand,
        replyIndex = replyIndex,
        rows = rows,
        runRemoteAction = runRemoteAction,
        scope = scope,
        scrollIndicator = scrollIndicator,
        searchHitRef = StateRef({ searchHit }, { searchHit = it }),
        sharedFeatures = sharedFeatures,
        sheets = sheets,
        swipeModifier = swipeModifier,
        tabStrip = tabStrip,
        tapScroll = tapScroll,
        threadAi = threadAi,
        threadEnd = threadEnd,
        titleRow = titleRow,
        visibleReplyIndex = visibleReplyIndex,
        ngWaiting = ngWaiting,
    )
    // L-B4 (M47): the sheets over the whole screen, the tab strip and the bottom bar included. The picture menu is after
    // the bubbles (in the column), so the one opened from a bubble is on top of it (L145). In a scope of their own (the
    // lambda is its own method: the screen's composable stays under the JVM's method size).
    FutaberThreadOverlays(
        threadMenus = threadMenus,
        activeHidden = activeHidden,
        appTasks = appTasks,
        appliedQuery = appliedQuery,
        threadLoad = threadLoad,
        threadView = threadView,
        board = board,
        boardKeyForNg = boardKeyForNg,
        cacheSearchEnabled = cacheSearchEnabled,
        clipboard = clipboard,
        colors = colors,
        currentThreadKeyRef = StateRef({ currentThreadKey }),
        deleteKey = deleteKey,
        deliverThreadResultFn = { sentFrom, message, reload -> deliverThreadResult(sentFrom, message, reload) },
        display = display,
        firstNewOrdinal = firstNewOrdinal,
        hidden = hidden,
        imageSaver = imageSaver,
        isFavorite = isFavorite,
        isTabbed = isTabbed,
        latestRowsRef = StateRef({ latestRows }),
        launchImageEditor = launchImageEditor,
        launchVideoEditor = launchVideoEditor,
        listState = listState,
        loadNewPosts = loadNewPosts,
        shownNow = shownNow,
        markContext = markContext,
        mediaServices = mediaServices,
        mhtLibrary = mhtLibrary,
        ngDetail = ngDetail,
        ngHeaders = ngHeaders,
        ngWords = ngWords,
        offlineNotice = offlineNotice,
        onChangeNgHeaders = onChangeNgHeaders,
        onChangeNgWords = onChangeNgWords,
        onOpenCacheSearch = onOpenCacheSearch,
        onOpenNgSettings = onOpenNgSettings,
        onOpenPost = onOpenPost,
        onToggleFavorite = onToggleFavorite,
        onToggleTab = onToggleTab,
        onVolumeKeyThread = onVolumeKeyThread,
        onWritePreference = onWritePreference,
        openInBrowser = openInBrowser,
        openQuote = openQuote,
        postDetailOps = postDetailOps,
        postTextsRef = StateRef({ postTexts }),
        posts = posts,
        privacyMode = privacyMode,
        reader = reader,
        ref = ref,
        repository = repository,
        rows = rows,
        runRemoteAction = runRemoteAction,
        scope = scope,
        shareText = shareText,
        sharedFeatures = sharedFeatures,
        sharedPreferencesRef = StateRef({ sharedPreferences }),
        sheets = sheets,
        threadScreenShownRef = StateRef({ threadScreenShown }, { threadScreenShown = it }),
        urlSchemeOpener = urlSchemeOpener,
        visibleReplyIndex = visibleReplyIndex,
    )
    }
}

/**
 * The thread's title under the status area (V05): one line in the title colour, centred, cut with "…", over the
 * hairline that starts the posts. It replaces the bar with "←"; the action that button had stays here for a screen
 * reader ("カタログへ戻る").
 */
@Composable
internal fun FutaberThreadTitleRow(title: String, onBack: () -> Unit) {
    val colors = LocalFutaberColors.current
    Column(Modifier.fillMaxWidth().background(colors.navBar).statusBarsPadding()) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = FUTABER_THREAD_TITLE_ROW_DP.dp).padding(horizontal = 24.dp)
                .testTag("futaber-thread-title-row"),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = title,
                color = colors.navTitle,
                fontSize = 14.sp,
                lineHeight = 1.4.em,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
                    .semantics {
                        customActions = listOf(CustomAccessibilityAction("カタログへ戻る") { onBack(); true })
                    }
                    .testTag("futaber-thread-title")
            )
        }
        HorizontalDivider(color = colors.statusSeparator, thickness = 0.5.dp)
    }
}

/**
 * The thread's bottom bar (V03): the original's images, bottom, operation menu, panel and refresh in five equal slots;
 * while bubbles are open, only the fourth and fifth slots, which close them. The panel button keeps its colour when
 * the thread is in the tabs (V36).
 */
@Composable
internal fun FutaberThreadToolbar(
    bubblesOpen: Boolean,
    onCloseOneBubble: () -> Unit,
    onCloseAllBubbles: () -> Unit,
    galleryEnabled: Boolean,
    onOpenGallery: () -> Unit,
    onScrollToEnd: () -> Unit,
    onScrollToNew: () -> Unit,
    filterActive: Boolean,
    onOpenMenu: () -> Unit,
    isTabbed: Boolean,
    onToggleTab: () -> Unit,
    onOpenManage: () -> Unit,
    onRefresh: () -> Unit
) {
    val colors = LocalFutaberColors.current
    FutaberToolbarRow {
        if (bubblesOpen) {
            // While bubbles are open the bar only closes them: the fourth and fifth slots, as in the original.
            repeat(3) { Spacer(Modifier.weight(1f)) }
            FutaberToolbarButton(
                FutaberCloseBubbleIcon, "引用を1枚閉じる", "futaber-quote-close-one", Modifier.weight(1f), onClick = onCloseOneBubble
            )
            FutaberToolbarButton(
                FutaberCloseAllBubblesIcon, "引用をすべて閉じる", "futaber-quote-close-all", Modifier.weight(1f), onClick = onCloseAllBubbles
            )
        } else {
            // The original's order: images, bottom, menu, panel, refresh.
            FutaberToolbarButton(
                Icons.Outlined.Image, "画像一覧", "futaber-thread-gallery", Modifier.weight(1f),
                enabled = galleryEnabled, onClick = onOpenGallery
            )
            // A tap goes to the last post; a long press goes to the first new one, as in the original.
            FutaberToolbarButton(
                Icons.Outlined.VerticalAlignBottom, "末尾へ移動", "futaber-thread-bottom", Modifier.weight(1f),
                onClickLabel = "末尾へ移動", onLongClickLabel = "新着へスクロール",
                onLongClick = onScrollToNew, onClick = onScrollToEnd
            )
            FutaberToolbarButton(
                FutaberOperationMenuIcon, "操作メニュー", "futaber-thread-menu", Modifier.weight(1f),
                tint = if (filterActive) colors.accent else null, onClick = onOpenMenu
            )
            // A tap opens the panel; a long press adds the thread to the tabs (or takes it out), as in the original.
            FutaberToolbarButton(
                FutaberTwoPaneIcon, "履歴とタブ", "futaber-manage", Modifier.weight(1f),
                onClickLabel = "履歴とタブを開く",
                onLongClickLabel = if (isTabbed) "このスレッドをタブから外す" else "このスレッドをタブに追加",
                onLongClick = onToggleTab, onClick = onOpenManage
            )
            FutaberToolbarButton(
                Icons.Outlined.Refresh, "スレッドを更新", "futaber-thread-refresh", Modifier.weight(1f), onClick = onRefresh
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FutaberPostRow(
    ordinal: Int,
    post: Post,
    idLabel: PosterIdLabel?,
    replyCount: Int,
    onQuoteTap: (line: String, anchor: FutaberAnchor) -> Unit,
    onRepliesTap: (anchor: FutaberAnchor) -> Unit,
    highlighted: Boolean = false,
    manuallyMarked: Boolean = false,
    onSaidaneTap: (() -> Unit)? = null,
    onNgTap: (() -> Unit)? = null,
    smallImages: Boolean = false,
    /** Tree view indent level (0 outside the tree view). */
    depth: Int = 0,
    /** Set when tapping the poster's ID lists that poster's posts (an extension, off by default). */
    onIdTap: (() -> Unit)? = null,
    /** Set when a long press on the picture opens the picture's own menu (the rest of the post keeps the post's menu). */
    onImageLongPress: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    /** G28: a long press on the header's IP opens its sheet (null: the IP is plain text, as in a bubble). */
    onIpLongPress: ((String) -> Unit)? = null,
    /** A tap on the post's own text (not a quote, ID, link, picture or counter), in root coordinates; null takes no tap. */
    onTap: ((androidx.compose.ui.geometry.Offset) -> Unit)? = null,
    quoteMode: Boolean = false,
    onQuoteLine: (line: String) -> Unit = {},
    /** Opens this post's picture in the thread's existing media viewer. */
    onImageTap: (() -> Unit)? = null,
    onExtraImageTap: ((String) -> Unit)? = null,
    /** "n/N" when this post's IP posts more than once in the thread ([futaberIpCountLabels]); null otherwise. */
    ipCount: String? = null
) {
    val colors = LocalFutaberColors.current
    val display = LocalFutaberDisplaySettings.current
    // Kept across rows leaving and coming back while scrolling (re-audit L29: each row made its lines and links again).
    val lines = remember(post.messageHtml) { FutaberBodyLineCache.lines(post.messageHtml) }
    val bodyUrlLauncher = com.valoser.futacha.shared.ui.rememberUrlLauncher()
    val bodyUrlMenu = com.valoser.futacha.shared.ui.rememberBodyUrlMenu(bodyUrlLauncher)
    // Where the post is, for a tap of the tap scroll (only measured while that is on).
    val placed = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    // The gesture is keyed on which actions exist, not on the lambdas (a new lambda each composition restarted it).
    val latestLongPress by rememberUpdatedState(onLongPress)
    val latestTap by rememberUpdatedState(onTap)
    Column(
        Modifier.fillMaxWidth()
            // The post being read aloud: a thin bar at its start (a tinted ground would take the grey text under 4.5:1).
            .then(if (highlighted) Modifier.drawBehind {
                drawRect(colors.accent, size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height))
            } else Modifier)
            .then(
                if (onLongPress == null) Modifier else Modifier
                    .then(if (onTap == null) Modifier else Modifier.onPlaced { placed[0] = it })
                    // A long press (and the tap scroll's tap when it is on) is all that is taken here, so taps on quotes
                    // and counters still reach them.
                    .pointerInput(onTap != null) {
                        detectTapGestures(
                            onLongPress = { latestLongPress?.invoke() },
                            onTap = if (onTap == null) null else { position ->
                                placed[0]?.takeIf { it.isAttached }?.let { latestTap?.invoke(it.localToRoot(position)) }
                            }
                        )
                    }
                    .semantics { onLongClick(label = "レスの操作を開く") { onLongPress(); true } }
            )
            .padding(
                start = 10.dp + (depth.coerceIn(0, FUTABER_TREE_MAX_INDENT_LEVELS) * 14).dp,
                end = 10.dp, top = display.postGapDp.dp, bottom = display.postGapDp.dp
            )
            .testTag("futaber-post")
    ) {
        if (manuallyMarked) Text("★ マーク", color = colors.body, fontSize = display.sp(12f))
        // The header in futaber's order, as one flowing text (V08・V25); the replies' mark and the ID are tapped in it.
        FutaberPostHeader(
            ordinal, post, idLabel, ipCount, replyCount, onRepliesTap, onIdTap, onSaidaneTap, onNgTap, onLongPress,
            onIpLongPress = onIpLongPress, onTap = onTap
        )
        if (remember(post.messageHtml) { com.valoser.futacha.shared.model.isAdministratorWriting(post.messageHtml) })
            com.valoser.futacha.shared.ui.AdministratorWritingLabel(Modifier.padding(top = 2.dp))
        // あいもげ: dice results in bold, hidden text covered until tapped (null for a Futaba body).
        val decorations = remember(post.messageHtml) { com.valoser.futacha.shared.ui.board.aimogeLineDecorations(post.messageHtml) }
        val firstSpoilers = remember(decorations) { decorations?.let { com.valoser.futacha.shared.ui.board.aimogeFirstSpoilerIndexes(it) } }
        var revealedSpoilers by remember(post.messageHtml) { mutableStateOf(emptySet<Int>()) }
        val diceColor = com.valoser.futacha.shared.ui.board.DiceColorState.color
        val pollLinks = remember(post.messageHtml) { futaberPollLinks(post.messageHtml, lines) }
        Column(Modifier.padding(top = FUTABER_POST_HEADER_GAP_DP.dp)) {
            lines.forEachIndexed { lineIndex, line ->
                val pollLink = pollLinks[lineIndex]
                // An option keeps its characters over an address its label may look like: pressing it answers the poll.
                val links = remember(line, pollLink) { if (pollLink == null) FutaberBodyLineCache.links(line) else emptyList() }
                val lineDecorations = decorations?.getOrNull(lineIndex).orEmpty()
                val hasSpoiler = lineDecorations.any { it.kind == com.valoser.futacha.shared.ui.board.AimogeDecorationKind.SPOILER }
                val annotatedLine = remember(line, links, pollLink, colors.link, lineDecorations, revealedSpoilers, diceColor) { androidx.compose.ui.text.buildAnnotatedString {
                    append(line)
                    links.forEach { link ->
                        addStringAnnotation("body-url", link.url, link.start, link.endExclusive)
                        addStyle(androidx.compose.ui.text.SpanStyle(color = colors.link,
                            textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline), link.start, link.endExclusive)
                    }
                    pollLink?.let { (range, url) ->
                        addStringAnnotation(FUTABER_POLL_TAG, url, range.first, range.last + 1)
                        addStyle(androidx.compose.ui.text.SpanStyle(color = colors.link,
                            textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline), range.first, range.last + 1)
                    }
                }.withAimogeDecorations(lineDecorations, revealedSpoilers, colors.body, firstSpoilers?.getOrNull(lineIndex) ?: 0, diceColor) }
                var lineLayout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
                val isQuote = isFutaberQuoteLine(line)
                val canOpen = isQuote && !post.isDeleted && futaberQuoteTargetIds(post, line).isNotEmpty()
                // Each URL and hidden run is a link of its own (the shared part), reached by a finger, a keyboard and
                // TalkBack, and a press runs what this post passes now: the earlier detector read the post, its viewer
                // and its long press as they were when the line was first laid out.
                val bodyLinks = rememberBodyLinks(annotatedLine, FUTABER_LINK_TAGS, keepEveryFutaberLink) { link ->
                    if (link.tag == com.valoser.futacha.shared.ui.board.AIMOGE_SPOILER_TAG) {
                        link.item.toIntOrNull()?.let { revealedSpoilers = toggleAimogeSpoiler(revealedSpoilers, it) }
                    } else {
                        val url = link.item
                        // あぷ・あぷ小の画像と動画は、外部のブラウザではなくアプリのビューアで開く（App Storeのレビュー 2026-11-16）。
                        val viewer = onExtraImageTap
                        // Only a picture the viewer has (not one on a quoted line, say): another opened the viewer on the wrong page
                        // (audit 2026-11-17 L8); that one stays in the browser as before.
                        if (viewer != null && futaberOpensApuInViewer(url) && futaberViewerHasInlineApu(post, url)) viewer(url) else bodyUrlLauncher(url)
                    }
                }
                val latestLongPress = androidx.compose.runtime.rememberUpdatedState(onLongPress)
                val onLinkLongPress = rememberBodyLongPress(bodyLinks, { lineLayout }, felt = false) { link ->
                    when {
                        link == null -> null
                        link.tag == "body-url" -> { { bodyUrlMenu(link.item) } }
                        else -> { { latestLongPress.value?.invoke() } }
                    }
                }
                // Only the lines whose touches were the body's own (not a line to quote, not a quote that opens its source).
                val linked = !(quoteMode && !isQuote && line.isNotBlank() && !post.isDeleted) && !canOpen && (links.isNotEmpty() || pollLink != null || hasSpoiler)
                // Read at the tap, not written to a state on every frame of a scroll (re-audit L9).
                val placed = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
                BodyLinkTouches {
                    Text(
                        text = if (linked) bodyLinks.text else annotatedLine,
                        onTextLayout = { lineLayout = it },
                        color = when {
                            post.isDeleted || post.isIsolated -> colors.deleted
                            isQuote -> colors.quote
                            else -> colors.body
                        },
                        fontSize = display.sp(14f),
                        modifier = (if (quoteMode && !isQuote && line.isNotBlank() && !post.isDeleted) {
                            // Quote mode: every line of the post's own text can be tapped to quote it.
                            Modifier.clickable(onClickLabel = "この行を引用") { onQuoteLine(line.trim()) }
                                .testTag("futaber-quote-target")
                        } else if (canOpen) {
                            Modifier
                                .onPlaced { placed[0] = it }
                                .clickable(onClickLabel = "引用元を表示") {
                                    placed[0]?.takeIf { it.isAttached }?.boundsInRoot()?.let {
                                        onQuoteTap(line, FutaberAnchor(it.left + 24f, it.top, it.bottom))
                                    }
                                }
                                .testTag("futaber-quote-line")
                        } else if (links.isNotEmpty() || pollLink != null || hasSpoiler) Modifier
                            .then(onLinkLongPress)
                            .pointerInput(Unit) {
                                // Off the links a long press is the post's, as before; a tap there opens nothing.
                                detectTapGestures(onLongPress = { latestLongPress.value?.invoke() })
                            }
                        else Modifier
                        ).aimogeHiddenTextSemantics(annotatedLine, revealedSpoilers) { revealedSpoilers = it }
                    )
                }
            }
        }
        FutaberPostAttachment(post, smallImages, onImageTap, onImageLongPress, onLongPress)
        // 本文のあぷ・あぷ小（fu123.jpg 等）：他モードと同じく、レスの中にサムネイルを並べ、押すとビューアのその頁（2026-11-12）。
        if (display.extApuPreview) {
            val apuUrls = remember(post.messageHtml, post.imageUrl, post.thumbnailUrl) { futaberInlineApuUrls(post) }
            if (apuUrls.isNotEmpty()) {
                Box(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 6.dp).testTag("futaber-apu-previews")) {
                    com.valoser.futacha.shared.ui.toshiaki.ToshiakiInlineApuSmallPreviews(apuUrls,
                        if (smallImages) 60 else 120, 1f) { url -> onExtraImageTap?.invoke(url) }
                }
            }
        }
        // あいもげ: the post's 2nd and 3rd files, each opening its own page of the viewer.
        val extraAttachments = remember(post) { com.valoser.futacha.shared.service.threadSaveExtraAttachments(post) }
        if (extraAttachments.isNotEmpty()) {
            com.valoser.futacha.shared.ui.image.PostExtraAttachments(
                attachments = extraAttachments,
                postKey = post.id,
                size = if (smallImages) 48.dp else 96.dp,
                onClick = { url, _ -> onExtraImageTap?.invoke(url) },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 8.dp, end = 8.dp, bottom = 6.dp)
            )
        }
    }
}

/** 本文のリンクのうち、ビューアで開くもの：あぷ・あぷ小の画像と動画。 */
internal fun futaberOpensApuInViewer(url: String): Boolean =
    com.valoser.futacha.shared.classic.isCompatApuSmallMediaUrl(url) &&
        (com.valoser.futacha.shared.ui.toshiaki.isCompatImageMediaUrl(url) || com.valoser.futacha.shared.ui.toshiaki.isCompatVideoMediaUrl(url))

/** [url] is one of the post's body pictures the viewer lists ([futaberInlineApuUrls]). */
internal fun futaberViewerHasInlineApu(post: Post, url: String): Boolean {
    val identity = com.valoser.futacha.shared.ui.toshiaki.toshiakiMediaFileIdentity(url)
    return futaberInlineApuUrls(post).any { it == url || com.valoser.futacha.shared.ui.toshiaki.toshiakiMediaFileIdentity(it) == identity }
}

/** 本文のあぷ・あぷ小のうち、レスの添付そのものでない物（引用行の分は除く）。 */
internal fun futaberInlineApuUrls(post: Post): List<String> {
    val main = setOfNotNull(
        com.valoser.futacha.shared.ui.toshiaki.toshiakiMediaFileIdentity(post.imageUrl),
        com.valoser.futacha.shared.ui.toshiaki.toshiakiMediaFileIdentity(post.thumbnailUrl)
    )
    return com.valoser.futacha.shared.ui.toshiaki.toshiakiInlineApuSmallMediaUrls(post.messageHtml)
        .filterNot { com.valoser.futacha.shared.ui.toshiaki.toshiakiMediaFileIdentity(it) in main }
}

/** Width over height of a post thumbnail; unknown or degenerate sizes fall back to a square. */
internal fun futaberThumbnailAspectRatio(width: Int?, height: Int?): Float {
    if (width == null || height == null || width <= 0 || height <= 0) return 1f
    return (width.toFloat() / height.toFloat()).coerceIn(0.25f, 4f)
}

/** Shown while the list is narrowed: what narrows it, how many rows are left, and a way to undo it. */
@Composable
internal fun FutaberFilterChip(
    filter: FutaberViewFilter,
    count: Int,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    /** Drawn after the count (the search's "▲ n/N ▼"); nothing when null. */
    trailing: (@Composable () -> Unit)? = null
) {
    val colors = LocalFutaberColors.current
    val what = buildList {
        if (filter.query.isNotBlank()) add("「${filter.query.trim()}」")
        if (filter.repliesOnly) add("返信が多いレス")
        filter.extract?.let { add(it.label) }
        if (filter.sameId.isNotBlank()) add("ID:${filter.sameId}")
    }.joinToString(" ")
    Row(
        modifier.padding(8.dp).background(colors.bar, FutaberShapes.card)
            .border(0.5.dp, colors.separator, FutaberShapes.card)
            .clickable(onClickLabel = "絞り込みを解除", onClick = onClear)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("futaber-filter-chip"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("$what ${count}件", color = colors.body, fontSize = 12.sp)
        trailing?.invoke()
        FutaberIcon(Icons.Outlined.Close, contentDescription = "絞り込みを解除", tint = colors.icon, modifier = Modifier.padding(start = 6.dp).size(16.dp))
    }
}

/** The pill shown while reading: the state, "前" / "次" to move one readable post, and "停止". */
@Composable
internal fun FutaberReadingChip(
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalFutaberColors.current
    Row(
        modifier.padding(8.dp)
            .background(colors.bar, FutaberShapes.card)
            .border(0.5.dp, colors.separator, FutaberShapes.card)
            .padding(horizontal = 4.dp)
            .testTag("futaber-reading-chip"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ReadingChipAction("前", "前のレスへ", "futaber-reading-previous", onPrevious)
        Text("読み上げ中", color = colors.body, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp))
        ReadingChipAction("次", "次のレスへ", "futaber-reading-next", onNext)
        ReadingChipAction("停止", "読み上げを停止", "futaber-reading-stop", onStop)
    }
}

@Composable
private fun ReadingChipAction(label: String, description: String, tag: String, onClick: () -> Unit) {
    val colors = LocalFutaberColors.current
    Text(
        label, color = colors.link, fontSize = 12.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.heightIn(min = 40.dp).clickable(onClickLabel = description, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 11.dp).testTag(tag)
    )
}

/** The lines of a post's body and the links of a line, built lately (re-audit L29). Bounded; used from composition only. */
private object FutaberBodyLineCache {
    private const val MAX = 400
    private val lines = LinkedHashMap<String, List<String>>()

    fun lines(html: String): List<String> = lines.cached(html) { messageHtmlToLines(it) }

    fun links(line: String) = com.valoser.futacha.shared.classic.classicInlineLinksCached(
        line.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    )

    private fun <V> LinkedHashMap<String, V>.cached(key: String, make: (String) -> V): V {
        val value = remove(key) ?: make(key)
        this[key] = value
        if (size > MAX) remove(keys.first())
        return value
    }
}

/** The tags made into links on a line of the body (hidden text is taken first by the shared part). */
private val FUTABER_LINK_TAGS = listOf(FUTABER_POLL_TAG, "body-url")

/** An あいもげ poll's option: a press answers the poll; a long press is the post's own (its address is the app's). */
private const val FUTABER_POLL_TAG = "body-poll"

/** The poll options among [lines] of the body [html], by line: where the option's label stands in its line, and its link. */
private fun futaberPollLinks(html: String, lines: List<String>): Map<Int, Pair<IntRange, String>> {
    val found = com.valoser.futacha.shared.network.aimoge.aimogeInAppLinks(html, lines.joinToString("\n"))
    if (found.isEmpty()) return emptyMap()
    val out = HashMap<Int, Pair<IntRange, String>>()
    var start = 0
    lines.forEachIndexed { index, line ->
        found.firstOrNull { it.first.first in start..start + line.length }
            ?.let { (range, url) -> out[index] = (range.first - start..range.last - start) to url }
        start += line.length + 1
    }
    return out
}

private val keepEveryFutaberLink: (BodyLink) -> Boolean = { true }
