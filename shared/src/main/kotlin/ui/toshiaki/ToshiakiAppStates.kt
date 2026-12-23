package com.valoser.futacha.shared.ui.toshiaki
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicHost
import com.valoser.futacha.shared.classic.ClassicWorkspaceRecord
import kotlinx.coroutines.Job
import com.valoser.futacha.shared.ai.FutachaAiCommand

/** Moving between the catalog, threads and the drawer: refresh tokens, the host shown before, the drawer preview. Kept while the screen is shown, like the `remember` states it replaced. */
internal class ToshiakiAppNavigationState(
    drawerPreviewOffsetPxInitial: Float,
) {
    /**
     * The workspace's moves (ScreenMoves): a change of the host or the active tab is one (dispatchToshiakiEvent), and a
     * thread or a host opened after a wait (a store write, a file read) moves only while no later move was made.
     */
    val moves = com.valoser.futacha.shared.ui.ScreenMoves()
    val catalogExplicitOpenState = mutableStateOf(false)
    var catalogExplicitOpen by catalogExplicitOpenState
    val toolbarRefreshTokenState = mutableLongStateOf(0L)
    var toolbarRefreshToken by toolbarRefreshTokenState
    val createdThreadTokensState = mutableStateOf(emptyMap<String, Long>())
    var createdThreadTokens by createdThreadTokensState
    val previousCompatHostState = mutableStateOf<ClassicHost?>(null)
    var previousCompatHost by previousCompatHostState
    val threadRefreshTokenState = mutableLongStateOf(0L)
    var threadRefreshToken by threadRefreshTokenState
    val scrollToBottomRequestState = mutableStateOf<Pair<String, Long>?>(null)
    var scrollToBottomRequest by scrollToBottomRequestState
    val refreshingAllTabsState = mutableStateOf(false)
    var refreshingAllTabs by refreshingAllTabsState
    val isCompatHostForegroundState = mutableStateOf(true)
    var isCompatHostForeground by isCompatHostForegroundState
    val workspaceRecordState = mutableStateOf(ClassicWorkspaceRecord())
    var workspaceRecord by workspaceRecordState
    val freshCatalogRevisionsState = mutableStateOf<Map<String, Long>>(emptyMap())
    var freshCatalogRevisions by freshCatalogRevisionsState
    val threadDrawerOpeningAllowedState = mutableStateOf(true)
    var threadDrawerOpeningAllowed by threadDrawerOpeningAllowedState
    val drawerPreviewOffsetPxState = mutableFloatStateOf(drawerPreviewOffsetPxInitial)
    var drawerPreviewOffsetPx by drawerPreviewOffsetPxState
    val drawerPreviewAnimationJobState = mutableStateOf<Job?>(null)
    var drawerPreviewAnimationJob by drawerPreviewAnimationJobState
}

/** The dialogs and notices of the app screen: change log, deep links, AI confirmations, board updates, the watcher manager. Kept while the screen is shown, like the `remember` states it replaced. */
internal class ToshiakiAppDialogState {
    val changeLogCheckedState = mutableStateOf(false)
    var changeLogChecked by changeLogCheckedState
    val pendingUnregisteredDeepLinkState = mutableStateOf<ToshiakiUnregisteredThreadRequest?>(null)
    var pendingUnregisteredDeepLink by pendingUnregisteredDeepLinkState
    val deepLinkErrorState = mutableStateOf<String?>(null)
    var deepLinkError by deepLinkErrorState
    val aimogeCalendarOpenState = mutableStateOf(false)
    var aimogeCalendarOpen by aimogeCalendarOpenState
    val pendingPlatformAiConfirmationState = mutableStateOf<com.valoser.futacha.shared.ai.FutachaAiConfirmationRequest?>(null)
    var pendingPlatformAiConfirmation by pendingPlatformAiConfirmationState
    val platformAiFeedbackState = mutableStateOf<String?>(null)
    var platformAiFeedback by platformAiFeedbackState
    val boardUpdateDialogOpenState = mutableStateOf(false)
    var boardUpdateDialogOpen by boardUpdateDialogOpenState
    val boardUpdateNoticeState = com.valoser.futacha.shared.ui.TimedShowState<String>()
    var boardUpdateNotice by boardUpdateNoticeState
    val closeToastVisibleState = mutableStateOf(false)
    var closeToastVisible by closeToastVisibleState
    val watcherManagerOpenState = mutableStateOf(false)
    var watcherManagerOpen by watcherManagerOpenState
    val externalWatcherSnapshotState = mutableStateOf(ToshiakiExternalWatcherSnapshot())
    var externalWatcherSnapshot by externalWatcherSnapshotState
    val customFontPathState = mutableStateOf<String?>(null)
    var customFontPath by customFontPathState
}
