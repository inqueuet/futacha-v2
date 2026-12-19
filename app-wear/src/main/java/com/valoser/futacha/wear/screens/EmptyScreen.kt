package com.valoser.futacha.wear.screens

import androidx.compose.runtime.Composable
import com.valoser.futacha.wear.NotificationAskState
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.Text

@Composable
internal fun EmptySnapshotView(
    statusMessage: String?,
    onRequestSync: () -> Unit,
    notificationAsk: NotificationAskState? = null
) {
    WearListScreen(
        edgeButton = { EdgeButton(onClick = onRequestSync) { Text("同期要求", maxLines = 1) } }
    ) {
        item { ScreenTitle("futacha") }
        item { CenterText("スマホと同期してください") }
        statusNoticeItems(statusMessage)
        notificationAskItems(notificationAsk)
    }
}
