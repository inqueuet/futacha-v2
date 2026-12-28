@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.resolveCompatQuotePosts
import com.valoser.futacha.shared.classic.classicMissingQuoteNotice
import com.valoser.futacha.shared.model.SavePhase
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SaveProgress
import com.valoser.futacha.shared.network.BoardUrlResolver
import com.valoser.futacha.shared.audio.TextSpeaker
import com.valoser.futacha.shared.service.RawHtmlSaveOptions
import com.valoser.futacha.shared.service.SingleMediaSaveService
import com.valoser.futacha.shared.service.ThreadSaveLimits
import com.valoser.futacha.shared.service.ThreadSaveService
import com.valoser.futacha.shared.service.runProtectedThreadSave
import com.valoser.futacha.shared.service.ImageZipSaveService
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.ui.board.buildManualThreadSaveStorageOptions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import com.valoser.futacha.shared.util.StateRef
import kotlinx.coroutines.flow.MutableStateFlow
import com.valoser.futacha.shared.classic.ClassicHeaderExtractionKind
import com.valoser.futacha.shared.classic.classicHeaderExtractionKinds
import com.valoser.futacha.shared.classic.classicPosterIdentity
import com.valoser.futacha.shared.classic.extractCompatHeaderPosts
import androidx.compose.foundation.lazy.LazyListState
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.classic.classicApuSmallMediaFileName
import com.valoser.futacha.shared.classic.classicApuSmallSourceUrl
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.runtime.State
import com.valoser.futacha.shared.classic.toThreadPage as compatSnapshotToThreadPage
import com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtSaveRequest
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import com.valoser.futacha.shared.classic.resolveCompatThreadBottomScrollIndex
import com.valoser.futacha.shared.util.Logger

internal fun sendToshiakiPostReport(
    post: ClassicPostSnapshot, alsoNg: Boolean,
    outlivingWork: ToshiakiThreadOutlivingWork,
    repository: BoardRepository?,
    store: ClassicStore,
    tab: ClassicTab,
) {

    outlivingWork.launch {
        if (alsoNg) {
            com.valoser.futacha.shared.ui.board.sendReportAndOptionalNg(true,
                send = {
                    checkNotNull(repository) { "通信機能を初期化できませんでした" }
                        .requestDeletion(tab.originalUrl, tab.threadNo, post.postNo, "110")
                },
                registerNg = { com.valoser.futacha.shared.ui.board.registerReportedPostNg(store, tab.key, post.postNo) })
                .let(outlivingWork::report)
            return@launch
        }
        if (repository == null) outlivingWork.report("通信機能を初期化できませんでした")
        else runSuspendCatchingPreservingCancellation {
            repository.requestDeletion(tab.originalUrl, tab.threadNo, post.postNo, "110")
        }
            .onSuccess {
                outlivingWork.report("送信しました")
            }
            .onFailure {
                outlivingWork.report(it.toCompatUserMessage(
                    "削除依頼を送信できませんでした"
                ))
            }
    }

}

internal fun searchToshiakiAscii2d(
    post: ClassicPostSnapshot,
    dialogs: ToshiakiThreadDialogState,
    opening: ToshiakiThreadOpeningState,
    httpClient: FutachaHttp?,
    preferences: Map<String, String>,
    scope: CoroutineScope,
) {
    opening.imageSearches.stop()
    var ascii2dRegisterPost by dialogs.ascii2dRegisterPostState
    var ascii2dRegistrationUrl by dialogs.ascii2dRegistrationUrlState
    var error by opening.errorState

    val mediaUrl = resolveCompatViewerMediaUrl(post)
    if (mediaUrl == null || !isCompatImageSearchableMediaUrl(mediaUrl, allowGif = false)) {
        error = "GIF・WebM・MP4は検索できません"
        return
    }
    val client = httpClient
    if (client == null) {
        error = "二次元画像検索を初期化できませんでした"
        return
    }
    if (!isCompatAscii2dRegistered(preferences)) {
        ascii2dRegistrationUrl = preferences[TOSHIAKI_ASCII2D_ENDPOINT_KEY]
            ?.trim()
            .orEmpty()
        ascii2dRegisterPost = post
        return
    }
    val endpoint = toshiakiAscii2dEndpoint(preferences)
    if (!isValidCompatAscii2dEndpoint(endpoint)) {
        ascii2dRegistrationUrl = preferences[TOSHIAKI_ASCII2D_ENDPOINT_KEY]
            ?.trim()
            .orEmpty()
        ascii2dRegisterPost = post
        return
    }
    searchToshiakiAscii2dImage(endpoint, mediaUrl, client, opening.imageSearches, scope) { error = it }
}

internal fun toshiakiSearchGoogle(
    post: ClassicPostSnapshot, mode: ToshiakiGoogleImageSearchMode,
    httpClient: FutachaHttp?,
    opening: ToshiakiThreadOpeningState,
    scope: CoroutineScope,
) {
    var error by opening.errorState
    searchToshiakiGoogleImage(mode, resolveCompatViewerMediaUrl(post), httpClient, opening.imageSearches, scope) { error = it }
}

internal fun searchToshiakiFileTarget(
    post: ClassicPostSnapshot, target: ToshiakiImageSearchTarget,
    opening: ToshiakiThreadOpeningState,
    httpClient: FutachaHttp?,
    scope: CoroutineScope,
) {
    var error by opening.errorState
    searchToshiakiFileTargetImage(target, resolveCompatViewerMediaUrl(post), httpClient, opening.imageSearches, scope) { error = it }
}

internal fun toshiakiSaveCompatPageNow(
    mode: String, selectedLocation: SaveLocation?,
    auxiliaryPageSaveProgressFlow: MutableStateFlow<SaveProgress?>,
    fileSystem: FileSystem?,
    httpClient: FutachaHttp?,
    imageZipSaver: ImageZipSaveService?,
    longRunningScope: com.valoser.futacha.shared.ui.LastingWork,
    mediaSaver: SingleMediaSaveService?,
    onSaveNotice: (String) -> Unit,
    opening: ToshiakiThreadOpeningState,
    pageSave: ToshiakiPageSaveState,
    pageSaver: ThreadSaveService?,
    pageSaves: ToshiakiPageSaves,
    tab: ClassicTab,
) {

    saveToshiakiPageNow(
        mode = mode,
        selectedLocation = selectedLocation,
        auxiliaryPageSaveProgressFlow = auxiliaryPageSaveProgressFlow,
        opening = opening,
        fileSystem = fileSystem,
        httpClient = httpClient,
        imageZipSaver = imageZipSaver,
        longRunningScope = longRunningScope,
        mediaSaver = mediaSaver,
        onSaveNotice = onSaveNotice,
        pageSave = pageSave,
        pageSaver = pageSaver,
        pageSaves = pageSaves,
        tab = tab,
    )

}

internal fun toshiakiSaveCompatPage(
    mode: String,
    fileSystem: FileSystem?,
    httpClient: FutachaHttp?,
    opening: ToshiakiThreadOpeningState,
    pageSave: ToshiakiPageSaveState,
    saveCompatPageNowFn: (String, SaveLocation?) -> Unit,
    savingPage: Boolean,
    tab: ClassicTab,
    withSaveDestination: ((SaveLocation?) -> Unit) -> Unit,
) {
    fun saveCompatPageNow(mode: String, selectedLocation: SaveLocation?): Unit = saveCompatPageNowFn(mode, selectedLocation)

    saveToshiakiPage(
        mode = mode,
        opening = opening,
        fileSystem = fileSystem,
        httpClient = httpClient,
        pageSave = pageSave,
        saveCompatPageNow = ::saveCompatPageNow,
        savingPage = savingPage,
        tab = tab,
        withSaveDestination = withSaveDestination,
    )

}

internal fun startToshiakiReadAloud(
    startPostIndex: Int,
    ensureTextSpeaker: () -> TextSpeaker,
    opening: ToshiakiThreadOpeningState,
    loadFn: suspend (Boolean, Boolean, Boolean) -> Unit,
    readAloud: ToshiakiReadAloudState,
    scope: CoroutineScope,
    textSpeakerRef: StateRef<TextSpeaker?>,
) {
    var error by opening.errorState
    suspend fun load(manual: Boolean, refreshOnActivation: Boolean = false, bypassCache: Boolean = false) = loadFn(manual, refreshOnActivation, bypassCache)
    var readAloudCharacterOffset by readAloud.readAloudCharacterOffsetState
    var readAloudCursor by readAloud.readAloudCursorState
    var readAloudDialogOpen by readAloud.readAloudDialogOpenState
    var readAloudDisplayPost by readAloud.readAloudDisplayPostState
    var readAloudJob by readAloud.readAloudJobState
    var readAloudPausedAtEnd by readAloud.readAloudPausedAtEndState
    var readAloudStatus by readAloud.readAloudStatusState
    var readAloudThreadGone by readAloud.readAloudThreadGoneState
    var readingAloud by readAloud.readingAloudState
    var snapshot by opening.snapshotState
    var speechSnapshot by opening.speechSnapshotState
    var textSpeaker by textSpeakerRef

    // readingAloud only becomes true after prepare(); the job covers that gap.
    if (readingAloud || readAloudJob?.isActive == true) return
    val resumeAtEnd = readAloudPausedAtEnd
    readAloudPausedAtEnd = false
    val resolvedStartIndex = resolveCompatReadAloudStartIndex(
        requestedIndex = startPostIndex,
        postCount = speechSnapshot.posts.size,
        keepWaitingAtEnd = resumeAtEnd
    )
    if (resolvedStartIndex != readAloudCursor) readAloudCharacterOffset = 0
    readAloudCursor = resolvedStartIndex
    readAloudDisplayPost = null
    readAloudStatus = "読み上げを準備中"
    readAloudDialogOpen = true
    // Started lazily so the job is the current one before any of its code runs.
    val job = scope.launch(start = CoroutineStart.LAZY) {
        val thisJob = coroutineContext[Job]
        val initialSpeechSnapshot = speechSnapshot
        val hasText = withContext(AppDispatchers.textAnnotation) {
            initialSpeechSnapshot.visibleByNo.values.any { post ->
                !post.isContentRedacted && toshiakiReadAloudText(post).isNotBlank()
            }
        }
        if (!hasText) {
            error = "読み上げ対象がありません"
            readAloudStatus = "読み上げ対象がありません"
            if (readAloudJob === thisJob) readAloudJob = null
            return@launch
        }
        val speaker = ensureTextSpeaker()
        try {
            // The reference app starts its response cursor only after the
            // platform speech engine reports successful initialization.
            speaker.prepare()
            readingAloud = true
            while (isActive && readingAloud) {
                // Advance only over a snapshot whose display filtering has completed.
                // A newly fetched response must not be skipped while its NG check is pending.
                // Nor is one read that a rule, a report or a picture found since has hidden: a list made from older ones waits.
                val currentSpeechSnapshot = opening.hiding.awaitSpeech { speechSnapshot }
                val currentPosts = currentSpeechSnapshot.posts
                val displayedPosts = currentSpeechSnapshot.visibleByNo
                if (currentPosts.size < readAloudCursor) {
                    readAloudCursor = 0
                    readAloudCharacterOffset = 0
                }
                while (readAloudCursor < currentPosts.size &&
                    displayedPosts[currentPosts[readAloudCursor].postNo]?.let { !it.isContentRedacted } != true
                ) {
                    readAloudCursor++
                    readAloudCharacterOffset = 0
                }
                readAloudDisplayPost = currentPosts.getOrNull(readAloudCursor)?.let { displayedPosts[it.postNo] }
                readAloudStatus = null
                // With look-alike picture rules, one post is asked about at a time: a post whose picture is not judged in
                // time, or cannot be, is left out.
                val askEach = opening.hiding.hasPictureRules
                val reading = currentPosts.getOrNull(readAloudCursor)
                if (askEach && reading != null && !opening.hiding.mayBeRead(reading.postNo)) {
                    if (opening.hiding.speechNow(speechSnapshot) === currentSpeechSnapshot) {
                        readAloudCursor++
                        readAloudCharacterOffset = 0
                    }
                    continue
                }
                val batch = withContext(AppDispatchers.textAnnotation) {
                    buildCompatReadAloudBatch(
                        posts = if (askEach && reading != null) currentPosts.subList(0, readAloudCursor + 1) else currentPosts,
                        startPostIndex = readAloudCursor,
                        startCharacterOffset = readAloudCharacterOffset,
                        visiblePostsByNo = displayedPosts
                    )
                }
                // Filtering can finish while text is built on a worker. Rebuild against
                // the latest displayed list before queueing any newly hidden body.
                if (opening.hiding.speechNow(speechSnapshot) !== currentSpeechSnapshot) continue
                if (batch.text.isNotBlank()) {
                    // The next posts, so ずんだもん makes them while this one is spoken: as far as they are known to be shown.
                    val aheadUntil = if (!askEach) currentPosts.size else batch.nextPostIndex + currentPosts.asSequence()
                        .drop(batch.nextPostIndex).take(com.valoser.futacha.shared.ui.board.thread.READ_ALOUD_POSTS_AHEAD)
                        .takeWhile { opening.hiding.mayBeReadNow(it.postNo) }.count()
                    speaker.hintNextTexts(withContext(AppDispatchers.textAnnotation) {
                        buildToshiakiReadAloudAhead(
                            posts = currentPosts.subList(0, aheadUntil.coerceIn(0, currentPosts.size)),
                            startPostIndex = batch.nextPostIndex,
                            startCharacterOffset = batch.nextCharacterOffset,
                            limit = com.valoser.futacha.shared.ui.board.thread.READ_ALOUD_POSTS_AHEAD,
                            visiblePostsByNo = displayedPosts
                        )
                    })
                    // Making the hint suspends too: what the list hid meanwhile is not spoken.
                    if (opening.hiding.speechNow(speechSnapshot) !== currentSpeechSnapshot) continue
                    speaker.speak(batch.text)
                }
                readAloudCursor = batch.nextPostIndex
                readAloudCharacterOffset = batch.nextCharacterOffset
                if (!isActive || !readingAloud) break

                // Drain the current snapshot in bounded utterances before
                // polling the network for newer replies.
                if (readAloudCursor < currentPosts.size) continue

                // Keep the old app's hands-free behavior: after the last
                // spoken reply, poll the live thread for new responses.
                readAloudDisplayPost = null
                readAloudStatus = "リロード中"
                load(manual = true, bypassCache = true)
                if (readAloudThreadGone) {
                    val stoppedMessage = "スレッドが落ちています"
                    error = stoppedMessage
                    readAloudStatus = stoppedMessage
                    break
                }
                // Whether the reload brought new replies is read from the loaded snapshot: the speech snapshot is
                // replaced by another effect and still held the old count here, so every reload waited 30 s
                // before reading what had arrived (audit2 S17B-03). With new replies, wait (bounded) for the
                // display filtering to hand them over instead of reloading again.
                if (toshiakiReadAloudReloadBroughtNewPosts(snapshot?.posts?.size ?: 0, readAloudCursor)) {
                    withTimeoutOrNull(TOSHIAKI_READ_ALOUD_FILTER_WAIT_MILLIS) {
                        snapshotFlow { speechSnapshot.posts.size }.first { it > readAloudCursor }
                    }
                } else {
                    for (remainingSeconds in 30 downTo 5 step 5) {
                        readAloudStatus = toshiakiReadAloudReloadTimer(remainingSeconds)
                        delay(TOSHIAKI_READ_ALOUD_TIMER_TICK_MILLIS)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            // A stopped/replaced job's killed utterance is not a user-visible failure
            // (on desktop it looked like "日本語の読み上げが使えません").
            if (isActive && readAloudJob === thisJob) {
                error = failure.toCompatUserMessage("読み上げできませんでした")
                readAloudStatus = error
            }
        } finally {
            // Next/previous starts a new job before this one unwinds; only the
            // current job may clear the shared state.
            if (readAloudJob === thisJob) {
                readingAloud = false
                readAloudJob = null
                // Ended on its own (dead thread, failure): release the audio
                // session so other apps' audio resumes (N4-4).
                textSpeaker?.stop()
            }
        }
    }
    readAloudJob = job
    job.start()

}

internal fun seekToshiakiReadAloudCursor(
    index: Int, autoPlay: Boolean,
    cancelReadAloudFn: (String?, Boolean) -> Unit,
    listState: LazyListState,
    readAloud: ToshiakiReadAloudState,
    scope: CoroutineScope,
    opening: ToshiakiThreadOpeningState,
    startReadAloudFn: (Int) -> Unit,
    threadHeaderCount: Int,
    visibleReadAloudIndex: () -> Int,
) {
    var readAloudCharacterOffset by readAloud.readAloudCharacterOffsetState
    var readAloudCursor by readAloud.readAloudCursorState
    var readAloudDialogOpen by readAloud.readAloudDialogOpenState
    var readAloudDisplayPost by readAloud.readAloudDisplayPostState
    var readAloudPausedAtEnd by readAloud.readAloudPausedAtEndState
    var readAloudStatus by readAloud.readAloudStatusState
    var speechSnapshot by opening.speechSnapshotState
    var visiblePosts by opening.visiblePostsState
    fun cancelReadAloud(message: String?, keepModel: Boolean): Unit = cancelReadAloudFn(message, keepModel)
    fun startReadAloud(startPostIndex: Int = if (readAloudCursor < 0) visibleReadAloudIndex() else readAloudCursor): Unit = startReadAloudFn(startPostIndex)

    val postCount = speechSnapshot.posts.size
    val target = index.coerceIn(0, (postCount - 1).coerceAtLeast(0))
    cancelReadAloud(null, keepModel = autoPlay)
    readAloudPausedAtEnd = false
    readAloudCursor = target
    readAloudCharacterOffset = 0
    val targetPost = speechSnapshot.posts.getOrNull(target)?.let { speechSnapshot.visibleByNo[it.postNo] }
    val renderedIndex = targetPost?.let { post ->
        visiblePosts.indexOfFirst { it.postNo == post.postNo }.takeIf { it >= 0 }
            ?: visiblePosts.indexOfFirst { it.position >= post.position }.takeIf { it >= 0 }
            ?: visiblePosts.lastIndex.takeIf { it >= 0 }
    }
    if (renderedIndex != null) scope.launch { listState.animateScrollToItem(renderedIndex + threadHeaderCount) }
    if (autoPlay) startReadAloud(target) else {
        readAloudDisplayPost = targetPost
        readAloudDialogOpen = true
        readAloudStatus = "一時停止中"
    }

}

internal fun toshiakiBuildCurrentScrollAnchor(
    posts: List<ClassicPostSnapshot>, currentSnapshot: ClassicThreadSnapshot?,
    listState: LazyListState,
    tab: ClassicTab,
): ScrollAnchor {

    val headerCount = if (toshiakiThreadNoticeForDisplay(currentSnapshot?.deletedNotice) != null) 1 else 0
    return buildCompatThreadScrollAnchor(
        firstVisibleItemIndex = listState.firstVisibleItemIndex,
        firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
        headerCount = headerCount,
        postNoAt = { index -> posts.getOrNull(index)?.postNo },
        snapshotRevision = currentSnapshot?.revision ?: tab.snapshotRevision
    )

}

internal suspend fun toshiakiPersistScrollAnchor(
    anchor: ScrollAnchor,
    store: ClassicStore,
    tab: ClassicTab,
) {

    // The host can dispose the composition before its test/application
    // lifecycle closes the compatibility store.  Scroll persistence is
    // best-effort at that point; it must never turn teardown into an
    // uncaught coroutine exception.
    try {
        store.updateScrollAnchor(tab.key, anchor)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        Logger.e("CompatibilityThread", "Failed to persist scroll anchor", failure)
    }

}

internal fun persistToshiakiScrollAndSelect(
    target: ClassicTab,
    buildCurrentScrollAnchor: (List<ClassicPostSnapshot>, ClassicThreadSnapshot?) -> ScrollAnchor,
    onSelectTab: (ClassicTab) -> Unit,
    persistScrollAnchor: suspend (ScrollAnchor) -> Unit,
    scope: CoroutineScope,
    viewerPosts: ToshiakiThreadViewerPostsState,
    opening: ToshiakiThreadOpeningState,
) {
    var scrollRestoreCompleted by viewerPosts.scrollRestoreCompletedState
    var snapshot by opening.snapshotState
    var visiblePosts by opening.visiblePostsState

    val hasCurrentPosition = scrollRestoreCompleted && visiblePosts.isNotEmpty()
    val anchor = if (hasCurrentPosition) {
        buildCurrentScrollAnchor(visiblePosts, snapshot)
    } else {
        target.scrollAnchor
    }
    scope.launch {
        if (hasCurrentPosition) {
            persistScrollAnchor(anchor)
        }
        // The source anchor belongs to the source tab only. Passing it
        // through target.copy() made every adjacent tab inherit the
        // position of the tab being left (often (0, 0)). The target
        // already carries its own persisted anchor.
        onSelectTab(target)
    }

}

internal fun settleToshiakiPagerSwipe(
    finalGestureOffset: Float,
    latestNextTab: State<ClassicTab?>,
    latestPreviousTab: State<ClassicTab?>,
    pager: ToshiakiThreadPagerState,
    pagerOffset: Animatable<Float, AnimationVector1D>,
    persistCurrentScrollAndSelect: (ClassicTab) -> Unit,
    scope: CoroutineScope,
) {
    var pagerDragUpdateJob by pager.pagerDragUpdateJobState
    var pagerWidthPx by pager.pagerWidthPxState

    val width = pagerWidthPx.toFloat().coerceAtLeast(1f)
    val offset = finalGestureOffset
    val target = when {
        offset <= -width * 0.25f -> latestNextTab.value
        offset >= width * 0.25f -> latestPreviousTab.value
        else -> null
    }
    scope.launch {
        pagerDragUpdateJob?.cancel()
        pagerDragUpdateJob = null
        pagerOffset.snapTo(offset)
        if (target != null) {
            pagerOffset.animateTo(
                if (offset < 0f) -width else width,
                animationSpec = tween(180)
            )
            // Keep the outgoing page off-screen until the selected tab is
            // replaced. Resetting this page to zero first paints the old
            // thread in the centre for a frame and causes the visible jerk
            // at the end of a successful horizontal swipe.
            persistCurrentScrollAndSelect(target)
        } else {
            pagerOffset.animateTo(0f, animationSpec = tween(180))
        }
    }

}

internal fun toshiakiLaunchThreadViewer(
    index: Int, mediaIdentity: String,
    listState: LazyListState,
    onOpenViewer: (Int, String?) -> Unit,
    opening: ToshiakiThreadOpeningState,
    persistScrollAnchorFn: suspend (ScrollAnchor) -> Unit,
    scope: CoroutineScope,
    tab: ClassicTab,
    threadHeaderCount: Int,
) {
    suspend fun persistScrollAnchor(anchor: ScrollAnchor): Unit = persistScrollAnchorFn(anchor)

    launchToshiakiThreadViewer(
        index = index,
        mediaIdentity = mediaIdentity,
        listState = listState,
        onOpenViewer = onOpenViewer,
        persistScrollAnchorFn = ::persistScrollAnchor,
        scope = scope,
        opening = opening,
        tab = tab,
        threadHeaderCount = threadHeaderCount,
    )

}

internal fun toshiakiOpenViewerFromMediaUrl(
    url: String, fallbackPost: ClassicPostSnapshot,
    launchThreadViewerFn: (Int, String) -> Unit,
    listState: LazyListState,
    onOpenSingleViewer: (String, String, Int) -> Unit,
    openViewerFromThreadFn: (ClassicPostSnapshot) -> Boolean,
    opening: ToshiakiThreadOpeningState,
    persistScrollAnchorFn: suspend (ScrollAnchor) -> Unit,
    scope: CoroutineScope,
    tab: ClassicTab,
    threadHeaderCount: Int,
    threadUpsThumbMethod: String,
    viewerPosts: ToshiakiThreadViewerPostsState,
): Boolean {
    fun launchThreadViewer(index: Int, mediaIdentity: String): Unit = launchThreadViewerFn(index, mediaIdentity)
    fun openViewerFromThread(post: ClassicPostSnapshot): Boolean = openViewerFromThreadFn(post)
    suspend fun persistScrollAnchor(anchor: ScrollAnchor): Unit = persistScrollAnchorFn(anchor)

    return openToshiakiViewerFromMediaUrl(
        url = url,
        fallbackPost = fallbackPost,
        launchThreadViewer = ::launchThreadViewer,
        listState = listState,
        onOpenSingleViewer = onOpenSingleViewer,
        openViewerFromThread = ::openViewerFromThread,
        persistScrollAnchorFn = ::persistScrollAnchor,
        scope = scope,
        opening = opening,
        tab = tab,
        threadHeaderCount = threadHeaderCount,
        threadUpsThumbMethod = threadUpsThumbMethod,
        viewerPosts = viewerPosts,
    )

}

internal suspend fun toshiakiScrollToNewRepliesOrBottom(
    listState: LazyListState,
    opening: ToshiakiThreadOpeningState,
    threadFooterLabel: String?,
    threadHeaderCount: Int,
    threadListLastIndex: Int,
) {
    var newReplyNotice by opening.newReplyNoticeState
    var visiblePosts by opening.visiblePostsState

    if (visiblePosts.isNotEmpty() || threadFooterLabel != null) {
        listState.scrollToItem(
            // The resolver works in post-index space; the notice header shifts the list by one.
            resolveCompatThreadBottomScrollIndex(
                visiblePosts = visiblePosts,
                newReplyNotice = newReplyNotice,
                firstVisibleItemIndex = listState.firstVisibleItemIndex - threadHeaderCount,
                lastItemIndex = threadListLastIndex - threadHeaderCount
            ) + threadHeaderCount
        )
    }

}

internal fun openToshiakiQuotePopup(
    sourcePosition: Int, query: String,
    opening: ToshiakiThreadOpeningState,
    quotePopupAnchorY: (Int) -> Int,
    dialogs: ToshiakiThreadDialogState,
    scope: CoroutineScope,
) {
    var error by opening.errorState
    var replyPopupAnchorY by dialogs.replyPopupAnchorYState
    var replyPopupPosts by dialogs.replyPopupPostsState
    var snapshot by opening.snapshotState
    var visiblePosts by opening.visiblePostsState

    val allPosts = snapshot?.posts.orEmpty()
    if (query.startsWith("related:")) {
        // Read the tapped row's position now: the popup must open next to it, not at the last anchor.
        val relatedAnchorY = quotePopupAnchorY(sourcePosition)
        scope.launch {
            val matches = withContext(AppDispatchers.parsing) {
                relatedCompatPostsIndexed(query.removePrefix("related:"), visiblePosts.sortedBy { it.position })
            }
            replyPopupAnchorY = relatedAnchorY
            replyPopupPosts = matches
        }
        return
    }
    fun showReplyPopup(post: ClassicPostSnapshot) {
        // Reply text links in the reference app select the newest preceding match and
        // show it in a PopupWindow.  Header extraction remains list-based.
        val anchorY = quotePopupAnchorY(sourcePosition)
        // PopupWindow is a separate Android window. If it is created while
        // the quote link's pointer/semantics click is still being dispatched,
        // a focusable popup can interpret that same click as an outside tap
        // and dismiss itself immediately. Yield one frame before installing
        // the popup state so the triggering click has completed.
        scope.launch {
            yield()
            replyPopupAnchorY = anchorY
            replyPopupPosts = listOf(post)
        }
    }
    // The overwhelmingly common form is a direct numeric reference. Resolve
    // it without launching a worker so the popup remains touch-immediate on
    // ordinary threads; complex ID/IP/header extraction stays off-main below.
    val numericTarget = query.trim()
        .removePrefix(">>")
        .removePrefix("no:")
        .takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        val directMatch = numericTarget?.let { no -> allPosts.firstOrNull { it.postNo == no } }
    if (directMatch != null) {
        showReplyPopup(directMatch)
        return
    }
    scope.launch {
        val matches = withContext(AppDispatchers.parsing) {
            resolveCompatQuotePosts(allPosts, sourcePosition, query).ifEmpty {
                // Older cached snapshots could carry a one-based position while
                // the current resolver uses zero-based positions. Numeric >>No
                // references are unambiguous, so keep them tappable in that case.
                query.removePrefix("no:").trim().takeIf { it.all(Char::isDigit) }
                    ?.let { no -> allPosts.firstOrNull { it.postNo == no } }
                    ?.let(::listOf)
                    .orEmpty()
            }
        }
        if (matches.isEmpty()) {
            classicMissingQuoteNotice()?.let { error = it }
        } else {
            showReplyPopup(matches.first())
        }
    }

}

internal fun openToshiakiHeaderExtraction(
    post: ClassicPostSnapshot, kind: ClassicHeaderExtractionKind,
    opening: ToshiakiThreadOpeningState,
    dialogs: ToshiakiThreadDialogState,
    scope: CoroutineScope,
) {
    var error by opening.errorState
    var quoteStack by dialogs.quoteStackState
    var snapshot by opening.snapshotState

    scope.launch {
        val matches = withContext(AppDispatchers.parsing) {
            extractCompatHeaderPosts(snapshot?.posts.orEmpty(), post, kind)
        }
        if (matches.isEmpty()) {
            error = "抽出するレスが見つかりません"
            return@launch
        }
        val title = when (kind) {
            ClassicHeaderExtractionKind.QUOTE -> "返信レス No.${post.postNo}"
            ClassicHeaderExtractionKind.ID,
            ClassicHeaderExtractionKind.IP -> classicPosterIdentity(post)?.display ?: kind.name
        }
        quoteStack = quoteStack + ToshiakiQuoteFrame(title, "header:${kind.name}:${post.postNo}", matches)
    }

}

internal fun handleToshiakiHeaderLongClick(
    post: ClassicPostSnapshot,
    opening: ToshiakiThreadOpeningState,
    dialogs: ToshiakiThreadDialogState,
    openHeaderExtraction: (ClassicPostSnapshot, ClassicHeaderExtractionKind) -> Unit,
    scope: CoroutineScope,
) {
    var error by opening.errorState
    var headerExtractionKinds by dialogs.headerExtractionKindsState
    var headerExtractionPost by dialogs.headerExtractionPostState
    var snapshot by opening.snapshotState

    scope.launch {
        val kinds = withContext(AppDispatchers.parsing) {
            classicHeaderExtractionKinds(post, snapshot?.posts.orEmpty())
        }
        when (kinds.size) {
            0 -> error = "抽出する要素が見つかりません"
            1 -> openHeaderExtraction(post, kinds.single())
            else -> {
                headerExtractionKinds = kinds
                headerExtractionPost = post
            }
        }
    }

}

@Composable
internal fun toshiakiThreadCommandList(
    readAloud: ToshiakiReadAloudState,
    canUndoClose: Boolean,
    closeCurrentThreadFn: () -> Unit,
    opening: ToshiakiThreadOpeningState,
    dialogs: ToshiakiThreadDialogState,
    launchThreadStoreSafelyFn: (String, String, suspend () -> Unit) -> Unit,
    listState: LazyListState,
    loadFn: suspend (Boolean, Boolean, Boolean) -> Unit,
    onCheckUpdates: () -> Unit,
    onOpenDrawer: () -> Unit,
    onOpenGallery: () -> Unit,
    onOpenPost: () -> Unit,
    onToggleSelector: () -> Unit,
    onUndoClose: () -> Unit,
    preferences: Map<String, String>,
    scope: CoroutineScope,
    scrollToNewRepliesOrBottomFn: suspend () -> Unit,
    searchActiveState: MutableState<Boolean>,
    searchBackDismissStagesState: MutableIntState,
    store: ClassicStore,
    tabs: List<ClassicTab>,
    threadListLastIndex: Int,
    threadNgEnabled: Boolean,
    threadPrivacyEnabled: Boolean,
) = run {
    val autoScrollingState = readAloud.autoScrollingState
    val errorState = opening.errorState
    val extractionMenuOpenState = dialogs.extractionMenuOpenState
    val manualRefreshNoticeState = opening.manualRefreshNoticeState
    val newReplyNoticeState = opening.newReplyNoticeState
    val quoteStackState = dialogs.quoteStackState
    val replyPopupPostsState = dialogs.replyPopupPostsState
    val scrollDialogOpenState = dialogs.scrollDialogOpenState
    val snapshotState = opening.snapshotState
    val undoRefreshSnapshotState = opening.undoRefreshSnapshotState
    fun closeCurrentThread(): Unit = closeCurrentThreadFn()
    suspend fun scrollToNewRepliesOrBottom(): Unit = scrollToNewRepliesOrBottomFn()
    fun launchThreadStoreSafely(operation: String, userMessage: String = TOSHIAKI_THREAD_STORE_FAILURE_MESSAGE, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit): Unit = launchThreadStoreSafelyFn(operation, userMessage, block)
    suspend fun load(manual: Boolean, refreshOnActivation: Boolean = false, bypassCache: Boolean = false): Unit = loadFn(manual, refreshOnActivation, bypassCache)
    toshiakiThreadToolbarCommands(
        tabs = tabs,
        preferences = preferences,
        store = store,
        scope = scope,
        listState = listState,
        threadListLastIndex = threadListLastIndex,
        threadNgEnabled = threadNgEnabled,
        threadPrivacyEnabled = threadPrivacyEnabled,
        onOpenPost = onOpenPost,
        onOpenGallery = onOpenGallery,
        onToggleSelector = onToggleSelector,
        onCheckUpdates = onCheckUpdates,
        onOpenDrawer = onOpenDrawer,
        loadManually = { load(manual = true) },
        scrollToNewRepliesOrBottom = ::scrollToNewRepliesOrBottom,
        closeCurrentThread = ::closeCurrentThread,
        canUndoClose = canUndoClose,
        onUndoClose = onUndoClose,
        launchStore = ::launchThreadStoreSafely,
        snapshotState = snapshotState,
        undoRefreshSnapshotState = undoRefreshSnapshotState,
        newReplyNoticeState = newReplyNoticeState,
        manualRefreshNoticeState = manualRefreshNoticeState,
        errorState = errorState,
        quoteStackState = quoteStackState,
        replyPopupPostsState = replyPopupPostsState,
        searchBackDismissStagesState = searchBackDismissStagesState,
        searchActiveState = searchActiveState,
        extractionMenuOpenState = extractionMenuOpenState,
        scrollDialogOpenState = scrollDialogOpenState,
        autoScrollingState = autoScrollingState
    )
}

internal fun openToshiakiViewerFromMediaUrl(
    url: String, fallbackPost: ClassicPostSnapshot,
    launchThreadViewer: (Int, String) -> Unit,
    listState: LazyListState,
    onOpenSingleViewer: (String, String, Int) -> Unit,
    openViewerFromThread: (ClassicPostSnapshot) -> Boolean,
    persistScrollAnchorFn: suspend (ScrollAnchor) -> Unit,
    scope: CoroutineScope,
    opening: ToshiakiThreadOpeningState,
    tab: ClassicTab,
    threadHeaderCount: Int,
    threadUpsThumbMethod: String,
    viewerPosts: ToshiakiThreadViewerPostsState,
): Boolean {
    var snapshot by opening.snapshotState
    var viewerMediaPosts by viewerPosts.viewerMediaPostsState
    var visiblePosts by opening.visiblePostsState
    suspend fun persistScrollAnchor(anchor: ScrollAnchor): Unit = persistScrollAnchorFn(anchor)

    val index = toshiakiViewerMediaIndex(viewerMediaPosts, url, fallbackPost.postNo)
    if (index >= 0) {
        val candidate = viewerMediaPosts[index]
        launchThreadViewer(index, toshiakiMediaIdentity(candidate))
        return true
    }
    if (!toshiakiApuSmallGalleryEnabled(threadUpsThumbMethod)) {
        val directMediaUrl = classicApuSmallMediaFileName(url)
            ?.let(::classicApuSmallSourceUrl)
        if (directMediaUrl != null) {
            scope.launch {
                persistScrollAnchor(
                    buildCompatThreadScrollAnchor(
                        firstVisibleItemIndex = listState.firstVisibleItemIndex,
                        firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                        headerCount = threadHeaderCount,
                        postNoAt = { postIndex -> visiblePosts.getOrNull(postIndex)?.postNo },
                        snapshotRevision = snapshot?.revision ?: tab.snapshotRevision
                    )
                )
                onOpenSingleViewer(directMediaUrl, fallbackPost.postNo, fallbackPost.position)
            }
            return true
        }
    }
    // A stale popup can outlive the current snapshot.  Preserve the
    // ordinary post-media route as a safe fallback before opening a URL.
    return openViewerFromThread(fallbackPost)

}

internal fun launchToshiakiThreadViewer(
    index: Int, mediaIdentity: String,
    listState: LazyListState,
    onOpenViewer: (Int, String?) -> Unit,
    persistScrollAnchorFn: suspend (ScrollAnchor) -> Unit,
    scope: CoroutineScope,
    opening: ToshiakiThreadOpeningState,
    tab: ClassicTab,
    threadHeaderCount: Int,
) {
    var snapshot by opening.snapshotState
    var visiblePosts by opening.visiblePostsState
    suspend fun persistScrollAnchor(anchor: ScrollAnchor): Unit = persistScrollAnchorFn(anchor)

    if (index < 0) return
    // Persist the anchor before leaving the thread.  Without this, the
    // thread is recreated with the previous debounced anchor after the
    // viewer is closed, which is especially visible for lower replies.
    scope.launch {
        persistScrollAnchor(
            buildCompatThreadScrollAnchor(
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                headerCount = threadHeaderCount,
                postNoAt = { postIndex -> visiblePosts.getOrNull(postIndex)?.postNo },
                snapshotRevision = snapshot?.revision ?: tab.snapshotRevision
            )
        )
        onOpenViewer(index, mediaIdentity)
    }

}

internal fun saveToshiakiPage(
    mode: String,
    opening: ToshiakiThreadOpeningState,
    fileSystem: FileSystem?,
    httpClient: FutachaHttp?,
    pageSave: ToshiakiPageSaveState,
    saveCompatPageNow: (String, SaveLocation?) -> Unit,
    savingPage: Boolean,
    tab: ClassicTab,
    withSaveDestination: ((SaveLocation?) -> Unit) -> Unit,
) {
    var error by opening.errorState
    var mhtSaveFull by pageSave.mhtSaveFullState
    var mhtSaveRequest by pageSave.mhtSaveRequestState
    var snapshot by opening.snapshotState

    if (savingPage) return
    if (mode == "save_mht_thumb" || mode == "save_mht_all") {
        // One MHT file in the app's own folder; it is not written to the folder chosen for the other formats.
        when {
            snapshot == null -> error = "保存する本文がありません"
            httpClient == null || fileSystem == null -> error = "保存機能を初期化できませんでした"
            else -> snapshot?.let { saveSnapshot ->
                mhtSaveRequest = com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtSaveRequest(
                    boardKey = tab.boardKey,
                    boardName = tab.boardName,
                    boardUrl = BoardUrlResolver.resolveBoardBaseUrl(tab.originalUrl),
                    threadId = tab.threadNo,
                    title = tab.title,
                    threadUrl = tab.originalUrl,
                    page = saveSnapshot.compatSnapshotToThreadPage(tab.threadNo)
                )
                mhtSaveFull = mode == "save_mht_all"
            }
        }
        return
    }
    withSaveDestination { saveCompatPageNow(mode, it) }

}

internal fun saveToshiakiPageNow(
    mode: String, selectedLocation: SaveLocation?,
    auxiliaryPageSaveProgressFlow: MutableStateFlow<SaveProgress?>,
    opening: ToshiakiThreadOpeningState,
    fileSystem: FileSystem?,
    httpClient: FutachaHttp?,
    imageZipSaver: ImageZipSaveService?,
    longRunningScope: com.valoser.futacha.shared.ui.LastingWork,
    mediaSaver: SingleMediaSaveService?,
    onSaveNotice: (String) -> Unit,
    pageSave: ToshiakiPageSaveState,
    pageSaver: ThreadSaveService?,
    pageSaves: ToshiakiPageSaves,
    tab: ClassicTab,
) {
    var error by opening.errorState
    var pageSavePartialSavedCount by pageSave.pageSavePartialSavedCountState
    var snapshot by opening.snapshotState

    if (pageSaves.running != null) {
        error = "別の保存を実行中です"
        return
    }
    val currentSnapshot = snapshot
    if (currentSnapshot == null) {
        error = "保存する本文がありません"
        return
    }
    if (httpClient == null || fileSystem == null) {
        error = "保存機能を初期化できませんでした"
        return
    }
    pageSaver?.resetSaveProgress()
    auxiliaryPageSaveProgressFlow.value = null
    pageSavePartialSavedCount = 0
    val runningSave = pageSaves.start(tab.key, auxiliaryPageSaveProgressFlow, pageSaver?.saveProgress)
    // A page save belongs to the compatibility workspace, not to this
    // one thread composition. Keep it alive when the user switches tabs,
    // closes the thread, or visits settings, matching the reference app's
    // foreground-save behavior without leaking beyond ToshiakiApp.
    runningSave.job = longRunningScope.launch {
        var resultNotice: String? = null
        // The notice of a save whose record was written (indexed where no cancel cuts it short).
        var committedNotice: String? = null
        // How the page, ZIP or folder save ended, set where its answer is read (for the notification).
        var end = com.valoser.futacha.shared.service.ProtectedSaveEnd.NOT_SAVED
        try {
            runCompatPageSaveWithCleanup(onFinished = {
                pageSaves.finish(runningSave)
                auxiliaryPageSaveProgressFlow.value = null
            }) {
                val ran = runProtectedThreadSave(
                    tab.title,
                    if (mode == "save_images_zip" || mode == "save_images_folder") auxiliaryPageSaveProgressFlow
                    else pageSaver?.saveProgress ?: auxiliaryPageSaveProgressFlow,
                    ended = { end }
                ) {
                    if (mode == "save_images_zip") {
                        val urls = toshiakiBatchMediaUrls(currentSnapshot.posts, com.valoser.futacha.shared.site.isAimogeNewsBoard(tab.originalUrl))
                        auxiliaryPageSaveProgressFlow.value = SaveProgress(
                            phase = SavePhase.DOWNLOADING,
                            current = 0,
                            total = urls.size,
                            currentItem = "しばらくお待ち下さい"
                        )
                        resultNotice = imageZipSaver?.save(
                            mediaUrls = urls,
                            boardId = tab.boardKey,
                            threadId = tab.threadNo,
                            baseSaveLocation = selectedLocation,
                            baseDirectory = MANUAL_SAVE_DIRECTORY,
                            useResponseMediaType = com.valoser.futacha.shared.site.isAimogeNewsBoard(tab.originalUrl),
                            onProgress = { current, total, item, itemBytes, itemTotalBytes ->
                                auxiliaryPageSaveProgressFlow.value = SaveProgress(
                                    phase = SavePhase.DOWNLOADING,
                                    current = current,
                                    total = total,
                                    currentItem = item,
                                    currentItemBytes = itemBytes,
                                    currentItemTotalBytes = itemTotalBytes
                                )
                            },
                            // A ZIP cancelled after it took its name says it saved (the cancel reads committedNotice).
                            whenWritten = { saved -> committedNotice = toshiakiZipSavedNotice(saved, currentSnapshot.posts, fileSystem, selectedLocation) }
                        )?.fold(
                            onSuccess = { saved ->
                                end = com.valoser.futacha.shared.service.ProtectedSaveEnd.of(saved.savedItems, saved.failedItems)
                                toshiakiZipSavedNotice(saved, currentSnapshot.posts, fileSystem, selectedLocation)
                            },
                            onFailure = { it.toCompatUserMessage("ZIPを保存できませんでした") }
                        ) ?: "保存機能を初期化できませんでした"
                    } else if (mode == "save_images_folder") {
                        // One folder save for every mode: no media, or no saver, is said so (L74).
                        resultNotice = mediaSaver?.let { saver ->
                            com.valoser.futacha.shared.ui.board.saveCompatMediaFolderDetailed(
                                urls = toshiakiBatchMediaUrls(currentSnapshot.posts, com.valoser.futacha.shared.site.isAimogeNewsBoard(tab.originalUrl)),
                                saver = saver,
                                boardKey = tab.boardKey,
                                threadId = tab.threadNo,
                                boardName = tab.boardName,
                                title = tab.title,
                                postOf = com.valoser.futacha.shared.ui.board.compatMediaPostLabels(currentSnapshot.posts),
                                location = selectedLocation,
                                fileSystem = fileSystem,
                                onProgress = { auxiliaryPageSaveProgressFlow.value = it },
                                onSaved = { pageSavePartialSavedCount = it },
                                useResponseMediaType = com.valoser.futacha.shared.site.isAimogeNewsBoard(tab.originalUrl)
                            ).also { end = it.end }.message
                        } ?: "保存機能を初期化できませんでした"
                    } else {
                        val includeFull = mode == "save_all"
                        val includeThumb = mode == "save_thumb" || mode == "save_all"
                        val posts = toshiakiPostsForSave(currentSnapshot, includeFull, includeThumb)
                        val result = pageSaver?.let { saver ->
                                saver.saveThread(
                                    threadId = tab.threadNo,
                                    boardId = tab.boardKey,
                                    boardName = tab.boardName,
                                    boardUrl = BoardUrlResolver.resolveBoardBaseUrl(tab.originalUrl),
                                    title = tab.title,
                                    expiresAtLabel = currentSnapshot.expiresAtLabel,
                                    posts = posts,
                                    isTruncated = currentSnapshot.isTruncated,
                                    truncationReason = currentSnapshot.truncationReason,
                                    baseSaveLocation = selectedLocation,
                                    baseDirectory = MANUAL_SAVE_DIRECTORY,
                                    writeMetadata = true,
                                    rawHtmlOptions = RawHtmlSaveOptions(enable = true, stripExternalResources = true),
                                    limits = ThreadSaveLimits(
                                        maxMediaItems = if (mode == "save_html") {
                                            0
                                        } else {
                                            ThreadSaveService.DEFAULT_MAX_MEDIA_ITEMS
                                        },
                                        downloadFullMedia = includeFull
                                    ),
                                    storageOptions = buildManualThreadSaveStorageOptions(
                                        fileSystem,
                                        tab.boardKey,
                                        tab.threadNo,
                                        selectedLocation
                                    ),
                                    whenWritten = { committedNotice = completeCompatThreadSave(it, fileSystem, selectedLocation) }
                                )
                        }
                        resultNotice = result?.fold(
                            onSuccess = { saved ->
                                end = com.valoser.futacha.shared.service.ProtectedSaveEnd.of(saved)
                                committedNotice ?: completeCompatThreadSave(saved, fileSystem, selectedLocation)
                            },
                            onFailure = { it.toCompatUserMessage("保存できませんでした") }
                        ) ?: "保存機能を初期化できませんでした"
                    }
                }
                when (ran) {
                    is com.valoser.futacha.shared.service.ProtectedThreadSave.Ran -> Unit
                    is com.valoser.futacha.shared.service.ProtectedThreadSave.AnotherSaveRunning -> resultNotice = ran.message
                }
            }
        } catch (cancelled: CancellationException) {
            // A save cancelled after its record was written says it saved.
            resultNotice = committedNotice ?: toshiakiThreadSaveCancellationMessage(pageSavePartialSavedCount)
            throw cancelled
        } catch (failure: Throwable) {
            resultNotice = failure.toCompatUserMessage("保存できませんでした")
        } finally {
            resultNotice?.let(onSaveNotice)
        }
    }

}

/** What a ZIP of a thread's media that took its name says. */
private fun toshiakiZipSavedNotice(saved: com.valoser.futacha.shared.service.ImageZipSaveResult,
    posts: List<com.valoser.futacha.shared.classic.ClassicPostSnapshot>, fileSystem: FileSystem,
    location: com.valoser.futacha.shared.model.SaveLocation?): String =
    "${saved.fileName} を保存しました 成功${saved.savedItems}件 / 失敗${saved.failedItems}件" +
        com.valoser.futacha.shared.ui.board.compatFailedMediaListNote(saved.failedUrls,
            com.valoser.futacha.shared.ui.board.compatMediaPostLabels(posts)) +
        "\n保存先: ${manualSaveDestinationLabel(fileSystem, location)}"
