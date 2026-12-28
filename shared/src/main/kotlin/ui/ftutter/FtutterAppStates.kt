package com.valoser.futacha.shared.ui.ftutter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.ui.movedBy
import androidx.compose.runtime.mutableIntStateOf

/** The dialogs of the app screen: the post request, backups, the drawer filter, tab and history menus, the toolbar editor. Kept while the screen is shown, like the `remember` states it replaced. */
internal class FtutterAppDialogState {
    val aimogeCalendarOpenState = mutableStateOf(false)
    var aimogeCalendarOpen by aimogeCalendarOpenState
    val syncedDeleteKeyState = mutableStateOf<String?>(null)
    var syncedDeleteKey by syncedDeleteKeyState
    val postRequestState = mutableStateOf<Pair<FtutterPostTarget, String?>?>(null)
    var postRequest by postRequestState
    /** The posts that failed to send, each with its own text and picture, per draft. */
    val failedPosts = ftutterFailedPosts
    val backupPlanState = mutableStateOf<FtutterBackupPlan?>(null)
    var backupPlan by backupPlanState
    val backupLoadingState = mutableStateOf<kotlinx.coroutines.Job?>(null)
    var backupLoading by backupLoadingState
    val protectedConfirmState = mutableStateOf<String?>(null)
    var protectedConfirm by protectedConfirmState
    val drawerFilterState = mutableStateOf(FtutterDrawerFilter())
    var drawerFilter by drawerFilterState
    val tabDialogState = mutableStateOf<Pair<String, Boolean>?>(null)
    var tabDialog by tabDialogState
    val historyMenuState = mutableStateOf<String?>(null)
    var historyMenu by historyMenuState
    val historyDeleteConfirmState = mutableStateOf<String?>(null)
    var historyDeleteConfirm by historyDeleteConfirmState
    val historyDelConfirmState = mutableStateOf<String?>(null)
    var historyDelConfirm by historyDelConfirmState
    val historyNgDraftState = mutableStateOf<FtutterNgRule?>(null)
    var historyNgDraft by historyNgDraftState
    val toolbarEditorState = mutableStateOf<FtutterOrderEditorKind?>(null)
    var toolbarEditor by toolbarEditorState
}

/** The image search, page save, image NG and MHT dialogs opened from the thread. Kept while the screen is shown, like the `remember` states it replaced. */
internal class FtutterThreadHostState {
    val searchUrlState = mutableStateOf<String?>(null)
    var searchUrl by searchUrlState
    val searchStartState = mutableStateOf<com.valoser.futacha.shared.ui.toshiaki.ToshiakiImageSearchTarget?>(null)
    var searchStart by searchStartState
    val savePageState = mutableStateOf<com.valoser.futacha.shared.model.ThreadPage?>(null)
    var savePage by savePageState
    val imageNgTargetState = mutableStateOf<Pair<String, String>?>(null)
    var imageNgTarget by imageNgTargetState
    val mhtPageState = mutableStateOf<com.valoser.futacha.shared.model.ThreadPage?>(null)
    var mhtPage by mhtPageState
    val mhtFullState = mutableStateOf<Boolean?>(null)
    var mhtFull by mhtFullState
}

/** The screen shown, the two-pane layout, closed tabs and the refresh of all tabs. Kept while the screen is shown, like the `remember` states it replaced. */
internal class FtutterAppNavigationState(
    screenInitial: FtutterScreen,
    lastCatalogBoardIdInitial: String,
) {
    /** The screen's moves (ScreenMoves): each change of [screen] is one. */
    val moves = com.valoser.futacha.shared.ui.ScreenMoves()
    val screenState = mutableStateOf<FtutterScreen>(screenInitial).movedBy(moves)
    var screen by screenState
    val lastCatalogBoardIdState = mutableStateOf(lastCatalogBoardIdInitial)
    var lastCatalogBoardId by lastCatalogBoardIdState
    val twoPaneNowState = mutableStateOf(false)
    var twoPaneNow by twoPaneNowState
    val threadRefreshSignalState = mutableIntStateOf(0)
    var threadRefreshSignal by threadRefreshSignalState
    val closedTabCountState = mutableIntStateOf(0)
    var closedTabCount by closedTabCountState
    val refreshingTabsState = mutableStateOf(false)
    var refreshingTabs by refreshingTabsState
    val tabRefreshProgressState = mutableStateOf<Pair<Int, Int>?>(null)
    var tabRefreshProgress by tabRefreshProgressState
    /** What the last 「タブを全て更新」 told at its end, for the drawer: the screen's own notice is behind it. */
    val tabRefreshResultState = mutableStateOf<String?>(null)
    val tabRefreshJobState = mutableStateOf<kotlinx.coroutines.Job?>(null)
    var tabRefreshJob by tabRefreshJobState
}
