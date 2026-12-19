package com.valoser.futacha.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.wear.compose.material3.MaterialTheme
import dagger.hilt.android.AndroidEntryPoint
import com.valoser.futacha.wear.nav.WearActions
import com.valoser.futacha.wear.nav.WearNavigation
import com.valoser.futacha.wear.sync.LegacyDataItemCleanup

@AndroidEntryPoint
class WearMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LegacyDataItemCleanup.runOnce(this)
        setContent {
            FutachaWearApp()
        }
    }
}

@Composable
private fun FutachaWearApp(viewModel: WearViewModel = viewModel()) {
    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val statusMessage by viewModel.statusMessage.collectAsStateWithLifecycle()
    val isPhoneUnsupported by viewModel.isPhoneUnsupported.collectAsStateWithLifecycle()
    val phoneProtocolVersion by viewModel.phoneProtocolVersion.collectAsStateWithLifecycle()
    val peer by viewModel.peer.collectAsStateWithLifecycle()
    val nowMillis by viewModel.nowMillis.collectAsStateWithLifecycle()
    val removingFromWatchList by viewModel.removingFromWatchList.collectAsStateWithLifecycle()

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(viewModel, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.watchPhoneWhileVisible() }
    }
    val actions = remember(viewModel) {
        WearActions(
            onMarkThreadRead = viewModel::markThreadRead,
            onRefresh = viewModel::refresh,
            onRequestSync = viewModel::requestSync,
            onOpenBoardOnPhone = viewModel::openBoardOnPhone,
            onOpenThreadOnPhone = viewModel::openThreadOnPhone,
            onStartReadAloud = viewModel::startReadAloud,
            onPauseReadAloud = viewModel::pauseReadAloud,
            onStopReadAloud = viewModel::stopReadAloud,
            onNextReadAloud = viewModel::nextReadAloud,
            onPreviousReadAloud = viewModel::previousReadAloud,
            onOpenWatchListItemOnPhone = viewModel::openWatchListItemOnPhone,
            onRemoveFromWatchList = viewModel::removeFromWatchList,
        )
    }

    // The permission request explains itself on the home screen; the plain "通知がオフ" line then says nothing more.
    val notificationAsk = rememberNotificationAsk()
    MaterialTheme {
        WearNavigation(
            snapshot = snapshot,
            nowMillis = nowMillis,
            isPhoneReachable = viewModel.isPhoneReachable(peer),
            statusMessage = buildWatchStatusNotice(
                statusMessage = statusMessage,
                isPhoneUnsupported = isPhoneUnsupported,
                areNotificationsBlocked = peer.notificationsBlocked && notificationAsk.ui == null,
                peerState = viewModel.peerState(peer, phoneProtocolVersion),
                blockedChannels = peer.blockedNotificationChannels
            ),
            actions = actions,
            notificationAsk = notificationAsk,
            removingFromWatchList = removingFromWatchList,
        )
    }
}
