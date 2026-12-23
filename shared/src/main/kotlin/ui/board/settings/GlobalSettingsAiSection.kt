package com.valoser.futacha.shared.ui.board.settings

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.ai.AiAvailability
import com.valoser.futacha.shared.util.AppDispatchers
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import com.valoser.futacha.shared.ui.board.AI_MODEL_DOWNLOAD_REQUIRED_TEXT
import com.valoser.futacha.shared.ui.board.ALPHA_AI_COMMAND_ENABLED
import com.valoser.futacha.shared.ui.board.ALPHA_AI_POST_FILTER_ENABLED
import com.valoser.futacha.shared.ui.board.AiModelDownloadState
import com.valoser.futacha.shared.ui.board.AiModelDownloadStatus
import com.valoser.futacha.shared.ui.board.OpenAiConnectionControls
import com.valoser.futacha.shared.ui.board.aiCommandSettingDescription
import com.valoser.futacha.shared.ui.board.aiLocalProcessingDescription
import com.valoser.futacha.shared.ui.board.aiPostFilterSettingDescription
import com.valoser.futacha.shared.ui.board.isAiPostFilterFeatureAvailable
import com.valoser.futacha.shared.ui.board.isThreadSummaryFeatureAvailable
import com.valoser.futacha.shared.ui.board.rememberAiModelDownload
import com.valoser.futacha.shared.ui.board.rememberSelectedAiService
import com.valoser.futacha.shared.ui.board.threadSummarySettingDescription
import com.valoser.futacha.shared.ui.board.SettingsSection


@Composable
internal fun GlobalSettingsAiSection(
    aiAvailability: AiAvailability,
    isThreadSummaryModeEnabled: Boolean,
    onThreadSummaryModeChanged: (Boolean) -> Unit,
    isAiPostFilterEnabled: Boolean,
    onAiPostFilterChanged: (Boolean) -> Unit,
    isAiCommandEnabled: Boolean,
    onAiCommandChanged: (Boolean) -> Unit
) {
    SettingsSection(
        title = "AI・補助機能",
        icon = Icons.Rounded.Psychology,
        description = "要約・判定のAI接続先とアプリ操作を設定します。"
    ) {
        // Opening this section must allow enabling an initially OFF feature.
        // Normal board/catalog startup still does not bind the optional AI service.
        val platformContext = LocalPlatformContext.current
        val service = rememberSelectedAiService(platformContext)
        // The download outlives this row: it takes a service of its own (an injected one is its provider's), not [service],
        // which closes when the row leaves the screen.
        val injectedService = com.valoser.futacha.shared.ui.board.LocalFutachaAiService.current
        val appContext = platformContext?.applicationContext
        // UI-03 (owner decision 2026-12-06): the model download starts only from the button.
        val modelDownload = rememberAiModelDownload()
        val modelDownloadState by modelDownload.state.collectAsStateWithLifecycle()
        val settingsAvailability = rememberAiSettingsAvailability(service, aiAvailability, modelDownloadState)
        LaunchedEffect(modelDownload, settingsAvailability) { modelDownload.onAvailability(settingsAvailability) }
        GlobalSettingsAiControls(
            aiAvailability = settingsAvailability,
            modelDownloadState = modelDownloadState,
            onModelDownload = {
                modelDownload.startDownload(
                    injectedService?.let { injected -> { injected.downloadModel() } }
                        ?: com.valoser.futacha.shared.ui.board.downloadWithItsOwnService { com.valoser.futacha.shared.ai.createOnDeviceAiService(appContext) }
                )
            },
            isThreadSummaryModeEnabled = isThreadSummaryModeEnabled,
            onThreadSummaryModeChanged = onThreadSummaryModeChanged,
            isAiPostFilterEnabled = isAiPostFilterEnabled,
            onAiPostFilterChanged = onAiPostFilterChanged,
            isAiCommandEnabled = isAiCommandEnabled,
            onAiCommandChanged = onAiCommandChanged
        )
    }
}

/**
 * The AI section's availability, checked when the section opens, when the app's availability changes, and (C-9)
 * whenever a download ends however it ends: before, only a completed one re-checked, so a download AICore went on with
 * after the wait (Downloading -> Idle) left the row on the old 「準備中…」 text without its progress.
 */
@Composable
internal fun rememberAiSettingsAvailability(
    service: com.valoser.futacha.shared.ai.OnDeviceAiService,
    aiAvailability: AiAvailability,
    modelDownloadState: AiModelDownloadState
): AiAvailability {
    var settingsAvailability by remember(service) {
        mutableStateOf(AiAvailability(false, "AIを確認中です。"))
    }
    LaunchedEffect(service, aiAvailability, modelDownloadState is AiModelDownloadState.Downloading) {
        settingsAvailability = try {
            withContext(AppDispatchers.io) { service.getAvailability() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            AiAvailability(false, "AIの利用状況を確認できませんでした。設定を開き直してください。")
        }
    }
    return settingsAvailability
}


@Composable
private fun GlobalSettingsAiControls(
    aiAvailability: AiAvailability,
    modelDownloadState: AiModelDownloadState,
    onModelDownload: () -> Unit,
    isThreadSummaryModeEnabled: Boolean,
    onThreadSummaryModeChanged: (Boolean) -> Unit,
    isAiPostFilterEnabled: Boolean,
    onAiPostFilterChanged: (Boolean) -> Unit,
    isAiCommandEnabled: Boolean,
    onAiCommandChanged: (Boolean) -> Unit
) {
    // While a download is offered or running, the rows point at it instead of repeating "準備中".
    val featureAvailability = when (modelDownloadState) {
        AiModelDownloadState.Idle, AiModelDownloadState.Completed -> aiAvailability
        else -> aiAvailability.copy(unavailableReason = AI_MODEL_DOWNLOAD_REQUIRED_TEXT)
    }
    val summaryEnabled = isThreadSummaryFeatureAvailable(aiAvailability)
    val postFilterEnabled = isAiPostFilterFeatureAvailable(aiAvailability)
    OpenAiConnectionControls()
    ListItem(
        leadingContent = {
            Icon(
                imageVector = Icons.Rounded.Psychology,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        headlineContent = { Text("AIの利用状況") },
        supportingContent = {
            if (modelDownloadState != AiModelDownloadState.Idle) {
                AiModelDownloadStatus(modelDownloadState, onModelDownload)
            } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = aiAvailability.unavailableReason
                        ?: aiAvailability.providerLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (aiAvailability.isDownloadInProgress) {
                    val progress = aiAvailability.downloadProgress
                    if (progress == null) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        },
        modifier = Modifier.fillMaxWidth()
    )
    ListItem(
        headlineContent = { Text("本文の処理先") },
        supportingContent = {
            Text(
                text = if (aiAvailability.isExternalService) "外部サービスを選んだ機能は本文をOpenAIへ送信します（表示中の本文だけを送ります。NGで隠したレスと隠し文字は送りません）。端末内AIを選んだ機能は端末内で処理します。"
                    else aiLocalProcessingDescription(aiAvailability.providerLabel),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        modifier = Modifier.fillMaxWidth()
    )
    ListItem(
        headlineContent = { Text("AIアプリ操作（アルファ版）") },
        supportingContent = {
            Text(
                text = aiCommandSettingDescription(aiAvailability, isAiCommandEnabled),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        trailingContent = {
            Switch(
                checked = isAiCommandEnabled && ALPHA_AI_COMMAND_ENABLED,
                enabled = ALPHA_AI_COMMAND_ENABLED,
                onCheckedChange = null
            )
        },
        // Owner 2026-12-09 (standard parts): the whole row is the switch, for a tap on its words and for TalkBack.
        modifier = Modifier.fillMaxWidth()
            .toggleable(
                value = isAiCommandEnabled && ALPHA_AI_COMMAND_ENABLED,
                enabled = ALPHA_AI_COMMAND_ENABLED,
                role = Role.Switch,
                onValueChange = {
                    if (ALPHA_AI_COMMAND_ENABLED) {
                        onAiCommandChanged(it)
                    }
                }
            )
    )
    ListItem(
        headlineContent = { Text("スレ要約モード") },
        supportingContent = {
            Text(
                text = threadSummarySettingDescription(featureAvailability),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        trailingContent = {
            Switch(
                checked = isThreadSummaryModeEnabled && summaryEnabled,
                enabled = summaryEnabled,
                onCheckedChange = null
            )
        },
        // Owner 2026-12-09 (standard parts): the whole row is the switch, for a tap on its words and for TalkBack.
        modifier = Modifier.fillMaxWidth().testTag("ai-summary-enabled")
            .toggleable(
                value = isThreadSummaryModeEnabled && summaryEnabled,
                enabled = summaryEnabled,
                role = Role.Switch,
                onValueChange = {
                    onThreadSummaryModeChanged(it)
                }
            )
    )
    ListItem(
        headlineContent = { Text("荒らし非表示（アルファ版）") },
        supportingContent = {
            Text(
                text = aiPostFilterSettingDescription(featureAvailability),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        trailingContent = {
            Switch(
                checked = isAiPostFilterEnabled && postFilterEnabled && ALPHA_AI_POST_FILTER_ENABLED,
                enabled = postFilterEnabled && ALPHA_AI_POST_FILTER_ENABLED,
                onCheckedChange = null
            )
        },
        // Owner 2026-12-09 (standard parts): the whole row is the switch, for a tap on its words and for TalkBack.
        modifier = Modifier.fillMaxWidth().testTag("ai-moderation-enabled")
            .toggleable(
                value = isAiPostFilterEnabled && postFilterEnabled && ALPHA_AI_POST_FILTER_ENABLED,
                enabled = postFilterEnabled && ALPHA_AI_POST_FILTER_ENABLED,
                role = Role.Switch,
                onValueChange = {
                    if (ALPHA_AI_POST_FILTER_ENABLED) {
                        onAiPostFilterChanged(it)
                    }
                }
            )
    )
}
