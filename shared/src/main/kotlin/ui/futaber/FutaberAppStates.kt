package com.valoser.futacha.shared.ui.futaber
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtEntry
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.classic.futaber.FutaberTabKey

/** Posting: the attachment owner, what the board allows, the post being sent and the drafts mirrored to the shared table. Kept while the screen is shown, like the `remember` states it replaced. */
internal class FutaberAppPostState {
    val attachmentOwnerKeyState = mutableStateOf<String?>(null)
    var attachmentOwnerKey by attachmentOwnerKeyState
    val postCapabilitiesState = mutableStateOf<com.valoser.futacha.shared.network.BoardPostingCapabilities?>(null)
    var postCapabilities by postCapabilitiesState
    val postInFlightState = mutableStateOf<String?>(null)
    var postInFlight by postInFlightState
    val mirroredDraftsState = mutableStateOf(emptySet<String>())
    var mirroredDrafts by mirroredDraftsState
    val attachmentCheckedState = mutableStateOf(false)
    var attachmentChecked by attachmentCheckedState
}

/** The saved-thread box and MHT files: their lists, the copy shown offline and the notices. Kept while the screen is shown, like the `remember` states it replaced. */
internal class FutaberAppSavedState {
    val savedBoxState = mutableStateOf(FutaberSavedBoxState())
    var savedBox by savedBoxState
    val savedTickState = mutableIntStateOf(0)
    var savedTick by savedTickState
    val savedNoticeState = mutableStateOf<String?>(null)
    var savedNotice by savedNoticeState
    val offlineViewState = mutableStateOf<FutaberOfflineView?>(null)
    var offlineView by offlineViewState
    /** The saved thread being opened: a later pick cancels it, so an earlier, slower one is never shown over it. */
    var openSavedJob: kotlinx.coroutines.Job? = null
    val mhtEntriesState = mutableStateOf<List<FutaberMhtEntry>>(emptyList())
    var mhtEntries by mhtEntriesState
    val mhtBusyState = mutableStateOf<String?>(null)
    var mhtBusy by mhtBusyState
    val mhtTickState = mutableIntStateOf(0)
    var mhtTick by mhtTickState
}

/** The panels, sheets and notices of the app screen, and the refresh signals sent to the catalog and the thread. Kept while the screen is shown, like the `remember` states it replaced. */
internal class FutaberAppPanelState {
    val appNoticeState = mutableStateOf<String?>(null)
    var appNotice by appNoticeState
    val catalogReportState = mutableStateOf<Pair<BoardSummary, CatalogItem>?>(null)
    var catalogReport by catalogReportState
    val reportingCatalogState = mutableStateOf(false)
    var reportingCatalog by reportingCatalogState
    val catalogImageNgState = mutableStateOf<FutaberCatalogImageNgTarget?>(null)
    var catalogImageNg by catalogImageNgState
    val cookiesOpenState = mutableStateOf(false)
    var cookiesOpen by cookiesOpenState
    val threadRefreshSignalState = mutableIntStateOf(0)
    var threadRefreshSignal by threadRefreshSignalState
    val catalogRefreshSignalState = mutableIntStateOf(0)
    var catalogRefreshSignal by catalogRefreshSignalState
    val restorableTabCountState = mutableIntStateOf(0)
    var restorableTabCount by restorableTabCountState
    val keptFavoriteKeysState = mutableStateOf<Set<FutaberTabKey>?>(null)
    var keptFavoriteKeys by keptFavoriteKeysState
    val manageStartCategoryState = mutableStateOf<FutaberManageCategory?>(null)
    var manageStartCategory by manageStartCategoryState
    val aimogeCalendarOpenState = mutableStateOf(false)
    var aimogeCalendarOpen by aimogeCalendarOpenState
    val tabSheetState = mutableStateOf<FutaberTabView?>(null)
    var tabSheet by tabSheetState
}
