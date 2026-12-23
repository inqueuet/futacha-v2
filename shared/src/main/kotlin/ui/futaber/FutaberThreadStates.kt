package com.valoser.futacha.shared.ui.futaber
import com.valoser.futacha.shared.ui.board.thread.PageAdoption
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.Post

/** How the thread shown was loaded: the result, the live check, the archive and offline notices. A new one for each thread, like the `remember(board.id, ref.threadId)` states it replaced. */
internal class FutaberThreadLoadState {
    val loadState = mutableStateOf(FutaberThreadLoad())
    var load by loadState
    val liveConfirmedState = mutableStateOf(false)
    var liveConfirmed by liveConfirmedState
    val confirmedGoneState = mutableStateOf(false)
    var confirmedGone by confirmedGoneState
    val refreshTickState = mutableIntStateOf(0)
    var refreshTick by refreshTickState
    val previousPageState = mutableStateOf<ThreadPage?>(null)
    var previousPage by previousPageState
    val archiveNoticeState = mutableStateOf<String?>(null)
    var archiveNotice by archiveNoticeState
    val offlineCopyNoticeState = mutableStateOf<String?>(null)
    var offlineCopyNotice by offlineCopyNoticeState

    /** Which load's answer may be put in the states above ([FutaberThreadPages]). */
    val adoption = PageAdoption()
}

/** The menus, sheets and dialogs open over the thread shown, and what they were opened for. A new one for each thread, like the `remember(board.id, ref.threadId)` states it replaced. */
internal class FutaberThreadMenuState {
    val filterState = mutableStateOf(FutaberViewFilter())
    var filter by filterState
    val extractOpenState = mutableStateOf(false)
    var extractOpen by extractOpenState
    val imagePostState = mutableStateOf<Post?>(null)
    var imagePost by imagePostState
    val imageSearchUrlState = mutableStateOf<String?>(null)
    var imageSearchUrl by imageSearchUrlState
    val imageNgTargetState = mutableStateOf<Pair<Post, String>?>(null)
    var imageNgTarget by imageNgTargetState
    val archiveOpenState = mutableStateOf(false)
    var archiveOpen by archiveOpenState
    val menuOpenState = mutableStateOf(false)
    var menuOpen by menuOpenState
    val markTargetState = mutableStateOf<String?>(null)
    var markTarget by markTargetState
    val actionPostState = mutableStateOf<Post?>(null)
    var actionPost by actionPostState
    val ngDialogInitialHeaderState = mutableStateOf("")
    var ngDialogInitialHeader by ngDialogInitialHeaderState
    val remoteConfirmState = mutableStateOf<Pair<FutaberRemoteAction, Post>?>(null)
    var remoteConfirm by remoteConfirmState
    val remoteNoticeState = mutableStateOf<String?>(null)
    var remoteNotice by remoteNoticeState
    val remoteBusyHereState = mutableStateOf(false)
    var remoteBusyHere by remoteBusyHereState
    val ngDisabledState = mutableStateOf(false)
    var ngDisabled by ngDisabledState
    val ngDialogOpenState = mutableStateOf(false)
    var ngDialogOpen by ngDialogOpenState
    val mediaOpenState = mutableStateOf(false)
    var mediaOpen by mediaOpenState
    val mediaInitialPostNoState = mutableStateOf<String?>(null)
    var mediaInitialPostNo by mediaInitialPostNoState
    val mediaInitialUrlState = mutableStateOf<String?>(null)
    var mediaInitialUrl by mediaInitialUrlState
    val saveOpenState = mutableStateOf(false)
    var saveOpen by saveOpenState
    val mhtSaveFullState = mutableStateOf<Boolean?>(null)
    var mhtSaveFull by mhtSaveFullState
    val mhtChoiceOpenState = mutableStateOf(false)
    var mhtChoiceOpen by mhtChoiceOpenState
    val playerUrlState = mutableStateOf<String?>(null)
    var playerUrl by playerUrlState
    val favoriteAskOpenState = mutableStateOf(false)
    var favoriteAskOpen by favoriteAskOpenState
    val quoteStackState = mutableStateOf(emptyList<FutaberQuoteLayer>())
    var quoteStack by quoteStackState
}

/** How the thread shown is displayed: auto scroll, the pending scroll, small pictures, hidden posts and the scroll restore. A new one for each thread, like the `remember(board.id, ref.threadId)` states it replaced. */
internal class FutaberThreadViewState {
    val autoScrollingState = mutableStateOf(false)
    var autoScrolling by autoScrollingState
    val pendingScrollOrdinalState = mutableStateOf<Int?>(null)
    var pendingScrollOrdinal by pendingScrollOrdinalState
    val smallImagesState = mutableStateOf(false)
    var smallImages by smallImagesState
    /** The posts whose picture looks like a registered NG image. */
    val pictureNg = FutaberPictureNg()
    val ngSnapshotState = mutableStateOf<FutaberNgSnapshot?>(null)
    var ngSnapshot by ngSnapshotState
    val restoredState = mutableStateOf(false)
    var restored by restoredState
}
