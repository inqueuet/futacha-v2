package com.valoser.futacha.shared.ui.toshiaki
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.ClassicNewReplyNotice
import com.valoser.futacha.shared.classic.ClassicManualRefreshNotice
import com.valoser.futacha.shared.classic.ClassicHeaderExtractionKind

/** The read-aloud and auto-scroll state of the thread shown (a new one for each thread, like the `remember(tab.key)` states it replaced). */
internal class ToshiakiReadAloudState(
    speechFollowInitial: Boolean,
    speechThumbnailsInitial: Boolean,
    readAloudThreadGoneInitial: Boolean,
) {
    val readingAloudState = mutableStateOf(false)
    val readAloudDialogOpenState = mutableStateOf(false)
    var readAloudDialogOpen by readAloudDialogOpenState
    val speechFollowState = mutableStateOf(speechFollowInitial)
    var speechFollow by speechFollowState
    val speechThumbnailsState = mutableStateOf(speechThumbnailsInitial)
    var speechThumbnails by speechThumbnailsState
    val readAloudDisplayPostState = mutableStateOf<ClassicPostSnapshot?>(null)
    var readAloudDisplayPost by readAloudDisplayPostState
    val readAloudStatusState = mutableStateOf<String?>(null)
    var readAloudStatus by readAloudStatusState
    val readAloudJobState = mutableStateOf<Job?>(null)
    var readAloudJob by readAloudJobState
    val readAloudCursorState = mutableIntStateOf(-1)
    var readAloudCursor by readAloudCursorState
    val readAloudPausedAtEndState = mutableStateOf(false)
    var readAloudPausedAtEnd by readAloudPausedAtEndState
    val readAloudCharacterOffsetState = mutableIntStateOf(0)
    var readAloudCharacterOffset by readAloudCharacterOffsetState
    val readAloudThreadGoneState = mutableStateOf(readAloudThreadGoneInitial)
    var readAloudThreadGone by readAloudThreadGoneState
    val autoScrollingState = mutableStateOf(false)
    val autoScrollTouchGenerationState = mutableIntStateOf(0)
    var autoScrollTouchGeneration by autoScrollTouchGenerationState
}

/** The loading state of the thread shown: its snapshot, the posts on screen, the notices and the opening page. A new one for each thread, like the `remember(tab.key)` states it replaced. */
internal class ToshiakiThreadOpeningState {
    /**
     * The image search under way. Each new search (any engine, also one that only opens a link) cancels it first, so
     * an older search that answers later never opens its result or message over the newer one.
     */
    private var imageSearch: Job? = null

    fun startImageSearch(scope: kotlinx.coroutines.CoroutineScope, block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
        imageSearch?.cancel()
        imageSearch = scope.launch(block = block)
    }

    fun cancelImageSearch() {
        imageSearch?.cancel()
        imageSearch = null
    }
    val ownReplyIncreasesState = mutableStateOf<List<ToshiakiOwnReplyIncrease>>(emptyList())
    var ownReplyIncreases by ownReplyIncreasesState
    val ownReplyNoticeState = mutableStateOf<List<ToshiakiOwnReplyIncrease>>(emptyList())
    var ownReplyNotice by ownReplyNoticeState
    val snapshotState = mutableStateOf<ClassicThreadSnapshot?>(null)
    val openingLiveSnapshotState = mutableStateOf<ClassicThreadSnapshot?>(null)
    var openingLiveSnapshot by openingLiveSnapshotState
    val openingLivePageState = mutableStateOf<com.valoser.futacha.shared.model.ThreadPage?>(null)
    var openingLivePage by openingLivePageState
    val openingNoticeState = mutableStateOf<String?>(null)
    var openingNotice by openingNoticeState
    val aiRetryState = mutableIntStateOf(0)
    var aiRetry by aiRetryState
    val visiblePostsState = mutableStateOf<List<ClassicPostSnapshot>>(emptyList())
    var visiblePosts by visiblePostsState
    val treeDepthByPostNoState = mutableStateOf<Map<String, Int>>(emptyMap())
    var treeDepthByPostNo by treeDepthByPostNoState
    val speechSnapshotState = mutableStateOf(ToshiakiReadAloudVisibleSnapshot())
    var speechSnapshot by speechSnapshotState
    val undoRefreshSnapshotState = mutableStateOf<ClassicThreadSnapshot?>(null)
    val newReplyNoticeState = mutableStateOf<ClassicNewReplyNotice?>(null)
    val manualRefreshNoticeState = mutableStateOf<ClassicManualRefreshNotice?>(null)
    val loadingState = mutableStateOf(true)
    var loading by loadingState
    val errorState = mutableStateOf<String?>(null)
}

/** The popups, menus and dialogs open over the thread shown, and what they were opened for. A new one for each thread, like the `remember(tab.key)` states it replaced. */
internal class ToshiakiThreadDialogState {
    val quoteStackState = mutableStateOf<List<ToshiakiQuoteFrame>>(emptyList())
    val replyPopupPostsState = mutableStateOf<List<ClassicPostSnapshot>>(emptyList())
    val replyPopupAnchorYState = mutableIntStateOf(0)
    val threadContentTopPxState = mutableIntStateOf(0)
    val contextPostState = mutableStateOf<ClassicPostSnapshot?>(null)
    val delPostState = mutableStateOf<ClassicPostSnapshot?>(null)
    val ngPostState = mutableStateOf<ClassicPostSnapshot?>(null)
    val deletePostState = mutableStateOf<ClassicPostSnapshot?>(null)
    val deletePasswordState = mutableStateOf("")
    val deleteImageOnlyState = mutableStateOf(false)
    val extractionMenuOpenState = mutableStateOf(false)
    val extractionKeywordOpenState = mutableStateOf(false)
    val extractionKeywordState = mutableStateOf("")
    val headerExtractionPostState = mutableStateOf<ClassicPostSnapshot?>(null)
    var headerExtractionPost by headerExtractionPostState
    val headerExtractionKindsState = mutableStateOf<List<ClassicHeaderExtractionKind>>(emptyList())
    var headerExtractionKinds by headerExtractionKindsState
    val mediaContextPostState = mutableStateOf<ClassicPostSnapshot?>(null)
    val imageNgRegistrationState = mutableStateOf<ClassicPostSnapshot?>(null)
    val thumbnailReloadTokensState = mutableStateOf<Map<String, Long>>(emptyMap())
    val ascii2dRegisterPostState = mutableStateOf<ClassicPostSnapshot?>(null)
    val ascii2dRegistrationUrlState = mutableStateOf("")
    val reverseSearchResultState = mutableStateOf<ToshiakiImageSearchResult?>(null)
    var reverseSearchResult by reverseSearchResultState
    val archiveSearchOpenState = mutableStateOf(false)
    val scrollDialogOpenState = mutableStateOf(false)
}

/** The search field of the thread shown (the query itself is saved with the screen and stays outside). A new one for each thread, like the `remember(tab.key)` states it replaced. */
internal class ToshiakiThreadSearchState {
    val searchImeWasVisibleState = mutableStateOf(false)
    var searchImeWasVisible by searchImeWasVisibleState
    val searchFocusLostWhileImeVisibleState = mutableStateOf(false)
    var searchFocusLostWhileImeVisible by searchFocusLostWhileImeVisibleState
    val searchFieldFocusedState = mutableStateOf(false)
    var searchFieldFocused by searchFieldFocusedState
}

/** What the page save of the thread shown was asked for, and how far it got. A new one for each thread, like the `remember(tab.key)` states it replaced. */
internal class ToshiakiPageSaveState {
    val pageSavePartialSavedCountState = mutableIntStateOf(0)
    var pageSavePartialSavedCount by pageSavePartialSavedCountState
    val mhtSaveFullState = mutableStateOf<Boolean?>(null)
    var mhtSaveFull by mhtSaveFullState
    val mhtSaveRequestState = mutableStateOf<com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtSaveRequest?>(null)
    var mhtSaveRequest by mhtSaveRequestState
}

/** The page turning between threads: the drag in progress and the width of a page. A new one for each thread, like the `remember(tab.key)` states it replaced. */
internal class ToshiakiThreadPagerState {
    val pagerDragUpdateJobState = mutableStateOf<Job?>(null)
    var pagerDragUpdateJob by pagerDragUpdateJobState
    val pagerWidthPxState = mutableIntStateOf(0)
    var pagerWidthPx by pagerWidthPxState
}

/** The posts the image viewer can show, the picture hashes NG uses, and the scroll restore of the thread shown. A new one for each thread, like the `remember(tab.key)` states it replaced. */
internal class ToshiakiThreadViewerPostsState {
    val imagePhashesState = mutableStateOf<Map<String, String>>(emptyMap())
    var imagePhashes by imagePhashesState
    val viewerMediaPostsState = mutableStateOf<List<ClassicPostSnapshot>>(emptyList())
    var viewerMediaPosts by viewerMediaPostsState
    val scrollRestoreCompletedState = mutableStateOf(false)
    var scrollRestoreCompleted by scrollRestoreCompletedState
    val searchJumpRenderedSnapshotState = mutableStateOf<ClassicThreadSnapshot?>(null)
    var searchJumpRenderedSnapshot by searchJumpRenderedSnapshotState
}
