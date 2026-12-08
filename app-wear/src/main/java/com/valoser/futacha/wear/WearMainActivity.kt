package com.valoser.futacha.wear

import androidx.core.content.edit
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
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
        requestNotificationPermissionIfNeeded()
        LegacyDataItemCleanup.runOnce(this)
        setContent {
            FutachaWearApp()
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        if (preferences.getBoolean(KEY_NOTIFICATION_PERMISSION_REQUESTED, false)) return
        preferences.edit {
            putBoolean(KEY_NOTIFICATION_PERMISSION_REQUESTED, true)
        }
        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            REQUEST_POST_NOTIFICATIONS
        )
    }

    private companion object {
        private const val PREFS_NAME = "futacha_wear_permissions"
        private const val KEY_NOTIFICATION_PERMISSION_REQUESTED = "notification_permission_requested"
        private const val REQUEST_POST_NOTIFICATIONS = 37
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
            onPreviousReadAloud = viewModel::previousReadAloud
        )
    }

    MaterialTheme {
        WearNavigation(
            snapshot = snapshot,
            nowMillis = nowMillis,
            isPhoneReachable = viewModel.isPhoneReachable(peer),
            statusMessage = buildWatchStatusNotice(
                statusMessage = statusMessage,
                isPhoneUnsupported = isPhoneUnsupported,
                areNotificationsBlocked = peer.notificationsBlocked,
                peerState = viewModel.peerState(peer, phoneProtocolVersion),
                blockedChannels = peer.blockedNotificationChannels
            ),
            actions = actions
        )
    }
}
