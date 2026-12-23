package com.valoser.futacha.shared.ui.ftutter
import androidx.compose.runtime.State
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
    /** The post (by number) a jump went to. */
    val highlightState = com.valoser.futacha.shared.ui.TimedShowState<String>()
    var highlight by highlightState
    val idMenuState = mutableStateOf<String?>(null)
    var idMenu by idMenuState
    val picturesState = mutableStateOf<com.valoser.futacha.shared.classic.PictureVerdicts?>(null)
    /** What look-alike picture NG says of the thread's pictures so far. */
    var pictures by picturesState
    val popupPostsState = mutableStateOf<List<Post>?>(null)
    var popupPosts by popupPostsState
    val menuPostState = mutableStateOf<String?>(null)
    var menuPost by menuPostState
    val galleryOpenState = mutableStateOf(false)
    var galleryOpen by galleryOpenState
    val viewerState = mutableStateOf<FtutterOpenedMedia?>(null)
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
    /** How far it was read as stored, in the site's numbering ([ftutterSitePostsRead]). */
    readThroughInitial: Int,
) {
    private val heldPage = mutableStateOf(pageInitial)
    val pageState: State<ThreadPage?> get() = heldPage
    var page by heldPage
        private set
    private val heldLiveConfirmed = mutableStateOf(false)
    val liveConfirmedState: State<Boolean> get() = heldLiveConfirmed
    var liveConfirmed by heldLiveConfirmed
        private set
    val loadingState = mutableStateOf(true)
    var loading by loadingState
    private val heldErrorText = mutableStateOf<String?>(null)
    val errorTextState: State<String?> get() = heldErrorText
    var errorText by heldErrorText
        private set
    private val heldFailedBlank = mutableStateOf<String?>(null)
    val failedBlankState: State<String?> get() = heldFailedBlank
    var failedBlank by heldFailedBlank
        private set
    private val heldFallen = mutableStateOf(fallenInitial)
    val fallenState: State<Boolean> get() = heldFallen
    var fallen by heldFallen
        private set
    private val heldArchived = mutableStateOf(false)
    val archivedState: State<Boolean> get() = heldArchived
    var archived by heldArchived
        private set
    val refreshTickState = mutableIntStateOf(0)
    var refreshTick by refreshTickState
    val readThroughState = mutableIntStateOf(readThroughInitial)
    /** Kept in the site's numbering: the position in the list is worked out from it for every page (posts go and come). */
    var readThrough by readThroughState
    val restoredState = mutableStateOf(false)
    var restored by restoredState
    /** How many times the site said that the thread has fallen: each is a reason to ask archives that did not answer. */
    val goneAnswersState = mutableIntStateOf(0)
    private var goneAnswers by goneAnswersState
    private var archiveAskedAt = NEVER_ASKED

    // What the screen shows of the thread changes here only, all of it together: a page left the failure of an earlier
    // load over it, and an archive that came late covered the page of a thread that was up again.

    /** The site gave [answer]. False when the archive's page stays instead (the site says the thread has fallen). */
    fun showSiteAnswer(answer: ThreadPage, siteFallen: Boolean): Boolean {
        errorText = null
        failedBlank = null
        liveConfirmed = !siteFallen
        fallen = siteFallen
        if (siteFallen) goneAnswers++ else archiveAskedAt = NEVER_ASKED
        if (archived && siteFallen) return false
        archived = false
        page = answer
        return true
    }

    /** The site says that the thread is gone (404/410): what is on the screen stays. */
    fun showGone() {
        liveConfirmed = false
        fallen = true
        errorText = null
        failedBlank = null
        goneAnswers++
    }

    /** The history says that the thread has fallen (the refresh of all tabs, another mode). */
    fun showKnownFallen() { fallen = true }

    /** The load failed for another reason; with [blank] the message takes the place of the posts, as in the original. */
    fun showFailure(message: String, blank: Boolean) {
        liveConfirmed = false
        if (blank) failedBlank = message else if (page == null) errorText = message
    }

    /** Whether the page of the archives is wanted: the thread has fallen, or there is nothing else to show. */
    fun wantsArchive(): Boolean = fallen || page == null

    /** [shown] is the archive's page over [visible]; false when the screen has changed since, and nothing was done. */
    fun showArchive(visible: ThreadPage?, shown: ThreadPage): Boolean {
        if (page !== visible || !wantsArchive()) return false
        page = shown
        archived = true
        liveConfirmed = false
        errorText = null
        failedBlank = null
        return true
    }

    /**
     * Whether the archives are to be asked now without being told to: once for the opening, and after that for each time
     * the site says again that the thread is gone, unless they answered that they have none ([known]).
     */
    fun takeArchiveAsk(known: Boolean): Boolean {
        if (archiveAskedAt == goneAnswers || (known && archiveAskedAt != NEVER_ASKED)) return false
        archiveAskedAt = goneAnswers
        return true
    }
}

private const val NEVER_ASKED = -1
