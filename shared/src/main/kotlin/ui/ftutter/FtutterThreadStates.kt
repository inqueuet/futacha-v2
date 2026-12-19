package com.valoser.futacha.shared.ui.ftutter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.model.Post
import androidx.compose.runtime.mutableIntStateOf
import com.valoser.futacha.shared.model.ThreadPage

/** The search, popups, menus and dialogs of the thread shown, and what they were opened for. A new one for each thread, like the `remember(board.id, ref.threadId)` states it replaced. */
internal class FtutterThreadSheetState {
    val filterState = mutableStateOf(FtutterThreadFilter())
    var filter by filterState
    val searchingState = mutableStateOf(false)
    var searching by searchingState
    val highlightState = com.valoser.futacha.shared.ui.TimedShowState<Int>()
    var highlight by highlightState
    val idMenuState = mutableStateOf<String?>(null)
    var idMenu by idMenuState
    val phashHiddenState = mutableStateOf(emptySet<String>())
    var phashHidden by phashHiddenState
    val popupPostsState = mutableStateOf<List<Post>?>(null)
    var popupPosts by popupPostsState
    val menuPostState = mutableStateOf<String?>(null)
    var menuPost by menuPostState
    val galleryOpenState = mutableStateOf(false)
    var galleryOpen by galleryOpenState
    val viewerState = mutableStateOf<Pair<List<com.valoser.futacha.shared.classic.ClassicPostSnapshot>, Int>?>(null)
    var viewer by viewerState
    val ngDraftState = mutableStateOf<FtutterNgRule?>(null)
    var ngDraft by ngDraftState
    val ngKindForState = mutableStateOf<Post?>(null)
    var ngKindFor by ngKindForState
    val copyForState = mutableStateOf<Post?>(null)
    var copyFor by copyForState
    val chooseQuoteForState = mutableStateOf<Post?>(null)
    var chooseQuoteFor by chooseQuoteForState
    val delConfirmState = mutableStateOf<Post?>(null)
    var delConfirm by delConfirmState
    val deleteForState = mutableStateOf<Post?>(null)
    var deleteFor by deleteForState
    val reorderMenuState = mutableStateOf(false)
    var reorderMenu by reorderMenuState
    val imageMenuForState = mutableStateOf<String?>(null)
    var imageMenuFor by imageMenuForState
    val autoScrollingState = mutableStateOf(false)
    var autoScrolling by autoScrollingState
}

/** How the thread shown was loaded: the page, the live check, errors, fallen and archived states, the read count. A new one for each thread, like the `remember(board.id, ref.threadId)` states it replaced. */
internal class FtutterThreadLoadState(
    pageInitial: ThreadPage?,
    fallenInitial: Boolean,
    readCountInitial: Int,
) {
    val pageState = mutableStateOf(pageInitial)
    var page by pageState
    val liveConfirmedState = mutableStateOf(false)
    var liveConfirmed by liveConfirmedState
    val loadingState = mutableStateOf(true)
    var loading by loadingState
    val errorTextState = mutableStateOf<String?>(null)
    var errorText by errorTextState
    val failedBlankState = mutableStateOf<String?>(null)
    var failedBlank by failedBlankState
    val fallenState = mutableStateOf(fallenInitial)
    var fallen by fallenState
    val archivedState = mutableStateOf(false)
    var archived by archivedState
    val refreshTickState = mutableIntStateOf(0)
    var refreshTick by refreshTickState
    val readCountState = mutableIntStateOf(readCountInitial)
    var readCount by readCountState
    val restoredState = mutableStateOf(false)
    var restored by restoredState
    val autoArchiveTriedState = mutableStateOf(false)
    var autoArchiveTried by autoArchiveTriedState
}
