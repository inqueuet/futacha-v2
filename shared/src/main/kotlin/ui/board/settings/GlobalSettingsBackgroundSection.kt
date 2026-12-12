package com.valoser.futacha.shared.ui.board.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import com.valoser.futacha.shared.ui.board.FutachaArchiveReportSettingRow
import com.valoser.futacha.shared.ui.board.SettingsSection
@Composable
internal fun GlobalSettingsBackgroundSection(
    text: GlobalSettingsBehaviorText,
    isUpdateCheckEnabled: Boolean,
    onUpdateCheckChanged: (Boolean) -> Unit,
    isBackgroundRefreshEnabled: Boolean,
    onBackgroundRefreshChanged: (Boolean) -> Unit,
    isWatchAlertEnabled: Boolean,
    onWatchAlertChanged: (Boolean) -> Unit,
    isLightweightModeEnabled: Boolean,
    onLightweightModeChanged: (Boolean) -> Unit
) {
    SettingsSection(
        title = "バックグラウンド・通信",
        icon = Icons.Rounded.History,
        description = "自動更新、通信量に関わる動作をまとめています。"
    ) {
        SharedSettingsLink("network", "ネットワーク", "キャッシュサーバー・画像の同時取得・サムネイルの高画質表示")
        SharedSettingsLink("background", "タブの自動確認", "生存確認・更新確認の通信条件")
        SharedSettingsLink("watcher", "巡回管理", "キーワード・自動巡回・通知・にじろぐ連携")
        ListItem(
            headlineContent = { Text("アップデート確認") },
            supportingContent = {
                Text(
                    text = "OFFでは通常の更新案内を停止します。公開から7日以上、またはAndroidでGoogle Playの重要度4以上の緊急更新はOFFでも表示します。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            trailingContent = {
                Switch(
                    checked = isUpdateCheckEnabled,
                    onCheckedChange = null
                )
            },
            // Owner 2026-12-09 (standard parts): the whole row is the switch, for a tap on its words and for TalkBack.
            modifier = Modifier.fillMaxWidth()
                .toggleable(
                    value = isUpdateCheckEnabled,
                    role = Role.Switch,
                    onValueChange = {
                        onUpdateCheckChanged(it)
                    }
                )
        )
        HorizontalDivider()
        ListItem(
            headlineContent = { Text("バックグラウンド更新") },
            supportingContent = {
                Text(
                    text = text.backgroundRefreshDescription,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            trailingContent = {
                Switch(
                    checked = isBackgroundRefreshEnabled,
                    onCheckedChange = null
                )
            },
            // Owner 2026-12-09 (standard parts): the whole row is the switch, for a tap on its words and for TalkBack.
            modifier = Modifier.fillMaxWidth()
                .toggleable(
                    value = isBackgroundRefreshEnabled,
                    role = Role.Switch,
                    onValueChange = {
                        onBackgroundRefreshChanged(it)
                    }
                )
        )
        HorizontalDivider()
        ListItem(
            headlineContent = { Text("監視ワード自動アラート") },
            supportingContent = {
                Text(
                    text = "ONにすると定期的に登録板のカタログを確認し、板ごとの監視ワードに一致した新着スレを通知します。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            trailingContent = {
                Switch(
                    checked = isWatchAlertEnabled,
                    onCheckedChange = null
                )
            },
            // Owner 2026-12-09 (standard parts): the whole row is the switch, for a tap on its words and for TalkBack.
            modifier = Modifier.fillMaxWidth()
                .toggleable(
                    value = isWatchAlertEnabled,
                    role = Role.Switch,
                    onValueChange = {
                        onWatchAlertChanged(it)
                    }
                )
        )
        HorizontalDivider()
        ListItem(
            headlineContent = { Text("軽量モード") },
            supportingContent = {
                Text(
                    text = "画像キャッシュを小さくし、並列ダウンロードや履歴更新の同時実行数を抑えます。低スペック端末では自動でONになります。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            trailingContent = {
                Switch(
                    checked = isLightweightModeEnabled,
                    onCheckedChange = null
                )
            },
            // Owner 2026-12-09 (standard parts): the whole row is the switch, for a tap on its words and for TalkBack.
            modifier = Modifier.fillMaxWidth()
                .toggleable(
                    value = isLightweightModeEnabled,
                    role = Role.Switch,
                    onValueChange = {
                        onLightweightModeChanged(it)
                    }
                )
        )
        FutachaArchiveReportSettingRow()
    }
}
