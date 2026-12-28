@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicOtherMenuRoute
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.classic.applyCompatOwnDeletion
import com.valoser.futacha.shared.classic.message
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlin.time.Clock
import kotlin.math.roundToInt
import com.valoser.futacha.shared.util.StateRef
import androidx.compose.runtime.MutableIntState
import com.valoser.futacha.shared.ui.PlainTextClipboard
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_MEMO_CHARS
import com.valoser.futacha.shared.classic.classicNgRuleId
import com.valoser.futacha.shared.classic.classicThreadImageNgScopeKey
import com.valoser.futacha.shared.classic.toCompatPlainText
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.service.SingleMediaSaveService
import com.valoser.futacha.shared.util.FileSystem
import androidx.compose.runtime.key
import com.valoser.futacha.shared.classic.cleanCompatThreadReferenceWord
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.valoser.futacha.shared.classic.ClassicHeaderExtractionKind
import com.valoser.futacha.shared.classic.classicPosterIdentity
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.network.ArchiveSearchItem
import com.valoser.futacha.shared.util.fieldEdit

@Composable
internal fun ToshiakiThreadScrollDialogHost(
    listState: LazyListState,
    scope: CoroutineScope,
    dialogs: ToshiakiThreadDialogState,
    threadListLastIndex: Int,
) {
    var scrollDialogOpen by dialogs.scrollDialogOpenState
    if (scrollDialogOpen) {
        val lastIndex = threadListLastIndex
        val sliderDenominator = lastIndex.coerceAtLeast(1)
        FutachaAppLockAwareWindow { Dialog(
            onDismissRequest = { scrollDialogOpen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.2f))
                    .clickable { scrollDialogOpen = false }
            ) {
                Surface(
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .navigationBarsPadding().testTag("compat-thread-scroll-dialog")
                        .clickable(onClick = {}),
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = 8.dp
                ) {
                    Column(Modifier.padding(horizontal = 40.dp, vertical = 8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            TextButton(
                                modifier = Modifier.width(85.dp).height(50.dp),
                                onClick = {
                                    scrollDialogOpen = false
                                    scope.launch { listState.scrollToItem(0) }
                                }
                            ) { Text("トップ") }
                            TextButton(
                                modifier = Modifier.width(85.dp).height(50.dp),
                                onClick = {
                                    scrollDialogOpen = false
                                    scope.launch { listState.scrollToItem(lastIndex) }
                                }
                            ) { Text("最新レス") }
                        }
                        // Read the scroll position only inside the dialog content:
                        // reading it in the thread screen body recomposed the
                        // whole screen for every slider step.
                        // Meant: the slider follows the list while the dialog is open (Lint's frequently changing value).
                        @Suppress("FrequentlyChangingValue")
                        val currentIndex = listState.firstVisibleItemIndex.coerceIn(0, lastIndex)
                        Slider(
                            value = currentIndex.toFloat() / sliderDenominator.toFloat(),
                            onValueChange = { value ->
                                scope.launch {
                                    listState.scrollToItem(
                                        (value * sliderDenominator).roundToInt().coerceIn(0, lastIndex)
                                    )
                                }
                            },
                            enabled = lastIndex > 0,
                            valueRange = 0f..1f
                        )
                    }
                }
            }
        } }
    }
}

@Composable
internal fun ToshiakiReadAloudDialogHost(
    launchThreadStoreSafelyFn: (String, String, suspend () -> Unit) -> Unit,
    pauseReadAloudFn: () -> Unit,
    readAloud: ToshiakiReadAloudState,
    seekReadAloudCursorFn: (Int, Boolean) -> Unit,
    opening: ToshiakiThreadOpeningState,
    startReadAloudFn: (Int) -> Unit,
    stopReadAloudByUserFn: (String?) -> Unit,
    store: ClassicStore,
    threadFontSize: Int,
    visibleReadAloudIndex: () -> Int,
) {
    var readAloudCursor by readAloud.readAloudCursorState
    var readAloudDialogOpen by readAloud.readAloudDialogOpenState
    var readAloudDisplayPost by readAloud.readAloudDisplayPostState
    var readAloudJob by readAloud.readAloudJobState
    var readAloudStatus by readAloud.readAloudStatusState
    var readingAloud by readAloud.readingAloudState
    var speechFollow by readAloud.speechFollowState
    var speechSnapshot by opening.speechSnapshotState
    var speechThumbnails by readAloud.speechThumbnailsState
    fun pauseReadAloud(): Unit = pauseReadAloudFn()
    fun launchThreadStoreSafely(operation: String, userMessage: String = TOSHIAKI_THREAD_STORE_FAILURE_MESSAGE, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit): Unit = launchThreadStoreSafelyFn(operation, userMessage, block)
    fun seekReadAloudCursor(index: Int, autoPlay: Boolean = readingAloud || readAloudJob?.isActive == true): Unit = seekReadAloudCursorFn(index, autoPlay)
    fun startReadAloud(startPostIndex: Int = if (readAloudCursor < 0) visibleReadAloudIndex() else readAloudCursor): Unit = startReadAloudFn(startPostIndex)
    fun stopReadAloudByUser(message: String? = null): Unit = stopReadAloudByUserFn(message)
    if (readAloudDialogOpen) {
        ToshiakiThreadSpeechDialog(
            post = readAloudDisplayPost,
            follow = speechFollow,
            showThumbnails = speechThumbnails,
            onFollowChange = { speechFollow = it
                launchThreadStoreSafely("read-aloud follow persistence") { store.savePreference("compat.speech.follow", if (it) "ON" else "OFF") } },
            onThumbnailsChange = { speechThumbnails = it
                launchThreadStoreSafely("read-aloud thumbnail persistence") { store.savePreference("compat.speech.thumbnails", if (it) "ON" else "OFF") } },
            onHide = { readAloudDialogOpen = false },
            message = readAloudStatus,
            fontSize = threadFontSize,
            currentIndex = readAloudCursor.coerceAtLeast(0),
            postCount = speechSnapshot.posts.size,
            playing = readingAloud || readAloudJob?.isActive == true,
            onSeek = { seekReadAloudCursor(it) },
            onSeekToVisible = { seekReadAloudCursor(visibleReadAloudIndex(), autoPlay = true) },
            onPlay = { startReadAloud() },
            onPause = { pauseReadAloud() },
            onDismiss = { stopReadAloudByUser() }
        )
    }
}

@Composable
internal fun ToshiakiThreadOtherMenuHost(
    archiveSearchOpenState: MutableState<Boolean>,
    autoScrollingState: MutableState<Boolean>,
    canUndoClose: Boolean,
    clipboard: PlainTextClipboard,
    closeCurrentThreadFn: () -> Unit,
    errorState: MutableState<String?>,
    extractionKeywordOpenState: MutableState<Boolean>,
    extractionKeywordState: MutableState<String>,
    extractionMenuOpenState: MutableState<Boolean>,
    httpClient: FutachaHttp?,
    launchThreadStoreSafelyFn: (String, String, suspend () -> Unit) -> Unit,
    listState: LazyListState,
    managedNgKindsState: MutableState<Set<ClassicNgKind>?>,
    ngRules: List<ClassicNgRule>,
    onCheckUpdates: () -> Unit,
    onOpenCommonNg: (() -> Unit)?,
    onUndoClose: () -> Unit,
    openUrl: (String) -> Unit,
    openInBrowser: com.valoser.futacha.shared.ui.BrowserOpener,
    otherMenuRouteRef: StateRef<ClassicOtherMenuRoute?>,
    otherMenuRouteState: MutableState<ClassicOtherMenuRoute?>,
    ownPostNos: Set<String>,
    preferences: Map<String, String>,
    quoteExtractThreshold: Int,
    quoteStackState: MutableState<List<ToshiakiQuoteFrame>>,
    readingAloudState: MutableState<Boolean>,
    replyPopupPostsState: MutableState<List<ClassicPostSnapshot>>,
    saidaneExtractThreshold: Int,
    saveCompatPageFn: (String) -> Unit,
    scope: CoroutineScope,
    scrollToNewRepliesOrBottomFn: suspend () -> Unit,
    searchActiveState: MutableState<Boolean>,
    searchBackDismissStagesState: MutableIntState,
    share: (String, String, String?) -> Unit,
    snapshotState: MutableState<ClassicThreadSnapshot?>,
    startReadAloudFn: (Int) -> Unit,
    stopReadAloudByUserFn: (String?) -> Unit,
    store: ClassicStore,
    tab: ClassicTab,
    threadAi: ToshiakiThreadAiState,
    threadListLastIndex: Int,
    threadNgEnabled: Boolean,
    toolbarItems: List<ClassicToolbarItem>,
    readAloud: ToshiakiReadAloudState,
    visibleReadAloudIndex: () -> Int,
) {
    var otherMenuRoute by otherMenuRouteRef
    var readAloudCursor by readAloud.readAloudCursorState
    fun closeCurrentThread() = closeCurrentThreadFn()
    fun launchThreadStoreSafely(operation: String, userMessage: String = TOSHIAKI_THREAD_STORE_FAILURE_MESSAGE, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit) = launchThreadStoreSafelyFn(operation, userMessage, block)
    fun saveCompatPage(mode: String) = saveCompatPageFn(mode)
    suspend fun scrollToNewRepliesOrBottom() = scrollToNewRepliesOrBottomFn()
    fun startReadAloud(startPostIndex: Int = if (readAloudCursor < 0) visibleReadAloudIndex() else readAloudCursor) = startReadAloudFn(startPostIndex)
    fun stopReadAloudByUser(message: String? = null) = stopReadAloudByUserFn(message)
    otherMenuRoute?.let { route ->
        ToshiakiThreadOtherMenuDialog(
            route = route,
            tab = tab,
            ngRules = ngRules,
            onOpenCommonNg = onOpenCommonNg,
            aiHiddenPostNos = threadAi.hiddenPostNos,
            preferences = preferences,
            store = store,
            httpClient = httpClient,
            canUndoClose = canUndoClose,
            clipboard = clipboard,
            openUrl = openUrl,
            openInBrowser = openInBrowser,
            share = share,
            ownPostNos = ownPostNos,
            saidaneExtractThreshold = saidaneExtractThreshold,
            quoteExtractThreshold = quoteExtractThreshold,
            threadNgEnabled = threadNgEnabled,
            toolbarItems = toolbarItems,
            listState = listState,
            threadListLastIndex = threadListLastIndex,
            scope = scope,
            onCheckUpdates = onCheckUpdates,
            onUndoClose = onUndoClose,
            saveCompatPage = { saveCompatPage(it) },
            scrollToNewRepliesOrBottom = { scrollToNewRepliesOrBottom() },
            startReadAloud = { startReadAloud() },
            stopReadAloud = { stopReadAloudByUser(it) },
            closeCurrentThread = { closeCurrentThread() },
            launchStore = { operation, userMessage, block -> launchThreadStoreSafely(operation, userMessage, block) },
            otherMenuRouteState = otherMenuRouteState,
            managedNgKindsState = managedNgKindsState,
            errorState = errorState,
            snapshotState = snapshotState,
            quoteStackState = quoteStackState,
            replyPopupPostsState = replyPopupPostsState,
            searchBackDismissStagesState = searchBackDismissStagesState,
            searchActiveState = searchActiveState,
            extractionMenuOpenState = extractionMenuOpenState,
            extractionKeywordState = extractionKeywordState,
            extractionKeywordOpenState = extractionKeywordOpenState,
            readingAloudState = readingAloudState,
            autoScrollingState = autoScrollingState,
            archiveSearchOpenState = archiveSearchOpenState
        )
    }
}

@Composable
internal fun ToshiakiThreadArchiveSearchHost(
    archiveBaseUrl: String?,
    archiveSearchHistory: List<String>,
    archiveSearchNoticeHidden: Boolean,
    dialogs: ToshiakiThreadDialogState,
    httpClient: FutachaHttp?,
    launchThreadStoreSafelyFn: (String, String, suspend () -> Unit) -> Unit,
    localHistory: List<ClassicHistoryEntry>,
    onOpenArchiveItem: (ArchiveSearchItem) -> Unit,
    store: ClassicStore,
    tab: ClassicTab,
) {
    var archiveSearchOpen by dialogs.archiveSearchOpenState
    fun launchThreadStoreSafely(operation: String, userMessage: String = TOSHIAKI_THREAD_STORE_FAILURE_MESSAGE, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit): Unit = launchThreadStoreSafelyFn(operation, userMessage, block)
    if (archiveSearchOpen) {
        ToshiakiArchiveSearchDialog(
            httpClient = httpClient,
            archiveScope = com.valoser.futacha.shared.network.extractPastSearchScope(tab.originalUrl),
            archiveBaseUrl = archiveBaseUrl,
            localHistory = localHistory,
            initialSearchHistory = archiveSearchHistory,
            noticeHidden = archiveSearchNoticeHidden,
            onSearchHistoryChanged = { values ->
                launchThreadStoreSafely("archive search history persistence") {
                    store.savePreference(
                        TOSHIAKI_ARCHIVE_SEARCH_HISTORY_KEY,
                        serializeCompatArchiveSearchHistory(values)
                    )
                }
            },
            onNoticeHidden = {
                launchThreadStoreSafely("archive search notice persistence") {
                    store.savePreference(TOSHIAKI_ARCHIVE_SEARCH_NOTICE_HIDDEN_KEY, "ON")
                }
            },
            onDismiss = { archiveSearchOpen = false },
            onSelected = { item ->
                archiveSearchOpen = false
                onOpenArchiveItem(item)
            }
        )
    }
}

@Composable
internal fun ToshiakiHeaderExtractionHost(
    dialogs: ToshiakiThreadDialogState,
    openHeaderExtraction: (ClassicPostSnapshot, ClassicHeaderExtractionKind) -> Unit,
) {
    var headerExtractionKinds by dialogs.headerExtractionKindsState
    var headerExtractionPost by dialogs.headerExtractionPostState
    headerExtractionPost?.let { post ->
        val kinds = headerExtractionKinds
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { headerExtractionPost = null },
            title = { Text("抽出") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    kinds.forEach { kind ->
                        val label = when (kind) {
                            ClassicHeaderExtractionKind.QUOTE -> "引用したレスを抽出"
                            ClassicHeaderExtractionKind.ID ->
                                "${classicPosterIdentity(post)?.display ?: "ID"}を抽出"
                            ClassicHeaderExtractionKind.IP ->
                                "${classicPosterIdentity(post)?.display ?: "IP"}を抽出"
                        }
                        TextButton(
                            onClick = {
                                headerExtractionPost = null
                                openHeaderExtraction(post, kind)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(label, modifier = Modifier.fillMaxWidth()) }
                    }
                }
            },
            confirmButton = {}
        ) }
    }
}

@Composable
internal fun ToshiakiPostContextMenuHost(
    dialogs: ToshiakiThreadDialogState,
    contextPostState: MutableState<ClassicPostSnapshot?>,
    delPostState: MutableState<ClassicPostSnapshot?>,
    deleteImageOnlyState: MutableState<Boolean>,
    deletePasswordState: MutableState<String>,
    deletePostState: MutableState<ClassicPostSnapshot?>,
    opening: ToshiakiThreadOpeningState,
    listState: LazyListState,
    ngPostState: MutableState<ClassicPostSnapshot?>,
    onHeaderLongClickFn: (ClassicPostSnapshot) -> Unit,
    onQuickReply: (String) -> Unit,
    outlivingWork: ToshiakiThreadOutlivingWork,
    preferences: Map<String, String>,
    quoteStackState: MutableState<List<ToshiakiQuoteFrame>>,
    replyPopupPostsState: MutableState<List<ClassicPostSnapshot>>,
    repository: BoardRepository?,
    scope: CoroutineScope,
    selectionStateHolder: MutableState<ToshiakiPostSelectionState?>,
    snapshotState: MutableState<ClassicThreadSnapshot?>,
    store: ClassicStore,
    storedPostDeleteKey: String,
    tab: ClassicTab,
    threadHeaderCount: Int,
) {
    var contextPost by dialogs.contextPostState
    var error by opening.errorState
    var snapshot by opening.snapshotState
    var visiblePosts by opening.visiblePostsState
    fun onHeaderLongClick(post: ClassicPostSnapshot): Unit = onHeaderLongClickFn(post)
    contextPost?.let { post ->
        ToshiakiThreadPostContextDialog(
            post = post,
            tab = tab,
            repository = repository,
            preferences = preferences,
            storedPostDeleteKey = storedPostDeleteKey,
            outlivingWork = outlivingWork,
            onQuickReply = onQuickReply,
            onHeaderLongClick = { onHeaderLongClick(it) },
            snapshotState = snapshotState,
            contextPostState = contextPostState,
            selectionStateHolder = selectionStateHolder,
            ngPostState = ngPostState,
            delPostState = delPostState,
            deletePostState = deletePostState,
            deletePasswordState = deletePasswordState,
            deleteImageOnlyState = deleteImageOnlyState,
            quoteStackState = quoteStackState,
            replyPopupPostsState = replyPopupPostsState,
            markControls = {
                com.valoser.futacha.shared.ui.board.ManualPostMarkActions(post.postNo,
                    com.valoser.futacha.shared.ui.board.PostMarkContext(store, tab.canonicalUrl,
                        snapshot?.posts.orEmpty().map { it.postNo to it.messageHtml }, { no ->
                            contextPost = null
                            val index = visiblePosts.indexOfFirst { it.postNo == no }
                            if (index >= 0) scope.launch { listState.animateScrollToItem(index + threadHeaderCount) }
                            else error = "NGや削除表示の設定で、このレスは非表示です"
                        }))
            }
        )
    }
}

@Composable
internal fun ToshiakiDelReportHost(
    dialogs: ToshiakiThreadDialogState,
    sendPostReportFn: (ClassicPostSnapshot, Boolean) -> Unit,
) {
    var delPost by dialogs.delPostState
    fun sendPostReport(post: ClassicPostSnapshot, alsoNg: Boolean = false): Unit = sendPostReportFn(post, alsoNg)
    delPost?.let { post ->
        var alsoNg by remember(post.postNo) { mutableStateOf(false) }
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { delPost = null },
            title = { Text("削除依頼 No.${post.postNo}") },
            text = { Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(alsoNg, { alsoNg = it })
                Text("このレスをNGにも登録")
            } },
            confirmButton = {
                TextButton(onClick = {
                    delPost = null
                    sendPostReport(post, alsoNg)
                }) { Text("送信する") }
            },
            dismissButton = {
                TextButton(onClick = { delPost = null }) { Text("キャンセル") }
            }
        ) }
    }
}

@Composable
internal fun ToshiakiPostNgHost(
    launchThreadStoreSafelyFn: (String, String, suspend () -> Unit) -> Unit,
    dialogs: ToshiakiThreadDialogState,
    outlivingWork: ToshiakiThreadOutlivingWork,
    store: ClassicStore,
    tab: ClassicTab,
) {
    var ngPost by dialogs.ngPostState
    fun launchThreadStoreSafely(operation: String, userMessage: String = TOSHIAKI_THREAD_STORE_FAILURE_MESSAGE, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit): Unit = launchThreadStoreSafelyFn(operation, userMessage, block)
    ngPost?.let { post ->
        ToshiakiPostNgDialog(
            post = post,
            onDismiss = { ngPost = null },
            onRegister = { kind, value, onlyThisThread ->
                val scopeKey = if (onlyThisThread) tab.key else "*"
                val displayValue = if (
                    kind == ClassicNgKind.THREAD_REFUSE || kind == ClassicNgKind.THREAD_IGNORE
                ) cleanCompatThreadReferenceWord(value, maxLength = 0) else value
                val storedValue = if (
                    kind == ClassicNgKind.THREAD_REFUSE || kind == ClassicNgKind.THREAD_IGNORE
                ) displayValue.normalizeCompatNgValue() else displayValue
                launchThreadStoreSafely("thread post NG registration", "NGの登録に失敗しました") {
                    val added = store.upsertNgRule(
                        ClassicNgRule(
                            id = classicNgRuleId(kind, scopeKey, storedValue),
                            kind = kind,
                            scopeKey = scopeKey,
                            normalizedValue = storedValue,
                            createdAtEpochMillis = Clock.System.now().toEpochMilliseconds(),
                            memo = if (
                                kind == ClassicNgKind.THREAD_REFUSE || kind == ClassicNgKind.THREAD_IGNORE
                            ) displayValue else ""
                        )
                    )
                    outlivingWork.report(if (added) "$displayValue\n登録しました" else "NGの登録に失敗しました")
                }
                ngPost = null
            }
        )
    }
}

/**
 * A person's deletion of a post. Once the board took it, it is told as sent, whatever becomes of this device's own steps
 * after that: a mark that could not be written was told as 「削除処理に失敗しました」, and the person sent it again.
 */
internal suspend fun runToshiakiPostDeletion(
    imageOnly: Boolean,
    send: suspend () -> Unit,
    tell: (String) -> Unit,
    markDeleted: suspend () -> Unit,
    reload: () -> Unit,
) {
    runSuspendCatchingPreservingCancellation { send() }.onFailure { failure ->
        tell(failure.toCompatUserMessage("削除できませんでした"))
        return
    }
    tell(if (imageOnly) "画像削除を送信しました" else "削除を送信しました")
    runSuspendCatchingPreservingCancellation { markDeleted() }
        .onFailure { Logger.e("CompatibilityThread", "Deletion accepted, but the stored body was not marked", it) }
    // The board's own answer shows the deletion, also when the mark failed.
    reload()
}

@Composable
internal fun ToshiakiThreadDeleteDialogHost(
    dialogs: ToshiakiThreadDialogState,
    deleteKeyBoardUrl: String,
    launchThreadStoreSafelyFn: (String, String, suspend () -> Unit) -> Unit,
    loadFn: suspend (Boolean, Boolean, Boolean) -> Unit,
    outlivingWork: ToshiakiThreadOutlivingWork,
    repository: BoardRepository?,
    scope: CoroutineScope,
    opening: ToshiakiThreadOpeningState,
    stateStore: AppStateStore?,
    store: ClassicStore,
    tab: ClassicTab,
) {
    var deleteImageOnly by dialogs.deleteImageOnlyState
    var deletePassword by dialogs.deletePasswordState
    var deletePost by dialogs.deletePostState
    var snapshot by opening.snapshotState
    fun launchThreadStoreSafely(operation: String, userMessage: String = TOSHIAKI_THREAD_STORE_FAILURE_MESSAGE, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit) = launchThreadStoreSafelyFn(operation, userMessage, block)
    suspend fun load(manual: Boolean, refreshOnActivation: Boolean = false, bypassCache: Boolean = false) = loadFn(manual, refreshOnActivation, bypassCache)
    deletePost?.let { post ->
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { deletePost = null },
            title = { Text("レス削除 No.${post.postNo}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TextField(
                        deletePassword,
                        { deletePassword = fieldEdit(deletePassword, it, TOSHIAKI_POST_DELETE_KEY_MAX_LENGTH) },
                        singleLine = true,
                        label = { Text("削除キー") }
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(deleteImageOnly, { deleteImageOnly = it })
                        Text("画像だけ消す")
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = deletePassword.isNotBlank(), onClick = {
                    val password = deletePassword
                    val imageOnly = deleteImageOnly
                    deletePost = null
                    launchThreadStoreSafely("post deletion", "削除処理に失敗しました") {
                        store.saveCompatPostDeleteKey(stateStore, deleteKeyBoardUrl, password)
                        if (repository == null) outlivingWork.report("通信機能を初期化できませんでした")
                        else runToshiakiPostDeletion(
                            imageOnly = imageOnly,
                            send = { repository.deleteByUser(tab.originalUrl, tab.threadNo, post.postNo, password, imageOnly) },
                            tell = outlivingWork::report,
                            markDeleted = {
                                // The mark goes on the body stored, in one step of the store: the screen's copy may be
                                // older (it replaced the newer posts, saved with the clock's time as its revision). The
                                // screen shows the stored body when it holds the post, else marks its own copy only.
                                val stored = store.markOwnPostDeleted(tab.key, post.postNo, imageOnly)
                                val shown = stored ?: snapshot?.let { current ->
                                    applyCompatOwnDeletion(snapshot = current, postNo = post.postNo, imageOnly = imageOnly)
                                }
                                if (shown != null) snapshot = shown
                            },
                            reload = {
                                // The reference client follows the deletion request with a
                                // fresh response replacement. Bypass the compatibility cache
                                // so the local optimistic replacement is reconciled with the
                                // board as soon as the server has applied it.
                                scope.launch {
                                    delay(500)
                                    load(manual = true, bypassCache = true)
                                }
                            },
                        )
                    }
                }) { Text("送信する") }
            },
            dismissButton = { TextButton(onClick = { deletePost = null }) { Text("キャンセル") } }
        ) }
    }
}

@Composable
internal fun ToshiakiMediaContextMenuHost(
    ascii2dRegisterPostState: MutableState<ClassicPostSnapshot?>,
    ascii2dRegistrationUrlState: MutableState<String>,
    choosePhotoSaveDestination: (String, () -> Unit) -> Unit,
    clipboard: PlainTextClipboard,
    errorState: MutableState<String?>,
    fileSystem: FileSystem?,
    imageNgRegistrationState: MutableState<ClassicPostSnapshot?>,
    longRunningScope: com.valoser.futacha.shared.ui.LastingWork,
    dialogs: ToshiakiThreadDialogState,
    mediaContextPostState: MutableState<ClassicPostSnapshot?>,
    mediaSaver: SingleMediaSaveService?,
    onSaveNotice: (String) -> Unit,
    searchUrlTargetFn: (ClassicPostSnapshot, ToshiakiImageSearchTarget) -> Unit,
    openInBrowser: com.valoser.futacha.shared.ui.BrowserOpener,
    preferences: Map<String, String>,
    scope: CoroutineScope,
    searchAscii2dFn: (ClassicPostSnapshot) -> Unit,
    searchFileTargetFn: (ClassicPostSnapshot, ToshiakiImageSearchTarget) -> Unit,
    searchGoogleFn: (ClassicPostSnapshot, ToshiakiGoogleImageSearchMode) -> Unit,
    share: (String, String, String?) -> Unit,
    tab: ClassicTab,
    thumbnailReloadTokensState: MutableState<Map<String, Long>>,
    withSaveDestination: ((SaveLocation?) -> Unit) -> Unit,
) {
    var mediaContextPost by dialogs.mediaContextPostState
    fun searchAscii2d(post: ClassicPostSnapshot): Unit = searchAscii2dFn(post)
    fun searchFileTarget(post: ClassicPostSnapshot, target: ToshiakiImageSearchTarget): Unit = searchFileTargetFn(post, target)
    fun searchGoogle(post: ClassicPostSnapshot, mode: ToshiakiGoogleImageSearchMode = ToshiakiGoogleImageSearchMode.LEGACY): Unit = searchGoogleFn(post, mode)
    mediaContextPost?.let { post ->
        ToshiakiThreadMediaContextDialog(
            chooseMediaSaveDestination = choosePhotoSaveDestination,
            post = post,
            tab = tab,
            preferences = preferences,
            fileSystem = fileSystem,
            mediaSaver = mediaSaver,
            withSaveDestination = withSaveDestination,
            scope = scope,
            saveCoroutineScope = longRunningScope,
            onSaveResult = onSaveNotice,
            clipboard = clipboard,
            openInBrowser = openInBrowser,
            share = share,
            searchGoogle = { post, mode -> searchGoogle(post, mode) },
            searchAscii2d = { searchAscii2d(it) },
            searchFileTarget = { post, target -> searchFileTarget(post, target) },
            searchUrlTarget = searchUrlTargetFn,
            errorState = errorState,
            mediaContextPostState = mediaContextPostState,
            thumbnailReloadTokensState = thumbnailReloadTokensState,
            imageNgRegistrationState = imageNgRegistrationState,
            ascii2dRegistrationUrlState = ascii2dRegistrationUrlState,
            ascii2dRegisterPostState = ascii2dRegisterPostState
        )
    }
}

@Composable
internal fun ToshiakiImageNgRegistrationHost(
    opening: ToshiakiThreadOpeningState,
    httpClient: FutachaHttp?,
    dialogs: ToshiakiThreadDialogState,
    launchThreadStoreSafelyFn: (String, String, suspend () -> Unit) -> Unit,
    outlivingWork: ToshiakiThreadOutlivingWork,
    store: ClassicStore,
    tab: ClassicTab,
) {
    var error by opening.errorState
    var imageNgRegistration by dialogs.imageNgRegistrationState
    fun launchThreadStoreSafely(operation: String, userMessage: String = TOSHIAKI_THREAD_STORE_FAILURE_MESSAGE, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit): Unit = launchThreadStoreSafelyFn(operation, userMessage, block)
    imageNgRegistration?.let { post ->
        val mediaUrl = resolveCompatViewerMediaUrl(post).orEmpty()
        ToshiakiImageNgRegistrationDialog(
            imageUrl = mediaUrl,
            initialMemo = postBodyHtmlFor(post.messageHtml, PostTextUse.LEAVES_THE_SCREEN).toCompatPlainText().cutText(MAX_COMPAT_NG_MEMO_CHARS),
            onDismiss = { imageNgRegistration = null },
            onRegister = { memo, localOnly ->
                imageNgRegistration = null
                val scopeKey = classicThreadImageNgScopeKey(tab.boardKey, localOnly)
                val client = httpClient
                if (client == null) {
                    error = "通信機能を初期化できませんでした"
                } else {
                    error = "NG画像登録中"
                    launchThreadStoreSafely("thread image pHash NG registration", "画像NGの保存に失敗しました") {
                        fetchCompatImagePhash(client, mediaUrl, fallbackImageUrl = post.thumbnailUrl)
                            .onSuccess { phash ->
                                val trimmed = fetchTrimmedPictureHashes(client, phash, listOf(mediaUrl, post.thumbnailUrl))
                                // Not saved (its board or tab went away meanwhile): thrown, so the screen says it failed instead of 「登録しました」.
                                check(store.upsertNgRule(
                                    ClassicNgRule(
                                        id = classicNgRuleId(ClassicNgKind.THREAD_IMAGE_PHASH, scopeKey, phash),
                                        kind = ClassicNgKind.THREAD_IMAGE_PHASH,
                                        scopeKey = scopeKey,
                                        normalizedValue = phash,
                                        imageUrl = mediaUrl,
                                        memo = memo,
                                        createdAtEpochMillis = Clock.System.now().toEpochMilliseconds(),
                                        trimmedHashes = trimmed
                                    )
                                )) { "the NG rule was not saved" }
                                outlivingWork.report("画像pHash NGに登録しました")
                            }
                            .onFailure { failure ->
                                outlivingWork.report(failure.toCompatUserMessage("画像pHashを作成できませんでした"))
                            }
                    }
                }
            }
        )
    }
}

@Composable
internal fun ToshiakiAscii2dRegisterHost(
    dialogs: ToshiakiThreadDialogState,
    opening: ToshiakiThreadOpeningState,
    store: ClassicStore,
) {
    var ascii2dRegisterPost by dialogs.ascii2dRegisterPostState
    var ascii2dRegistrationUrl by dialogs.ascii2dRegistrationUrlState
    var error by opening.errorState
    ascii2dRegisterPost?.let {
        ToshiakiAscii2dRegisterDialog(
            store = store,
            initialEndpoint = ascii2dRegistrationUrl,
            onDismiss = { ascii2dRegisterPost = null },
            onRegistered = { ascii2dRegisterPost = null; error = "登録しました" },
            onFailed = { failure -> error = failure.toCompatUserMessage("画像検索設定の保存に失敗しました") },
            onInvalid = { error = "アドレスが間違っています" }
        )
    }
}
