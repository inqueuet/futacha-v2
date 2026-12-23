@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.isCompatTypedThreadReference
import com.valoser.futacha.shared.classic.classicTypedThreadReferenceEditValue
import com.valoser.futacha.shared.classic.CLASSIC_THREAD_RESTORE_CLOSED_KEY
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.ClassicExtractionKind
import com.valoser.futacha.shared.classic.ClassicNgExtractionAction
import com.valoser.futacha.shared.classic.classicNgExtractionAction
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.cleanCompatThreadReferenceWord
import com.valoser.futacha.shared.classic.classicThreadReferenceRules
import com.valoser.futacha.shared.classic.isCompatThreadRefuseForbidden
import com.valoser.futacha.shared.classic.ClassicImageNgSource
import com.valoser.futacha.shared.classic.classicImageNgKinds
import com.valoser.futacha.shared.classic.classicImageNgManagementRules
import com.valoser.futacha.shared.classic.ClassicOtherMenuRoute
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicPostActionCandidate
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.classicToolbarKeysOutOfMenu
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy
import com.valoser.futacha.shared.classic.reconcileCompatToolbar
import com.valoser.futacha.shared.classic.classicNgRuleId
import com.valoser.futacha.shared.classic.resolveCompatQuotePosts
import com.valoser.futacha.shared.classic.classicPostActionCandidates
import com.valoser.futacha.shared.classic.classicQuickQuoteText
import com.valoser.futacha.shared.classic.classicMissingQuoteNotice
import com.valoser.futacha.shared.classic.hasCompatTabToolbarUpdate
import com.valoser.futacha.shared.classic.classicQuoteSelection
import com.valoser.futacha.shared.classic.classicGoogleSearchTerms
import com.valoser.futacha.shared.classic.extractCompatPosts
import com.valoser.futacha.shared.classic.ClassicPosterIdentityProgress
import com.valoser.futacha.shared.classic.ClassicNewReplyNotice
import com.valoser.futacha.shared.classic.ClassicManualRefreshNotice
import com.valoser.futacha.shared.classic.message
import com.valoser.futacha.shared.classic.classicThreadOtherMenu
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.service.SingleMediaSaveService
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.url.encodeURLParameter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlin.time.Clock
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey


internal const val TOSHIAKI_THREAD_STORE_FAILURE_MESSAGE = "設定の保存に失敗しました"

// The thread screen's larger dialogs live outside ToshiakiThreadScreen so its
// method stays well below the JVM size limit. They are non-restartable, so they
// recompose exactly as the inline code did, and they read the caller's states
// through the same MutableState objects.
@Composable
@NonRestartableComposable
internal fun ToshiakiThreadNgManagementDialog(
    kinds: Set<ClassicNgKind>,
    tab: ClassicTab,
    ngRules: List<ClassicNgRule>,
    store: ClassicStore,
    imageNgPhashThreshold: Int,
    errorState: MutableState<String?>,
    managedNgKindsState: MutableState<Set<ClassicNgKind>?>,
    launchStore: (String, String, suspend () -> Unit) -> Unit
) {
    var error by errorState
    var managedNgKinds by managedNgKindsState
    fun launchThreadStoreSafely(
        operation: String,
        userMessage: String = TOSHIAKI_THREAD_STORE_FAILURE_MESSAGE,
        @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit
    ) = launchStore(operation, userMessage, block)
    val threadReferenceKind = when {
        ClassicNgKind.THREAD_REFUSE in kinds -> ClassicNgKind.THREAD_REFUSE
        ClassicNgKind.THREAD_IGNORE in kinds -> ClassicNgKind.THREAD_IGNORE
        else -> null
    }
    val imageReferenceSource = ClassicImageNgSource.THREAD.takeIf {
        kinds.any { it in classicImageNgKinds(ClassicImageNgSource.THREAD) }
    }
    // Sorted once per rule change instead of on every recomposition of the dialog.
    val managementRules = remember(ngRules, tab.key, tab.boardKey, kinds) {
        when {
            threadReferenceKind != null -> classicThreadReferenceRules(ngRules, tab.key, threadReferenceKind)
            imageReferenceSource != null -> classicImageNgManagementRules(
                ngRules,
                tab.boardKey,
                imageReferenceSource,
                legacyThreadKey = tab.key
            )
            else -> ngRules.filter { rule ->
                rule.kind in kinds && (rule.scopeKey == tab.key || rule.scopeKey == "*")
            }
        }
    }
    ToshiakiNgRuleManagementDialog(
        notice = error,
        title = when {
            ClassicNgKind.THREAD_IMAGE_PHASH in kinds -> "NG画像(pHash)"
            ClassicNgKind.THREAD_IMAGE in kinds -> "NG画像"
            ClassicNgKind.THREAD_IGNORE in kinds -> "ＮＧワード"
            ClassicNgKind.THREAD_REFUSE in kinds -> "ＮＧヘッダー"
            ClassicNgKind.THREAD_WORD in kinds -> "NGワード"
            else -> "NGヘッダー"
        },
        rules = managementRules,
        imageReferenceBoardName = tab.boardName.takeIf { imageReferenceSource != null },
        phashThreshold = imageNgPhashThreshold.takeIf {
            ClassicNgKind.THREAD_IMAGE in kinds || ClassicNgKind.THREAD_IMAGE_PHASH in kinds
        },
        onPhashThresholdChange = { value, saved ->
            launchThreadStoreSafely("thread image threshold persistence") {
                store.savePreference(
                    classicPreferenceStorageKey("thread", "threadImageNgPhashThreshold"),
                    value.toString()
                )
                saved()
            }
        },
        onDelete = { rule ->
            launchThreadStoreSafely("thread NG deletion") { store.deleteNgRule(rule.id) }
        },
        onDeleteAll = { rulesToDelete ->
            launchThreadStoreSafely("thread NG bulk deletion") {
                // Only the rules the dialog lists (this thread's and the all-thread ones). Selecting
                // every rule of the kind also removed other threads' rules that were never shown.
                store.deleteNgRules(rulesToDelete.map(ClassicNgRule::id))
            }
        },
        onEdit = { rule, value, allThreads, memo, isRegex ->
            val typedReference = threadReferenceKind != null && isCompatTypedThreadReference(rule.kind)
            val displayValue = when {
                // A regular expression is kept as written (18-20 tells case and width apart).
                isRegex -> value.trim()
                typedReference -> value.trim()
                threadReferenceKind != null -> cleanCompatThreadReferenceWord(value)
                imageReferenceSource != null -> rule.normalizedValue
                else -> value
            }
            val normalized = if (imageReferenceSource != null) {
                rule.normalizedValue
            } else if (isRegex) {
                displayValue
            } else if (typedReference) {
                classicTypedThreadReferenceEditValue(rule.kind, displayValue).orEmpty()
            } else {
                displayValue.normalizeCompatNgValue()
            }
            if (normalized.isBlank()) {
                error = if (threadReferenceKind != null) "単語を入力して下さい" else "NGに登録する値を入力してください"
            } else if (
                !isRegex && !typedReference && threadReferenceKind == ClassicNgKind.THREAD_REFUSE &&
                isCompatThreadRefuseForbidden(displayValue)
            ) {
                error = "登録できない単語です"
            } else {
                launchThreadStoreSafely("thread NG edit", "NGの更新に失敗しました") {
                    val scopeKey = if (allThreads) "*" else if (
                        rule.kind == ClassicNgKind.THREAD_IMAGE || rule.kind == ClassicNgKind.THREAD_IMAGE_PHASH
                    ) tab.boardKey else if (rule.kind == ClassicNgKind.THREAD_POST_NO &&
                        canonicalizeSiteThreadUrlAsLegacy(rule.scopeKey)?.canonicalUrl == tab.canonicalUrl
                    ) rule.scopeKey else tab.key
                    val updatedKind = rule.kind
                    val updated = store.replaceNgRule(rule.id,
                        rule.copy(
                            id = classicNgRuleId(updatedKind, scopeKey, normalized, isRegex),
                            kind = updatedKind,
                            scopeKey = scopeKey,
                            normalizedValue = normalized,
                            isRegex = isRegex,
                            memo = if (threadReferenceKind != null && !typedReference) displayValue else memo,
                            createdAtEpochMillis = if (imageReferenceSource != null) {
                                rule.createdAtEpochMillis
                            } else {
                                Clock.System.now().toEpochMilliseconds()
                            }
                        )
                    )
                    error = if (updated) {
                        if (imageReferenceSource != null) "更新しました" else "$displayValue に更新しました"
                    } else {
                        "NGを更新できませんでした"
                    }
                }
            }
        },
        addScopeLabel = "全スレッドに適用",
        onAdd = if (kinds.any { it == ClassicNgKind.THREAD_IMAGE || it == ClassicNgKind.THREAD_IMAGE_PHASH }) null else { value, allThreads, isRegex ->
            val displayValue = when {
                isRegex -> value.trim()
                threadReferenceKind != null -> cleanCompatThreadReferenceWord(value)
                else -> value
            }
            val normalized = if (isRegex) displayValue else displayValue.normalizeCompatNgValue()
            if (normalized.isBlank()) {
                error = if (threadReferenceKind != null) "単語を入力して下さい" else "NGに登録する値を入力してください"
            } else if (
                !isRegex && threadReferenceKind == ClassicNgKind.THREAD_REFUSE &&
                isCompatThreadRefuseForbidden(displayValue)
            ) {
                error = "登録できない単語です"
            } else {
                launchThreadStoreSafely("thread NG add", "NGの登録に失敗しました") {
                    val scopeKey = if (allThreads) "*" else tab.key
                    val now = Clock.System.now().toEpochMilliseconds()
                    var added = false
                    (threadReferenceKind?.let(::setOf) ?: kinds).forEach { kind ->
                        added = store.upsertNgRule(
                            ClassicNgRule(
                                id = classicNgRuleId(kind, scopeKey, normalized, isRegex),
                                kind = kind,
                                scopeKey = scopeKey,
                                normalizedValue = normalized,
                                createdAtEpochMillis = now,
                                isRegex = isRegex,
                                memo = if (threadReferenceKind != null) displayValue else ""
                            )
                        ) || added
                    }
                    error = if (added) "$displayValue を追加しました" else "これ以上登録できません！"
                }
            }
        },
        referenceKind = threadReferenceKind,
        offerRegex = threadReferenceKind == ClassicNgKind.THREAD_REFUSE || threadReferenceKind == ClassicNgKind.THREAD_IGNORE,
        onDismiss = { managedNgKinds = null }
    )
}

@Composable
@NonRestartableComposable
internal fun ToshiakiThreadQuotePopups(
    relatedPostCandidates: List<ClassicPostSnapshot>,
    ownPostNos: Set<String>,
    threadFontSize: Int,
    threadThumbnailSize: Int,
    threadUpsThumbnailSize: Int,
    threadUpsThumbMethod: String,
    compatWifiConnected: Boolean,
    hideDefaultNameAndSubject: Boolean,
    simpleQuoteCount: Boolean,
    saidaneDisplayMode: String,
    saidaneExtractThreshold: Int,
    threadPrivacyEnabled: Boolean,
    threadPrivacyAlpha: Float,
    preferences: Map<String, String>,
    storedPostDeleteKey: String,
    openUrl: (String) -> Unit,
    openQuotePopup: (Int, String) -> Unit,
    openViewerFromMediaUrl: (String, ClassicPostSnapshot) -> Boolean,
    openViewerFromThread: (ClassicPostSnapshot) -> Boolean,
    onHeaderClick: (ClassicPostSnapshot) -> Unit,
    onHeaderLongClick: (ClassicPostSnapshot) -> Unit,
    replyPopupPostsState: MutableState<List<ClassicPostSnapshot>>,
    replyPopupAnchorYState: MutableState<Int>,
    threadContentTopPxState: MutableState<Int>,
    posterIdentityProgressState: MutableState<Map<String, List<ClassicPosterIdentityProgress>>>,
    quoteStackState: MutableState<List<ToshiakiQuoteFrame>>,
    snapshotState: MutableState<ClassicThreadSnapshot?>,
    errorState: MutableState<String?>,
    contextPostState: MutableState<ClassicPostSnapshot?>,
    mediaContextPostState: MutableState<ClassicPostSnapshot?>,
    delPostState: MutableState<ClassicPostSnapshot?>,
    deletePostState: MutableState<ClassicPostSnapshot?>,
    deletePasswordState: MutableState<String>,
    deleteImageOnlyState: MutableState<Boolean>
) {
    val quotePopupScope = rememberCoroutineScope()
    val quoteSearchJob = remember { mutableStateOf<Job?>(null) }
    var replyPopupPosts by replyPopupPostsState
    val replyPopupAnchorY by replyPopupAnchorYState
    val threadContentTopPx by threadContentTopPxState
    val posterIdentityProgress by posterIdentityProgressState
    var quoteStack by quoteStackState
    val snapshot by snapshotState
    var error by errorState
    var contextPost by contextPostState
    var mediaContextPost by mediaContextPostState
    var delPost by delPostState
    var deletePost by deletePostState
    var deletePassword by deletePasswordState
    var deleteImageOnly by deleteImageOnlyState
    // A quote link in the old reference app is a full-width, outside-dismissible
    // PopupWindow rather than a navigated extraction page.
    if (replyPopupPosts.isNotEmpty()) {
        ToshiakiReplyPreviewPopup(
            posts = replyPopupPosts,
            ownPostNos = ownPostNos,
            fontSize = threadFontSize,
            thumbnailSize = threadThumbnailSize,
            upsThumbnailSize = threadUpsThumbnailSize,
            upsThumbnailMethod = threadUpsThumbMethod,
            wifiConnected = compatWifiConnected,
            anchorY = replyPopupAnchorY,
            // PopupWindow is constrained below the status/action bar in the
            // reference app. Scaffold's content padding can be zero when the edge-to-edge
            // host consumes the inset, so retain an explicit 56dp toolbar floor.
            minimumTopY = maxOf(
                threadContentTopPx,
                with(LocalDensity.current) { 56.dp.roundToPx() }
            ),
            hideDefaultNameAndSubject = hideDefaultNameAndSubject,
            simpleQuoteCount = simpleQuoteCount,
            saidaneDisplayMode = saidaneDisplayMode,
            saidaneThreshold = saidaneExtractThreshold,
            privacyAlpha = if (threadPrivacyEnabled) {
                toshiakiPrivacyContentAlpha(threadPrivacyAlpha)
            } else 1f,
            posterIdentityProgress = posterIdentityProgress,
            onDismiss = { replyPopupPosts = emptyList() },
            onQuoteClick = { sourcePosition, query ->
                // Text quotes convert every earlier post; search off the main
                // thread like the thread screen does, and drop the result if
                // the popup was closed or replaced meanwhile.
                val posts = snapshot?.posts.orEmpty()
                val origin = replyPopupPosts
                quoteSearchJob.value?.cancel()
                quoteSearchJob.value = quotePopupScope.launch {
                    val matches = withContext(AppDispatchers.parsing) {
                        if (query.startsWith("related:")) {
                            relatedCompatPostsIndexed(query.removePrefix("related:"), relatedPostCandidates.sortedBy { it.position })
                        } else resolveCompatQuotePosts(posts, sourcePosition, query)
                    }
                    if (replyPopupPosts !== origin) return@launch
                    if (matches.isEmpty()) {
                        classicMissingQuoteNotice()?.let { error = it }
                    } else {
                        replyPopupPosts = if (query.startsWith("related:")) matches else listOf(matches.first())
                    }
                }
            },
            onUrlClick = openUrl,
            onMediaUrlClick = { url, post ->
                if (!openViewerFromMediaUrl(url, post)) openUrl(url)
            },
            onLongClick = { contextPost = it },
            onHeaderClick = onHeaderClick,
            onHeaderLongClick = onHeaderLongClick,
            onMediaClick = { post -> val _ = openViewerFromThread(post) },
            onMediaLongClick = { mediaContextPost = it }
        )
    }
    quoteStack.lastOrNull()?.let { frame ->
        ToshiakiExtractionResultPopup(
            frame = frame,
            ownPostNos = ownPostNos,
            fontSize = threadFontSize,
            thumbnailSize = threadThumbnailSize,
            upsThumbnailSize = threadUpsThumbnailSize,
            upsThumbnailMethod = threadUpsThumbMethod,
            wifiConnected = compatWifiConnected,
            minimumTopY = maxOf(
                threadContentTopPx,
                with(LocalDensity.current) { 56.dp.roundToPx() }
            ),
            hideDefaultNameAndSubject = hideDefaultNameAndSubject,
            simpleQuoteCount = simpleQuoteCount,
            saidaneDisplayMode = saidaneDisplayMode,
            saidaneThreshold = saidaneExtractThreshold,
            privacyAlpha = if (threadPrivacyEnabled) {
                toshiakiPrivacyContentAlpha(threadPrivacyAlpha)
            } else 1f,
            posterIdentityProgress = posterIdentityProgress,
            onDismiss = { quoteStack = quoteStack.dropLast(1) },
            onQuoteClick = { sourcePosition, query -> openQuotePopup(sourcePosition, query) },
            onUrlClick = openUrl,
            onMediaUrlClick = { url, post ->
                if (!openViewerFromMediaUrl(url, post)) openUrl(url)
            },
            onPostClick = { post ->
                if (frame.query == "extract:${ClassicExtractionKind.NG.name}") {
                    when (classicNgExtractionAction(isLongClick = false)) {
                        ClassicNgExtractionAction.REQUEST_DEL -> {
                            delPost = post
                        }
                        ClassicNgExtractionAction.REQUEST_USER_DELETE -> Unit
                    }
                } else {
                    quoteStack = quoteStack.dropLast(1)
                }
            },
            onLongClick = { post ->
                if (frame.query == "extract:${ClassicExtractionKind.NG.name}") {
                    when (classicNgExtractionAction(isLongClick = true)) {
                        ClassicNgExtractionAction.REQUEST_USER_DELETE -> {
                            deletePassword = storedPostDeleteKey
                            deleteImageOnly = false
                            deletePost = post
                        }
                        ClassicNgExtractionAction.REQUEST_DEL -> Unit
                    }
                } else {
                    contextPost = post
                }
            },
            onHeaderClick = onHeaderClick,
            onHeaderLongClick = onHeaderLongClick,
            onMediaClick = { post -> val _ = openViewerFromThread(post) },
            onMediaLongClick = { mediaContextPost = it }
        )
    }
}

@Composable
@NonRestartableComposable
internal fun ToshiakiThreadPostContextDialog(
    post: ClassicPostSnapshot,
    tab: ClassicTab,
    repository: BoardRepository?,
    preferences: Map<String, String>,
    storedPostDeleteKey: String,
    outlivingWork: ToshiakiThreadOutlivingWork,
    onOpenPostWithText: (String, com.valoser.futacha.shared.classic.ClassicOpeningTextPlacement) -> Unit,
    onHeaderLongClick: (ClassicPostSnapshot) -> Unit,
    snapshotState: MutableState<ClassicThreadSnapshot?>,
    contextPostState: MutableState<ClassicPostSnapshot?>,
    selectionStateHolder: MutableState<ToshiakiPostSelectionState?>,
    ngPostState: MutableState<ClassicPostSnapshot?>,
    delPostState: MutableState<ClassicPostSnapshot?>,
    deletePostState: MutableState<ClassicPostSnapshot?>,
    deletePasswordState: MutableState<String>,
    deleteImageOnlyState: MutableState<Boolean>,
    quoteStackState: MutableState<List<ToshiakiQuoteFrame>>,
    replyPopupPostsState: MutableState<List<ClassicPostSnapshot>>,
    markControls: @Composable () -> Unit = {}
) {
    var snapshot by snapshotState
    var contextPost by contextPostState
    var selectionState by selectionStateHolder
    var ngPost by ngPostState
    var delPost by delPostState
    var deletePost by deletePostState
    var deletePassword by deletePasswordState
    var deleteImageOnly by deleteImageOnlyState
    ToshiakiPostContextDialog(
        post = post,
        markControls = markControls,
        menuScalePercent = toshiakiPostMenuScalePercent(
            preferences.classicPreferenceValue("thread", TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_KEY)
        ),
        onDismiss = { contextPost = null },
        onWeb = {
            val terms = classicGoogleSearchTerms(post)
            selectionState = ToshiakiPostSelectionState(
                ToshiakiPostSelectionMode.WEB,
                post,
                terms.map { ClassicPostActionCandidate("検索語", it) },
                emptySet()
            )
            contextPost = null
        },
        onExtract = {
            onHeaderLongClick(post)
            contextPost = null
        },
        onNg = { ngPost = post; contextPost = null },
        onDel = {
            contextPost = null
            delPost = post
        },
        onDelete = {
            deletePassword = storedPostDeleteKey
            deleteImageOnly = false
            deletePost = post
            contextPost = null
        },
        onSaidane = {
            contextPost = null
            // In the workspace's scope: Back right after そうだね no longer cancels it (audit2 S17C-02).
            outlivingWork.launch {
                if (repository == null) outlivingWork.report("通信機能を初期化できませんでした")
                else runSuspendCatchingPreservingCancellation {
                    repository.voteSaidane(tab.originalUrl, tab.threadNo, post.postNo)
                }
                    .onSuccess {
                        val current = snapshot?.posts.orEmpty().firstOrNull { it.postNo == post.postNo }
                        val oldCount = toshiakiAppTrailingCountRegex
                            .find(current?.saidaneLabel.orEmpty())
                            ?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                        val nextCount = oldCount + 1
                        // Bump the revision: the visible list, extraction and
                        // viewer projections are keyed on it, not on the posts.
                        val label = "そうだねx$nextCount"
                        snapshot = snapshot?.let { current ->
                            current.copy(
                                posts = toshiakiPostsWithSaidane(current.posts, post.postNo, label),
                                revision = current.revision + 1L
                            )
                        }
                        // The open extraction and quote popups hold copies of the posts.
                        quoteStackState.value = quoteStackState.value.map { frame ->
                            frame.copy(posts = toshiakiPostsWithSaidane(frame.posts, post.postNo, label))
                        }
                        replyPopupPostsState.value =
                            toshiakiPostsWithSaidane(replyPopupPostsState.value, post.postNo, label)
                        outlivingWork.report("そうだねx$nextCount")
                    }
                    .onFailure { outlivingWork.report(it.toCompatUserMessage("そうだねを送信できませんでした")) }
            }
        },
        onQuick = { contextPost = null; onOpenPostWithText(classicQuickQuoteText(post), com.valoser.futacha.shared.classic.ClassicOpeningTextPlacement.AFTER_UNSENT_TEXT) },
        onReply = {
            val candidates = classicPostActionCandidates(post)
            selectionState = ToshiakiPostSelectionState(ToshiakiPostSelectionMode.REPLY, post, candidates, emptySet())
            contextPost = null
        },
        onCopy = {
            val candidates = classicPostActionCandidates(post)
            selectionState = ToshiakiPostSelectionState(ToshiakiPostSelectionMode.COPY, post, candidates, emptySet())
            contextPost = null
        }
    )
}

@Composable
@NonRestartableComposable
internal fun ToshiakiThreadMediaContextDialog(
    chooseMediaSaveDestination: (String, () -> Unit) -> Unit,
    post: ClassicPostSnapshot,
    tab: ClassicTab,
    preferences: Map<String, String>,
    fileSystem: FileSystem?,
    mediaSaver: SingleMediaSaveService?,
    withSaveDestination: ((SaveLocation?) -> Unit) -> Unit,
    scope: CoroutineScope,
    saveCoroutineScope: com.valoser.futacha.shared.ui.LastingWork,
    onSaveResult: (String) -> Unit,
    clipboard: com.valoser.futacha.shared.ui.PlainTextClipboard,
    openInBrowser: com.valoser.futacha.shared.ui.BrowserOpener,
    share: (String, String, String?) -> Unit,
    searchGoogle: (ClassicPostSnapshot, ToshiakiGoogleImageSearchMode) -> Unit,
    searchAscii2d: (ClassicPostSnapshot) -> Unit,
    searchFileTarget: (ClassicPostSnapshot, ToshiakiImageSearchTarget) -> Unit,
    searchUrlTarget: (ClassicPostSnapshot, ToshiakiImageSearchTarget) -> Unit,
    errorState: MutableState<String?>,
    mediaContextPostState: MutableState<ClassicPostSnapshot?>,
    thumbnailReloadTokensState: MutableState<Map<String, Long>>,
    imageNgRegistrationState: MutableState<ClassicPostSnapshot?>,
    ascii2dRegistrationUrlState: MutableState<String>,
    ascii2dRegisterPostState: MutableState<ClassicPostSnapshot?>
) {
    var error by errorState
    var mediaContextPost by mediaContextPostState
    var thumbnailReloadTokens by thumbnailReloadTokensState
    var imageNgRegistration by imageNgRegistrationState
    var ascii2dRegistrationUrl by ascii2dRegistrationUrlState
    var ascii2dRegisterPost by ascii2dRegisterPostState
    val mediaUrl = resolveCompatViewerMediaUrl(post).orEmpty()
    ToshiakiInlineMediaContextDialog(
        onDismiss = { mediaContextPost = null },
        onSave = {
            mediaContextPost = null
            chooseMediaSaveDestination(mediaUrl) {
            withSaveDestination { selectedLocation ->
            saveCoroutineScope.asScope.launchCompatScreenAction("CompatThreadImageSave", { failure ->
                onSaveResult(failure.toCompatUserMessage("画像を保存できませんでした"))
            }) {
                val saver = mediaSaver
                if (saver == null) onSaveResult("保存機能を初期化できませんでした")
                else saver.saveMedia(
                    mediaUrl,
                    tab.boardKey,
                    tab.threadNo,
                    baseSaveLocation = selectedLocation,
                    storageDirectoryOverride = "",
                    useTypeSubdirectory = false,
                    whenWritten = {}
                )
                    .onSuccess { onSaveResult(toshiakiMediaSaveCompletionMessage(it, requireNotNull(fileSystem), selectedLocation)) }
                    .onFailure { onSaveResult(it.toCompatUserMessage("画像を保存できませんでした")) }
            }
            }
            }
        },
        onReloadThumbnail = {
            thumbnailReloadTokens = thumbnailReloadTokens + (post.postNo to Clock.System.now().toEpochMilliseconds())
            mediaContextPost = null
        },
        onNgImage = {
            imageNgRegistration = post
            mediaContextPost = null
        },
        onCopyUrl = { mediaContextPost = null; clipboard.setText(mediaUrl) { error = "コピーしました" } },
        onBrowser = { openInBrowser(mediaUrl); mediaContextPost = null },
        onShareUrl = { share(mediaUrl, "text/plain", null); mediaContextPost = null },
        onShareImage = {
            mediaContextPost = null
            scope.launch {
                val saver = mediaSaver
                val fs = fileSystem
                if (saver == null || fs == null) error = "画像共有を初期化できませんでした"
                else saver.saveMedia(
                    mediaUrl,
                    tab.boardKey,
                    tab.threadNo,
                    // The app's own folder, whatever the save destination: a file there can be handed to the share
                    // target. With a destination chosen, only the URL went, typed image/* (audit2 S17C-01).
                    baseSaveLocation = null,
                    whenWritten = {}
                )
                    .onSuccess { saved ->
                        val mime = when (saved.mediaType.name) {
                            "VIDEO" -> "video/*"
                            else -> "image/*"
                        }
                        share(mediaUrl, mime, fs.resolveAbsolutePath("$MANUAL_SAVE_DIRECTORY/${saved.relativePath}"))
                    }
                    .onFailure { error = it.toCompatUserMessage("画像を共有できませんでした") }
            }
        },
        searchTargets = toshiakiImageSearchActionTargets(
            preferences[TOSHIAKI_CUSTOM_IMAGE_SEARCH_KEY]
        ),
        onSearchTarget = { target ->
            mediaContextPost = null
            when (target) {
                ToshiakiImageSearchTarget.GOOGLE_FILE ->
                    searchGoogle(post, ToshiakiGoogleImageSearchMode.GOOGLE_FILE)
                ToshiakiImageSearchTarget.GOOGLE_URL ->
                    searchGoogle(post, ToshiakiGoogleImageSearchMode.LEGACY)
                ToshiakiImageSearchTarget.LENS_FILE ->
                    searchGoogle(post, ToshiakiGoogleImageSearchMode.LENS_FILE)
                ToshiakiImageSearchTarget.LENS_URL ->
                    searchGoogle(post, ToshiakiGoogleImageSearchMode.LENS_URL)
                ToshiakiImageSearchTarget.ASCII2D_URL -> {
                    if (!isCompatAscii2dRegistered(preferences)) {
                        ascii2dRegistrationUrl = preferences[TOSHIAKI_ASCII2D_ENDPOINT_KEY]
                            ?.trim().orEmpty()
                        ascii2dRegisterPost = post
                    } else {
                        searchAscii2d(post)
                    }
                }
                else -> if (target.method == ToshiakiImageSearchMethod.FILE) {
                    searchFileTarget(post, target)
                } else {
                    searchUrlTarget(post, target)
                }
            }
        }
    )
}

@Composable
@NonRestartableComposable
internal fun toshiakiThreadToolbarCommands(
    tabs: List<ClassicTab>,
    preferences: Map<String, String>,
    store: ClassicStore,
    scope: CoroutineScope,
    listState: LazyListState,
    threadListLastIndex: Int,
    threadNgEnabled: Boolean,
    threadPrivacyEnabled: Boolean,
    onOpenPost: () -> Unit,
    onOpenGallery: () -> Unit,
    onToggleSelector: () -> Unit,
    onCheckUpdates: () -> Unit,
    onOpenDrawer: () -> Unit,
    loadManually: suspend () -> Unit,
    scrollToNewRepliesOrBottom: suspend () -> Unit,
    closeCurrentThread: () -> Unit,
    canUndoClose: Boolean,
    onUndoClose: () -> Unit,
    launchStore: (String, String, suspend () -> Unit) -> Unit,
    snapshotState: MutableState<ClassicThreadSnapshot?>,
    undoRefreshSnapshotState: MutableState<ClassicThreadSnapshot?>,
    newReplyNoticeState: MutableState<ClassicNewReplyNotice?>,
    manualRefreshNoticeState: MutableState<ClassicManualRefreshNotice?>,
    errorState: MutableState<String?>,
    quoteStackState: MutableState<List<ToshiakiQuoteFrame>>,
    replyPopupPostsState: MutableState<List<ClassicPostSnapshot>>,
    searchBackDismissStagesState: MutableState<Int>,
    searchActiveState: MutableState<Boolean>,
    extractionMenuOpenState: MutableState<Boolean>,
    scrollDialogOpenState: MutableState<Boolean>,
    autoScrollingState: MutableState<Boolean>
): List<ToshiakiToolbarCommand> {
    var snapshot by snapshotState
    var undoRefreshSnapshot by undoRefreshSnapshotState
    var newReplyNotice by newReplyNoticeState
    var manualRefreshNotice by manualRefreshNoticeState
    var error by errorState
    var quoteStack by quoteStackState
    var replyPopupPosts by replyPopupPostsState
    var searchBackDismissStages by searchBackDismissStagesState
    var searchActive by searchActiveState
    var extractionMenuOpen by extractionMenuOpenState
    var scrollDialogOpen by scrollDialogOpenState
    var autoScrolling by autoScrollingState
    fun launchThreadStoreSafely(
        operation: String,
        userMessage: String = TOSHIAKI_THREAD_STORE_FAILURE_MESSAGE,
        @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit
    ) = launchStore(operation, userMessage, block)
    return listOf(
        ToshiakiToolbarCommand("post", toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, "post"), "書き込み", onClick = onOpenPost),
        ToshiakiToolbarCommand("reload", toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, "reload"), "リロード") { scope.launch { loadManually() } },
        ToshiakiToolbarCommand(
            "undo",
            toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, "undo"),
            "リロード前に戻す",
            onClick = undoRefreshSnapshot?.let {
                {
                    snapshot = it
                    undoRefreshSnapshot = null
                    newReplyNotice = null
                    manualRefreshNotice = null
                    error = "リロード前の表示に戻しました"
                }
            }
        ),
        ToshiakiToolbarCommand("search", toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, "search"), "レス検索") {
            quoteStack = emptyList()
            replyPopupPosts = emptyList()
            searchBackDismissStages = 2
            searchActive = true
        },
        ToshiakiToolbarCommand("top", toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, "top"), "ページ最上部へ") { scope.launch { listState.scrollToItem(0) } },
        ToshiakiToolbarCommand("page_up", toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, "page_up"), "1ページ上へ") {
            scope.launch { listState.animateScrollToItem((listState.firstVisibleItemIndex - 6).coerceAtLeast(0)) }
        },
        ToshiakiToolbarCommand("page_down", toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, "page_down"), "1ページ下へ") {
            scope.launch {
                val last = threadListLastIndex
                listState.animateScrollToItem((listState.firstVisibleItemIndex + 6).coerceAtMost(last))
            }
        },
        ToshiakiToolbarCommand("bottom", toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, "bottom"), "ページ最下部へ") {
            scope.launch {
                scrollToNewRepliesOrBottom()
            }
        },
        ToshiakiToolbarCommand("gallery", toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, "gallery"), "画像一覧", onClick = onOpenGallery),
        ToshiakiToolbarCommand(
            "tab",
            toshiakiToolbarArtwork(
                ClassicToolbarSurface.THREAD,
                "tab",
                selected = hasCompatTabToolbarUpdate(tabs)
            ),
            "タブ一覧",
            showUpdateBadge = hasCompatTabToolbarUpdate(tabs),
            onClick = onToggleSelector
        ),
        ToshiakiToolbarCommand("privacy", toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, "privacy"), "プライバシー") {
            launchThreadStoreSafely("thread privacy persistence") {
                store.savePreference(TOSHIAKI_COMMON_PRIVACY_STORAGE_KEY, if (threadPrivacyEnabled) "OFF" else "ON")
            }
        },
        ToshiakiToolbarCommand("extract", toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, "extract"), "レス抽出") { extractionMenuOpen = true },
        ToshiakiToolbarCommand(
            "bypass",
            toshiakiToolbarArtwork(
                ClassicToolbarSurface.THREAD,
                "bypass",
                selected = preferences[TOSHIAKI_CACHE_ENABLED_KEY] != "ON"
            ),
            "通信の軽量化"
        ) {
            val enabled = preferences[TOSHIAKI_CACHE_ENABLED_KEY] == "ON"
            val toggle = nextCompatCacheToggle(enabled)
            launchThreadStoreSafely("thread cache preference persistence") {
                store.savePreference(TOSHIAKI_CACHE_ENABLED_KEY, toggle.storedValue)
                error = toggle.message
            }
        },
        ToshiakiToolbarCommand("scroll", toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, "scroll"), "スクロールバー") {
            scrollDialogOpen = true
        },
        ToshiakiToolbarCommand("check", toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, "check"), "更新の確認") {
            error = "開いているスレの更新を確認しています"
            onCheckUpdates()
        },
        ToshiakiToolbarCommand("close", toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, "close"), "スレを閉じる") { closeCurrentThread() },
        ToshiakiToolbarCommand(
            "quickng",
            toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, "quickng", selected = threadNgEnabled),
            "NG切り替え",
            onClick = {
                launchThreadStoreSafely("thread NG preference persistence") {
                    store.savePreference(
                        classicPreferenceStorageKey("thread", "threadNg"),
                        if (threadNgEnabled) "OFF" else "ON"
                    )
                }
            }
        ),
        ToshiakiToolbarCommand("drawer", toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, "drawer"), "ドロワーを開く", onClick = onOpenDrawer),
        ToshiakiToolbarCommand(
            "autoscroll",
            toshiakiToolbarArtwork(
                ClassicToolbarSurface.THREAD,
                "autoscroll",
                selected = autoScrolling
            ),
            "オートスクロール",
            selected = autoScrolling
        ) {
            autoScrolling = !autoScrolling
        },
        // reference app 18-20: dimmed while nothing can come back; a tap then says so.
        ToshiakiToolbarCommand(
            CLASSIC_THREAD_RESTORE_CLOSED_KEY,
            toshiakiToolbarArtwork(ClassicToolbarSurface.THREAD, CLASSIC_THREAD_RESTORE_CLOSED_KEY),
            "閉じたスレを元に戻す",
            dimmed = !canUndoClose
        ) {
            if (canUndoClose) onUndoClose() else error = "元に戻せるスレはありません"
        }
    )
}

@Composable
@NonRestartableComposable
internal fun ToshiakiThreadOtherMenuDialog(
    route: ClassicOtherMenuRoute,
    tab: ClassicTab,
    ngRules: List<ClassicNgRule>,
    onOpenCommonNg: (() -> Unit)?,
    aiHiddenPostNos: Set<String>,
    preferences: Map<String, String>,
    store: ClassicStore,
    httpClient: FutachaHttp?,
    canUndoClose: Boolean,
    clipboard: com.valoser.futacha.shared.ui.PlainTextClipboard,
    openUrl: (String) -> Unit,
    openInBrowser: com.valoser.futacha.shared.ui.BrowserOpener,
    share: (String, String, String?) -> Unit,
    ownPostNos: Set<String>,
    saidaneExtractThreshold: Int,
    quoteExtractThreshold: Int,
    threadNgEnabled: Boolean,
    toolbarItems: List<ClassicToolbarItem>,
    listState: LazyListState,
    threadListLastIndex: Int,
    scope: CoroutineScope,
    onCheckUpdates: () -> Unit,
    onUndoClose: () -> Unit,
    saveCompatPage: (String) -> Unit,
    scrollToNewRepliesOrBottom: suspend () -> Unit,
    startReadAloud: () -> Unit,
    stopReadAloud: (String?) -> Unit,
    closeCurrentThread: () -> Unit,
    launchStore: (String, String, suspend () -> Unit) -> Unit,
    otherMenuRouteState: MutableState<ClassicOtherMenuRoute?>,
    managedNgKindsState: MutableState<Set<ClassicNgKind>?>,
    errorState: MutableState<String?>,
    snapshotState: MutableState<ClassicThreadSnapshot?>,
    quoteStackState: MutableState<List<ToshiakiQuoteFrame>>,
    replyPopupPostsState: MutableState<List<ClassicPostSnapshot>>,
    searchBackDismissStagesState: MutableState<Int>,
    searchActiveState: MutableState<Boolean>,
    extractionMenuOpenState: MutableState<Boolean>,
    extractionKeywordState: MutableState<String>,
    extractionKeywordOpenState: MutableState<Boolean>,
    readingAloudState: MutableState<Boolean>,
    autoScrollingState: MutableState<Boolean>,
    archiveSearchOpenState: MutableState<Boolean>
) {
    var otherMenuRoute by otherMenuRouteState
    var managedNgKinds by managedNgKindsState
    var error by errorState
    val snapshot by snapshotState
    var quoteStack by quoteStackState
    var replyPopupPosts by replyPopupPostsState
    var searchBackDismissStages by searchBackDismissStagesState
    var searchActive by searchActiveState
    var extractionMenuOpen by extractionMenuOpenState
    var extractionKeyword by extractionKeywordState
    var extractionKeywordOpen by extractionKeywordOpenState
    val readingAloud by readingAloudState
    var autoScrolling by autoScrollingState
    var archiveSearchOpen by archiveSearchOpenState
    fun launchThreadStoreSafely(
        operation: String,
        userMessage: String = TOSHIAKI_THREAD_STORE_FAILURE_MESSAGE,
        @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit
    ) = launchStore(operation, userMessage, block)
    val menuItems = classicThreadOtherMenu(
        route = route,
        ngEnabled = threadNgEnabled,
        canUndoClose = canUndoClose,
        ngCount = ngRules.count { it.scopeKey == tab.key || it.scopeKey == "*" } + aiHiddenPostNos.size,
        cacheEnabled = preferences[TOSHIAKI_CACHE_ENABLED_KEY] == "ON",
        mhtEnabled = true,
        activeToolbarKeys = classicToolbarKeysOutOfMenu(toolbarItems),
        commonNgEnabled = onOpenCommonNg != null
    )
    ToshiakiHierarchicalOtherMenuDialog(
        route = route,
        items = menuItems,
        onDismiss = { otherMenuRoute = null },
        onItem = { menuItem ->
            menuItem.childRoute?.let { child ->
                otherMenuRoute = child
                return@ToshiakiHierarchicalOtherMenuDialog
            }
            otherMenuRoute = null
            when (menuItem.key) {
                "save_html", "save_thumb", "save_all", "save_images_zip", "save_images_folder",
                "save_mht_thumb", "save_mht_all" ->
                    saveCompatPage(menuItem.key)
                "top" -> scope.launch { listState.scrollToItem(0) }
                "page_up" -> scope.launch {
                    listState.animateScrollToItem((listState.firstVisibleItemIndex - 6).coerceAtLeast(0))
                }
                "page_down" -> scope.launch {
                    listState.animateScrollToItem(
                        (listState.firstVisibleItemIndex + 6).coerceAtMost(threadListLastIndex)
                    )
                }
                "bottom" -> scope.launch {
                    scrollToNewRepliesOrBottom()
                }
                "ng_header" -> managedNgKinds = setOf(ClassicNgKind.THREAD_POST_NO, ClassicNgKind.THREAD_POSTER_ID)
                "ng_word" -> managedNgKinds = setOf(ClassicNgKind.THREAD_WORD)
                "ng_ignore" -> managedNgKinds = setOf(ClassicNgKind.THREAD_IGNORE)
                "ng_refuse" -> managedNgKinds = setOf(ClassicNgKind.THREAD_REFUSE)
                "ng_image" -> managedNgKinds = setOf(ClassicNgKind.THREAD_IMAGE)
                TOSHIAKI_COMMON_NG_MENU_KEY -> onOpenCommonNg?.invoke()
                "ng_image_phash" -> managedNgKinds = setOf(ClassicNgKind.THREAD_IMAGE_PHASH)
                "ng_toggle" -> launchThreadStoreSafely("thread NG preference persistence") {
                    store.savePreference(
                        classicPreferenceStorageKey("thread", "threadNg"),
                        if (threadNgEnabled) "OFF" else "ON"
                    )
                }
                "url_browser" -> openInBrowser(tab.originalUrl)
                "url_copy" -> {
                    clipboard.setText(tab.originalUrl) { error = "URLをコピーしました" }
                }
                "url_share" -> share(tab.originalUrl, "text/plain", null)
                "url_ftbucket" -> openUrl(buildCompatFtbucketUrl(tab.originalUrl))
                "url_forest" -> buildCompatForestUrl(tab.originalUrl)?.let(openUrl)
                    ?: run { error = "ふたばフォレストはmay板のスレだけ対応しています" }
                "url_futapo" -> buildCompatFutapoUrl(tab.originalUrl)?.let(openUrl)
                    ?: run { error = "ふたポのURLを作成できませんでした（may/img板のみ対応）" }
                "url_tsumamne" -> scope.launch {
                    registerCompatTsumanne(httpClient ?: run {
                        error = "通信機能を初期化できませんでした"
                        return@launch
                    }, tab.originalUrl, tab.title)
                        .onSuccess { openUrl(it); error = "つまんね。に登録しました" }
                        .onFailure { error = it.toCompatUserMessage("つまんね。への登録に失敗しました") }
                }
                "search" -> {
                    quoteStack = emptyList()
                    replyPopupPosts = emptyList()
                    searchBackDismissStages = 2
                    searchActive = true
                }
                "extract" -> extractionMenuOpen = true
                "extract_own_direct", "extract_own" -> openCompatExtraction(
                    scope,
                    ClassicExtractionKind.OWN,
                    "自分の書き込み",
                    snapshot,
                    tab,
                    ngRules,
                    ownPostNos,
                    saidaneExtractThreshold,
                    quoteExtractThreshold
                ) { frame -> quoteStack = quoteStack + frame }
                "extract_saidane" -> openCompatExtraction(
                    scope,
                    ClassicExtractionKind.MANY_SAIDANE,
                    "そうだねが多い",
                    snapshot,
                    tab,
                    ngRules,
                    ownPostNos,
                    saidaneExtractThreshold,
                    quoteExtractThreshold
                ) { frame -> quoteStack = quoteStack + frame }
                "extract_replies" -> openCompatExtraction(
                    scope,
                    ClassicExtractionKind.MANY_REPLIES,
                    "返信が多い",
                    snapshot,
                    tab,
                    ngRules,
                    ownPostNos,
                    saidaneExtractThreshold,
                    quoteExtractThreshold
                ) { frame -> quoteStack = quoteStack + frame }
                "extract_deleted" -> openCompatExtraction(
                    scope,
                    ClassicExtractionKind.DELETED,
                    "削除されたレス",
                    snapshot,
                    tab,
                    ngRules,
                    ownPostNos,
                    saidaneExtractThreshold,
                    quoteExtractThreshold
                ) { frame -> quoteStack = quoteStack + frame }
                "extract_url" -> openCompatExtraction(
                    scope,
                    ClassicExtractionKind.CONTAINS_URL,
                    "URLを含むレス",
                    snapshot,
                    tab,
                    ngRules,
                    ownPostNos,
                    saidaneExtractThreshold,
                    quoteExtractThreshold
                ) { frame -> quoteStack = quoteStack + frame }
                "extract_image" -> openCompatExtraction(
                    scope,
                    ClassicExtractionKind.HAS_IMAGE,
                    "画像レス",
                    snapshot,
                    tab,
                    ngRules,
                    ownPostNos,
                    saidaneExtractThreshold,
                    quoteExtractThreshold
                ) { frame -> quoteStack = quoteStack + frame }
                "extract_ng" -> openCompatExtraction(
                    scope,
                    ClassicExtractionKind.NG,
                    "NGにマッチしたレス (タップでdel、長押しで削除)",
                    snapshot,
                    tab,
                    ngRules,
                    ownPostNos,
                    saidaneExtractThreshold,
                    quoteExtractThreshold,
                    aiHiddenPostNos = aiHiddenPostNos
                ) { frame -> quoteStack = quoteStack + frame }
                "extract_keyword" -> {
                    extractionKeyword = ""
                    extractionKeywordOpen = true
                }
                "read_aloud" -> {
                    if (readingAloud) {
                        stopReadAloud("読み上げを停止しました")
                    } else {
                        startReadAloud()
                    }
                }
                "autoscroll" -> autoScrolling = !autoScrolling
                "cache" -> archiveSearchOpen = true
                "privacy" -> launchThreadStoreSafely("thread privacy persistence") {
                    val enabled = preferences.toshiakiPrivacyEnabled()
                    store.savePreference(TOSHIAKI_COMMON_PRIVACY_STORAGE_KEY, if (enabled) "OFF" else "ON")
                }
                "bypass" -> {
                    val enabled = preferences[TOSHIAKI_CACHE_ENABLED_KEY] == "ON"
                    val toggle = nextCompatCacheToggle(enabled)
                    launchThreadStoreSafely("thread cache preference persistence") {
                        store.savePreference(TOSHIAKI_CACHE_ENABLED_KEY, toggle.storedValue)
                        error = toggle.message
                    }
                }
                "check" -> {
                    error = "開いているスレの更新を確認しています"
                    onCheckUpdates()
                }
                "close" -> closeCurrentThread()
                CLASSIC_THREAD_RESTORE_CLOSED_KEY -> onUndoClose()
            }
        }
    )
}

@Composable
@NonRestartableComposable
internal fun ToshiakiThreadPostSelectionDialog(
    selection: ToshiakiPostSelectionState,
    clipboard: com.valoser.futacha.shared.ui.PlainTextClipboard,
    openUrl: (String) -> Unit,
    onOpenPostWithText: (String, com.valoser.futacha.shared.classic.ClassicOpeningTextPlacement) -> Unit,
    selectionStateHolder: MutableState<ToshiakiPostSelectionState?>,
    errorState: MutableState<String?>
) {
    var selectionState by selectionStateHolder
    var error by errorState
    ToshiakiPostSelectionDialog(
        state = selection,
        onStateChanged = { selectionState = it },
        onDismiss = { selectionState = null },
        onSearch = {
            val query = selection.candidates.mapIndexedNotNull { i, item -> item.value.takeIf { i in selection.selected } }.joinToString(" ")
            if (query.isNotBlank()) openUrl("https://www.google.com/search?q=${query.encodeURLParameter()}")
            selectionState = null
        },
        onOverwrite = {
            onOpenPostWithText(classicQuoteSelection(selection.candidates, selection.selected), com.valoser.futacha.shared.classic.ClassicOpeningTextPlacement.REPLACING_BY_THE_PERSONS_CHOICE)
            selectionState = null
        },
        onAppend = {
            onOpenPostWithText(classicQuoteSelection(selection.candidates, selection.selected), com.valoser.futacha.shared.classic.ClassicOpeningTextPlacement.AFTER_UNSENT_TEXT)
            selectionState = null
        },
        onCopy = {
            val text = if (selection.mode == ToshiakiPostSelectionMode.COPY) {
                selection.candidates.mapIndexedNotNull { i, item -> item.value.takeIf { i in selection.selected } }.joinToString("\n")
            } else classicQuoteSelection(selection.candidates, selection.selected)
            selectionState = null
            clipboard.setText(text) { error = "コピーしました" }
        }
    )
}

@Composable
@NonRestartableComposable
internal fun ToshiakiThreadExtractionDialogs(
    tab: ClassicTab,
    ngRules: List<ClassicNgRule>,
    aiHiddenPostNos: Set<String>,
    ownPostNos: Set<String>,
    saidaneExtractThreshold: Int,
    quoteExtractThreshold: Int,
    scope: CoroutineScope,
    extractionMenuOpenState: MutableState<Boolean>,
    extractionKeywordOpenState: MutableState<Boolean>,
    extractionKeywordState: MutableState<String>,
    snapshotState: MutableState<ClassicThreadSnapshot?>,
    quoteStackState: MutableState<List<ToshiakiQuoteFrame>>
) {
    var extractionMenuOpen by extractionMenuOpenState
    var extractionKeywordOpen by extractionKeywordOpenState
    var extractionKeyword by extractionKeywordState
    val snapshot by snapshotState
    var quoteStack by quoteStackState
    if (extractionMenuOpen) {
        ToshiakiExtractionMenuDialog(
            ngCount = ngRules.count { it.scopeKey == tab.key || it.scopeKey == "*" } + aiHiddenPostNos.size,
            onDismiss = { extractionMenuOpen = false },
            onKeyword = {
                extractionMenuOpen = false
                extractionKeyword = ""
                extractionKeywordOpen = true
            },
            onExtract = { kind, title ->
                extractionMenuOpen = false
                scope.launch {
                    val matches = withContext(AppDispatchers.parsing) {
                        extractCompatPosts(
                            posts = snapshot?.posts.orEmpty(),
                            kind = kind,
                            scopeKey = tab.key,
                            boardKey = tab.boardKey,
                            ngRules = ngRules,
                            ownPostNos = ownPostNos,
                            saidaneThreshold = saidaneExtractThreshold,
                            quoteThreshold = quoteExtractThreshold,
                            aiHiddenPostNos = aiHiddenPostNos
                        )
                    }
                    quoteStack = quoteStack + ToshiakiQuoteFrame(title, "extract:${kind.name}", matches)
                }
            }
        )
    }
    if (extractionKeywordOpen) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { extractionKeywordOpen = false },
            title = { Text("キーワード") },
            text = {
                TextField(
                    extractionKeyword,
                    { extractionKeyword = it },
                    singleLine = true,
                    modifier = Modifier.testTag("compat-thread-extraction-keyword")
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val keyword = extractionKeyword
                    extractionKeywordOpen = false
                    scope.launch {
                        val matches = withContext(AppDispatchers.parsing) {
                            extractCompatPosts(
                                posts = snapshot?.posts.orEmpty(),
                                kind = ClassicExtractionKind.KEYWORD,
                                scopeKey = tab.key,
                                keyword = keyword
                            )
                        }
                        quoteStack = quoteStack + ToshiakiQuoteFrame("キーワード: $keyword", "extract:keyword", matches)
                    }
                }) { Text("検索する") }
            },
            dismissButton = { TextButton(onClick = { extractionKeywordOpen = false }) { Text("キャンセル") } }
        ) }
    }
}

// Keep this state/effect outside the large thread composable. D8's release
// register allocation otherwise emitted an invalid continuation reference in
// ToshiakiThreadScreen, causing VerifyError before compatibility mode could open.
@Composable
internal fun rememberCompatThreadToolbarItems(
    tabKey: String,
    initialToolbarItems: List<ClassicToolbarItem>?,
    toolbarRefreshToken: Long,
    store: ClassicStore
): List<ClassicToolbarItem> {
    var items by remember(tabKey, initialToolbarItems) {
        mutableStateOf(
            initialToolbarItems
                ?: reconcileCompatToolbar(ClassicToolbarSurface.THREAD, emptyList())
        )
    }
    LaunchedEffect(toolbarRefreshToken, initialToolbarItems) {
        try {
            items = initialToolbarItems ?: store.loadToolbar(ClassicToolbarSurface.THREAD)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Logger.e("CompatibilityThread", "Failed to load thread toolbar", failure)
        }
    }
    return items
}
