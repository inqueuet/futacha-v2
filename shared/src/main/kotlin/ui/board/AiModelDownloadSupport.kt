package com.valoser.futacha.shared.ui.board

import kotlinx.coroutines.flow.emitAll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.ai.AiAvailability
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The futacha mode's device-model download, as its settings row shows it (UI-03). */
internal sealed interface AiModelDownloadState {
    /** Nothing to offer: the model is ready, unavailable, being fetched by AICore, or not checked yet. */
    data object Idle : AiModelDownloadState
    /** The model can be downloaded: the button is shown. */
    data object Offered : AiModelDownloadState
    data class Downloading(val downloadedBytes: Long? = null, val totalBytes: Long? = null) : AiModelDownloadState {
        val progress: Float?
            get() {
                val done = downloadedBytes ?: return null
                val total = totalBytes?.takeIf { it > 0L } ?: return null
                return (done.toDouble() / total).coerceIn(0.0, 1.0).toFloat()
            }
    }
    data class Failed(val reason: String?) : AiModelDownloadState
    data object Completed : AiModelDownloadState
}

/**
 * Owner decision 2026-12-06 (UI-03): the model download starts only from [startDownload], i.e.
 * the user's button. Availability checks ([onAvailability]) only decide whether the button is
 * offered; nothing here downloads on its own.
 */
internal class AiModelDownloadController(
    private val scope: CoroutineScope,
    // F-4: the state the download job (another thread) and the availability checks (main) both write; tests pass their own.
    private val _state: MutableStateFlow<AiModelDownloadState>,
    private val download: () -> Flow<AiAvailability>
) {
    constructor(scope: CoroutineScope, download: () -> Flow<AiAvailability> = { emptyFlow() }) :
        this(scope, MutableStateFlow(AiModelDownloadState.Idle), download)

    val state: StateFlow<AiModelDownloadState> = _state.asStateFlow()
    private var job: Job? = null

    fun onAvailability(availability: AiAvailability) {
        val offer = availability.isModelDownloadable && !availability.isDownloadInProgress
        // F-4: one atomic step; a separate read and write could put back Downloading over the job's last state.
        _state.update { current ->
            when (current) {
                is AiModelDownloadState.Downloading -> current
                // F-2: AICore reports the model still downloading (it went on after our wait): not a failure.
                is AiModelDownloadState.Failed ->
                    if (availability.isDownloadInProgress || (availability.isAvailable && !availability.isModelDownloadable)) {
                        AiModelDownloadState.Idle
                    } else {
                        current
                    }
                AiModelDownloadState.Completed -> if (offer) AiModelDownloadState.Offered else current
                AiModelDownloadState.Idle, AiModelDownloadState.Offered ->
                    if (offer) AiModelDownloadState.Offered else AiModelDownloadState.Idle
            }
        }
    }

    /** Leaving the row: a finished download's "完了しました" is not shown again next time; a failure stays. */
    fun forgetCompleted() {
        _state.compareAndSet(AiModelDownloadState.Completed, AiModelDownloadState.Idle)
    }

    /** The button: only an offered or failed download can be (re)started. [download] runs in this controller's scope. */
    fun startDownload(download: () -> Flow<AiAvailability> = this.download) {
        val current = _state.value
        if (current != AiModelDownloadState.Offered && current !is AiModelDownloadState.Failed) return
        if (job?.isActive == true) return
        if (!_state.compareAndSet(current, AiModelDownloadState.Downloading())) return
        job = scope.launch {
            var last: AiAvailability? = null
            var lastFailureText: String? = null
            try {
                download().collect { progress ->
                    last = progress
                    if (progress.isDownloadInProgress) {
                        _state.value = AiModelDownloadState.Downloading(progress.downloadedBytes, progress.downloadTotalBytes)
                    } else if (!progress.isAvailable || !progress.isModelDownloadable) {
                        progress.unavailableReason?.let { lastFailureText = it }
                    }
                }
                _state.value = finalState(last, lastFailureText)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = AiModelDownloadState.Failed(e.message)
            }
        }
    }

    private fun finalState(last: AiAvailability?, lastText: String?): AiModelDownloadState = when {
        last == null -> AiModelDownloadState.Failed(null)
        last.isAvailable && !last.isModelDownloadable && !last.isDownloadInProgress -> AiModelDownloadState.Completed
        // AICore keeps fetching after our wait ended: the status row reports it from here.
        last.isDownloadInProgress -> AiModelDownloadState.Idle
        else -> AiModelDownloadState.Failed(last.unavailableReason ?: lastText)
    }
}

/**
 * P12-08: the futacha settings' download, one per process. Its scope outlives the settings row (a LazyColumn item):
 * scrolling the row away, rotating or leaving the settings no longer cancels a download of hundreds of MB, and the
 * row shows the running download again when it comes back.
 */
internal object AiModelDownloads {
    val controller = AiModelDownloadController(CoroutineScope(SupervisorJob() + Dispatchers.Default))
}

/** The settings row's download: the process's controller (P12-08); leaving the row forgets a finished one. */
@Composable
internal fun rememberAiModelDownload(): AiModelDownloadController {
    val controller = AiModelDownloads.controller
    DisposableEffect(controller) { onDispose { controller.forgetCompleted() } }
    return controller
}

/** "1.2 GB" / "350 MB" for the download row; sizes come only from the download itself. */
internal fun formatAiModelDownloadBytes(bytes: Long): String = formatSize(bytes)

internal fun aiModelDownloadProgressText(state: AiModelDownloadState.Downloading): String {
    val done = state.downloadedBytes
    val total = state.totalBytes?.takeIf { it > 0L }
    return when {
        done != null && total != null ->
            "モデルをダウンロード中… ${formatAiModelDownloadBytes(done)} / ${formatAiModelDownloadBytes(total)}（${com.valoser.futacha.shared.util.wholePercent((state.progress ?: 0f).toDouble())}%）"
        else -> "モデルをダウンロード中…"
    }
}

internal const val AI_MODEL_DOWNLOAD_OFFER_TEXT =
    "端末AI（Gemini Nano）のモデルがまだこの端末にありません。ダウンロードすると要約と荒らし判定を端末内で利用できます。通信量が多くなることがあるため、Wi-Fi 接続時のダウンロードをおすすめします。"
internal const val AI_MODEL_DOWNLOAD_COMPLETED_TEXT = "モデルのダウンロードが完了しました。"
internal const val AI_MODEL_DOWNLOAD_REQUIRED_TEXT = "「AIの利用状況」でモデルをダウンロードすると利用できます。"

internal fun aiModelDownloadFailedText(reason: String?): String =
    if (reason.isNullOrBlank()) "モデルをダウンロードできませんでした。" else "モデルをダウンロードできませんでした。$reason"

/**
 * The futacha settings' "AIの利用状況" text while a download is offered, running, failed or done.
 * [onDownload] is the only way a download starts (UI-03).
 */
@Composable
internal fun AiModelDownloadStatus(state: AiModelDownloadState, onDownload: () -> Unit) {
    val textStyle = MaterialTheme.typography.bodySmall
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (state) {
            AiModelDownloadState.Idle -> Unit
            AiModelDownloadState.Offered -> {
                Text(AI_MODEL_DOWNLOAD_OFFER_TEXT, style = textStyle, color = textColor)
                FilledTonalButton(onClick = onDownload, modifier = Modifier.testTag("ai-model-download")) {
                    Text("モデルをダウンロード")
                }
            }
            is AiModelDownloadState.Downloading -> {
                Text(aiModelDownloadProgressText(state), style = textStyle, color = textColor)
                val progress = state.progress
                if (progress == null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }
            }
            is AiModelDownloadState.Failed -> {
                Text(aiModelDownloadFailedText(state.reason), style = textStyle, color = MaterialTheme.colorScheme.error)
                FilledTonalButton(onClick = onDownload, modifier = Modifier.testTag("ai-model-download")) {
                    Text("再試行")
                }
            }
            AiModelDownloadState.Completed -> Text(AI_MODEL_DOWNLOAD_COMPLETED_TEXT, style = textStyle, color = textColor)
        }
    }
}

/**
 * A download that makes its own service and closes it when the download ends (its answer, a failure or a cancel): the
 * download outlives the settings row, so it must not use the row's service, which the row closes when it leaves the
 * screen (scrolled away, rotated, the settings left) and stopped the download half way.
 */
internal fun downloadWithItsOwnService(
    makeService: () -> com.valoser.futacha.shared.ai.OnDeviceAiService,
): () -> kotlinx.coroutines.flow.Flow<com.valoser.futacha.shared.ai.AiAvailability> = {
    kotlinx.coroutines.flow.flow {
        val owned = makeService()
        try {
            emitAll(owned.downloadModel())
        } finally {
            owned.close()
        }
    }
}
