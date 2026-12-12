package com.valoser.futacha.shared.ui.board.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.valoser.futacha.shared.audio.TextSpeaker
import com.valoser.futacha.shared.audio.createTextSpeaker
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import kotlinx.serialization.json.Json
import com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures

internal data class ThreadScreenPlatformRuntimeBindings(
    val archiveSearchJson: Json,
    val externalUrlLauncher: (String) -> Unit,
    val handleUrlClick: (String) -> Unit,
    val textSpeaker: TextSpeaker
)

@Composable
internal fun rememberThreadScreenPlatformRuntimeBindings(
    platformContext: android.content.Context?,
    onRegisteredThreadUrlClick: (String) -> Boolean
): ThreadScreenPlatformRuntimeBindings {
    val externalUrlLauncher = rememberUrlLauncher()
    val handleUrlClick = remember(onRegisteredThreadUrlClick, externalUrlLauncher) {
        { url: String ->
            handleThreadUrlClick(
                url = url,
                onRegisteredThreadUrlClick = onRegisteredThreadUrlClick,
                onLaunchExternalUrl = externalUrlLauncher
            )
        }
    }
    val archiveSearchJson = remember { Json { ignoreUnknownKeys = true } }
    val speechRuntime = com.valoser.futacha.shared.audio.LocalSpeechRuntime.current
    val textSpeaker = remember(platformContext, speechRuntime) { createTextSpeaker(platformContext, speechRuntime) }
    val speechSettings = com.valoser.futacha.shared.audio.speechSettingsFromPreferences(LocalFutachaSharedFeatures.current?.preferences.orEmpty())
    androidx.compose.runtime.SideEffect { textSpeaker.configure(speechSettings) }
    return remember(
        archiveSearchJson,
        externalUrlLauncher,
        handleUrlClick,
        textSpeaker
    ) {
        ThreadScreenPlatformRuntimeBindings(
            archiveSearchJson = archiveSearchJson,
            externalUrlLauncher = externalUrlLauncher,
            handleUrlClick = handleUrlClick,
            textSpeaker = textSpeaker
        )
    }
}

internal fun handleThreadUrlClick(
    url: String,
    onRegisteredThreadUrlClick: (String) -> Boolean,
    onLaunchExternalUrl: (String) -> Unit
) {
    val openedInApp = onRegisteredThreadUrlClick(url)
    if (!openedInApp) {
        onLaunchExternalUrl(url)
    }
}
