package com.valoser.futacha.wear.nav

import com.valoser.futacha.wear.NotificationAskState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.valoser.futacha.shared.watch.WatchBoard
import com.valoser.futacha.shared.watch.WatchListItem
import com.valoser.futacha.shared.watch.WatchListKind
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.shared.watch.whatIsReadHidden
import com.valoser.futacha.wear.screens.BoardThreadsView
import com.valoser.futacha.wear.screens.EmptySnapshotView
import com.valoser.futacha.wear.screens.HomeView
import com.valoser.futacha.wear.screens.MissingItemView
import com.valoser.futacha.wear.screens.ThreadDetailView
import com.valoser.futacha.wear.screens.WatchListView
import com.valoser.futacha.wear.sync.PendingWatchListRemoval

/** What the screens can ask for; every action goes to [com.valoser.futacha.wear.WearViewModel]. */
internal class WearActions(
    val onMarkThreadRead: (WatchThreadSummary) -> Unit,
    val onRefresh: () -> Unit,
    val onRequestSync: () -> Unit,
    val onOpenBoardOnPhone: (WatchBoard) -> Unit,
    val onOpenThreadOnPhone: (WatchThreadSummary) -> Unit,
    val onStartReadAloud: (WatchThreadSummary) -> Unit,
    val onPauseReadAloud: (WatchThreadSummary) -> Unit,
    val onStopReadAloud: (WatchThreadSummary) -> Unit,
    val onNextReadAloud: (WatchThreadSummary) -> Unit,
    val onPreviousReadAloud: (WatchThreadSummary) -> Unit,
    val onOpenWatchListItemOnPhone: (WatchListItem) -> Unit = {},
    val onRemoveFromWatchList: (WatchListKind, WatchListItem) -> Unit = { _, _ -> },
)

/**
 * Home, board and thread on a [SwipeDismissableNavHost]: a swipe or back press goes back one screen
 * (a thread to the board it was opened from), and on home closes the app.
 */
@Composable
internal fun WearNavigation(
    snapshot: WatchSnapshot?,
    nowMillis: Long,
    isPhoneReachable: Boolean?,
    statusMessage: String?,
    actions: WearActions,
    notificationAsk: NotificationAskState? = null,
    removingFromWatchList: List<PendingWatchListRemoval> = emptyList(),
) {
    val navController = rememberSwipeDismissableNavController()
    // The nav graph keeps the destination lambdas it was first built with, so they read these
    // states instead of capturing the values.
    val snapshotState = rememberUpdatedState(snapshot)
    val nowState = rememberUpdatedState(nowMillis)
    val reachableState = rememberUpdatedState(isPhoneReachable)
    val statusState = rememberUpdatedState(statusMessage)
    val notificationAskState = rememberUpdatedState(notificationAsk)
    val removingState = rememberUpdatedState(removingFromWatchList)
    val onThreadSelected: (WatchThreadSummary) -> Unit = { thread ->
        if (marksReadWhenOpened(thread)) actions.onMarkThreadRead(thread)
        navController.navigate(WearRoutes.thread(thread.boardUrl, thread.threadId))
    }
    AppScaffold(timeText = { TimeText() }) {
        SwipeDismissableNavHost(navController = navController, startDestination = WearRoutes.HOME) {
            composable(WearRoutes.HOME) {
                val snapshot = snapshotState.value
                val statusMessage = statusState.value
                if (snapshot == null) {
                    EmptySnapshotView(statusMessage = statusMessage, onRequestSync = actions.onRequestSync, notificationAsk = notificationAskState.value)
                } else {
                    HomeView(
                        snapshot = snapshot,
                        nowMillis = nowState.value,
                        isPhoneReachable = reachableState.value,
                        statusMessage = statusState.value,
                        onBoardSelected = { navController.navigate(WearRoutes.board(it.id)) },
                        onThreadSelected = onThreadSelected,
                        onRefresh = actions.onRefresh,
                        onRequestSync = actions.onRequestSync,
                        notificationAsk = notificationAskState.value,
                        onOpenWatchList = { navController.navigate(WearRoutes.WATCH_LIST) },
                    )
                }
            }
            composable(WearRoutes.WATCH_LIST) {
                WatchListDestination(snapshotState.value?.watchList, removingState.value, reachableState.value, statusState.value, actions)
            }
            composable(
                WearRoutes.BOARD,
                arguments = listOf(navArgument(WearRoutes.ARG_BOARD_ID) { type = NavType.StringType })
            ) { entry ->
                val snapshot = snapshotState.value
                val board = snapshot?.findBoard(entry.arguments?.getString(WearRoutes.ARG_BOARD_ID))
                if (snapshot == null || board == null) {
                    MissingItemView()
                } else {
                    BoardThreadsView(
                        board = board,
                        snapshot = snapshot,
                        nowMillis = nowState.value,
                        isPhoneReachable = reachableState.value,
                        statusMessage = statusState.value,
                        onRequestSync = actions.onRequestSync,
                        onOpenBoardOnPhone = actions.onOpenBoardOnPhone,
                        onThreadSelected = onThreadSelected
                    )
                }
            }
            composable(
                WearRoutes.THREAD,
                arguments = listOf(
                    navArgument(WearRoutes.ARG_BOARD_URL) { type = NavType.StringType },
                    navArgument(WearRoutes.ARG_THREAD_ID) { type = NavType.StringType }
                )
            ) { entry ->
                val snapshot = snapshotState.value
                val thread = snapshot?.findThread(
                    entry.arguments?.getString(WearRoutes.ARG_BOARD_URL),
                    entry.arguments?.getString(WearRoutes.ARG_THREAD_ID)
                )
                if (thread == null) {
                    MissingItemView()
                } else {
                    ThreadDetailView(
                        thread = thread,
                        nowMillis = nowState.value,
                        isPhoneReachable = reachableState.value,
                        statusMessage = statusState.value,
                        onRequestSync = actions.onRequestSync,
                        onOpenThreadOnPhone = actions.onOpenThreadOnPhone,
                        onStartReadAloudOnPhone = actions.onStartReadAloud,
                        onPauseReadAloudOnPhone = actions.onPauseReadAloud,
                        onStopReadAloudOnPhone = actions.onStopReadAloud,
                        onNextReadAloudOnPhone = actions.onNextReadAloud,
                        onPreviousReadAloudOnPhone = actions.onPreviousReadAloud,
                        onMarkRead = actions.onMarkThreadRead,
                    )
                }
            }
        }
    }
}

/**
 * Whether opening [thread] marks its replies read: only when what is read in it shows. Under the phone's lock nothing of
 * it shows, so only the thread screen's explicit action marks it read.
 */
internal fun marksReadWhenOpened(thread: WatchThreadSummary): Boolean = !thread.whatIsReadHidden

/** The list, or "not found" when the phone sends none (an older phone, or one no longer in ふたちゃ mode). */
@Composable
private fun WatchListDestination(
    list: com.valoser.futacha.shared.watch.WatchList?,
    removing: List<PendingWatchListRemoval>,
    isPhoneReachable: Boolean?,
    statusMessage: String?,
    actions: WearActions,
) {
    if (list == null) {
        MissingItemView()
    } else {
        WatchListView(
            list = list,
            removing = removing,
            isPhoneReachable = isPhoneReachable,
            statusMessage = statusMessage,
            onOpenOnPhone = actions.onOpenWatchListItemOnPhone,
            onRemove = actions.onRemoveFromWatchList,
            onRequestSync = actions.onRequestSync,
        )
    }
}
