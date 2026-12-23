package com.valoser.futacha.shared.ai

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.takeWhile

/** A Gemini Nano feature's status as ML Kit reports it; null from a client means the check did not answer. */
internal enum class GeminiNanoFeatureStatus { UNAVAILABLE, DOWNLOADABLE, DOWNLOADING, AVAILABLE }

internal sealed interface GeminiNanoDownloadEvent {
    data class Started(val bytesToDownload: Long) : GeminiNanoDownloadEvent
    data class Progress(val totalBytesDownloaded: Long) : GeminiNanoDownloadEvent
    data object Completed : GeminiNanoDownloadEvent
    data class Failed(val message: String?) : GeminiNanoDownloadEvent
}

/**
 * The two ML Kit GenAI models behind the device AI (summarizer and prompt model), seen through
 * the calls the availability check needs. The Android adapter wraps ML Kit; tests use a fake.
 */
internal interface GeminiNanoModelClient {
    suspend fun summaryStatus(): GeminiNanoFeatureStatus?
    /** Returns false when the download did not finish in time. */
    suspend fun downloadSummary(onEvent: (GeminiNanoDownloadEvent) -> Unit): Boolean
    suspend fun promptStatus(): GeminiNanoFeatureStatus?
    suspend fun downloadPrompt(onEvent: (GeminiNanoDownloadEvent) -> Unit)
}

private const val GEMINI_NANO = "Gemini Nano"

/**
 * Checks Gemini Nano and, only when [startDownload] is true, downloads the models that are
 * missing (UI-03, owner decision 2026-12-06: only the futacha mode's download button passes true).
 * A downloadable model is reported with [AiAvailability.isModelDownloadable]; the reason texts
 * stay as before, so the modes that show them unchanged see no difference.
 */
internal suspend fun resolveGeminiNanoAvailability(
    client: GeminiNanoModelClient,
    startDownload: Boolean,
    onProgress: ((AiAvailability) -> Unit)?
): AiAvailability {
    val download = startDownload && onProgress != null
    return when (val summaryStatus = client.summaryStatus()) {
        GeminiNanoFeatureStatus.AVAILABLE -> {
            val promptStatus = client.promptStatus()
            if (download && promptStatus.isDownloadable()) {
                geminiNanoReadyAfterPromptDownload(client, onProgress)
            } else {
                geminiNanoSummaryReady(promptStatus)
            }
        }
        GeminiNanoFeatureStatus.DOWNLOADABLE,
        GeminiNanoFeatureStatus.DOWNLOADING -> {
            if (download) {
                var total: Long? = null
                var failure: String? = null
                val finished = client.downloadSummary { event ->
                    if (event is GeminiNanoDownloadEvent.Started) total = event.bytesToDownload
                    if (event is GeminiNanoDownloadEvent.Failed) failure = summaryDownloadAvailability(event, total).unavailableReason
                    onProgress(summaryDownloadAvailability(event, total))
                }
                val updatedSummaryStatus = client.summaryStatus()
                if (updatedSummaryStatus == GeminiNanoFeatureStatus.AVAILABLE) {
                    if (client.promptStatus().isDownloadable()) {
                        geminiNanoReadyAfterPromptDownload(client, onProgress)
                    } else {
                        geminiNanoSummaryReady(client.promptStatus())
                    }
                } else {
                    // P12-08: "ダウンロード中です" only while it still downloads; a failure keeps its real reason
                    // (the download row showed "ダウンロードできませんでした。…ダウンロード中です" before).
                    val stillDownloading = updatedSummaryStatus == GeminiNanoFeatureStatus.DOWNLOADING
                    // F-3 (as C-8 for the moderation model): a status that does not answer, or a model still
                    // downloadable after the download, has its own reason; without one the row fell back to the last
                    // progress frame, 「…要約モデルを確認中です。」, as the failure.
                    AiAvailability(
                        isAvailable = false,
                        unavailableReason = when {
                            stillDownloading -> "Gemini Nano のモデルをダウンロード中です。完了後に利用できます。"
                            failure != null -> failure
                            !finished -> GEMINI_NANO_DOWNLOAD_TIMED_OUT_TEXT
                            updatedSummaryStatus == null -> "Gemini Nano の要約モデルの状態を確認できませんでした。"
                            else -> "Gemini Nano の要約モデルのダウンロードが完了しませんでした。"
                        },
                        providerLabel = GEMINI_NANO,
                        isDownloadInProgress = stillDownloading,
                        isModelDownloadable = updatedSummaryStatus == GeminiNanoFeatureStatus.DOWNLOADABLE || updatedSummaryStatus == null
                    )
                }
            } else {
                val downloading = summaryStatus == GeminiNanoFeatureStatus.DOWNLOADING
                AiAvailability(
                    isAvailable = false,
                    unavailableReason = if (downloading) {
                        "Gemini Nano のモデルをダウンロード中です。完了後に利用できます。"
                    } else {
                        "Gemini Nano のモデルを準備中です。しばらくしてから再確認してください。"
                    },
                    providerLabel = GEMINI_NANO,
                    isDownloadInProgress = downloading,
                    isModelDownloadable = !downloading
                )
            }
        }
        else -> AiAvailability(
            isAvailable = false,
            unavailableReason = "この端末構成では Gemini Nano 要約を利用できません。",
            providerLabel = GEMINI_NANO
        )
    }
}

private fun GeminiNanoFeatureStatus?.isDownloadable() =
    this == GeminiNanoFeatureStatus.DOWNLOADABLE || this == GeminiNanoFeatureStatus.DOWNLOADING

private fun geminiNanoSummaryReady(promptStatus: GeminiNanoFeatureStatus?) = AiAvailability(
    isAvailable = true,
    supportsThreadSummary = true,
    supportsPostModeration = promptStatus == GeminiNanoFeatureStatus.AVAILABLE,
    providerLabel = GEMINI_NANO,
    isModelDownloadable = promptStatus == GeminiNanoFeatureStatus.DOWNLOADABLE
)

private fun summaryDownloadAvailability(event: GeminiNanoDownloadEvent, total: Long?): AiAvailability = when (event) {
    is GeminiNanoDownloadEvent.Started -> geminiNanoDownloadAvailability("要約モデル", 0L, event.bytesToDownload)
    is GeminiNanoDownloadEvent.Progress -> geminiNanoDownloadAvailability("要約モデル", event.totalBytesDownloaded, total)
    GeminiNanoDownloadEvent.Completed -> AiAvailability(
        isAvailable = false,
        unavailableReason = "Gemini Nano の要約モデルを確認中です。",
        providerLabel = GEMINI_NANO
    )
    is GeminiNanoDownloadEvent.Failed -> AiAvailability(
        isAvailable = false,
        unavailableReason = event.message ?: "Gemini Nano の要約モデルダウンロードに失敗しました。",
        providerLabel = GEMINI_NANO
    )
}

/** One reporter per prompt-model download: it remembers the size the download started with. */
private fun promptDownloadReporter(
    onProgress: ((AiAvailability) -> Unit)?,
    onFailure: (String?) -> Unit = {}
): (GeminiNanoDownloadEvent) -> Unit {
    var total: Long? = null
    return { event ->
        if (event is GeminiNanoDownloadEvent.Started) total = event.bytesToDownload
        val availability = promptDownloadAvailability(event, total)
        if (event is GeminiNanoDownloadEvent.Failed) onFailure(availability.unavailableReason)
        onProgress?.invoke(availability)
    }
}

/**
 * C-8: the result after the button downloaded the moderation model. The summary is ready either way; the moderation
 * model is reported as it stands: still DOWNLOADING (AICore goes on; not "完了しました"), or its status unknown (the
 * check failed: offered again with the reason), or still DOWNLOADABLE with the failure's reason.
 */
private suspend fun geminiNanoReadyAfterPromptDownload(client: GeminiNanoModelClient, onProgress: ((AiAvailability) -> Unit)?): AiAvailability {
    var failure: String? = null
    client.downloadPrompt(promptDownloadReporter(onProgress) { failure = it })
    val status = client.promptStatus()
    val ready = geminiNanoSummaryReady(status)
    return when (status) {
        GeminiNanoFeatureStatus.DOWNLOADING -> ready.copy(isDownloadInProgress = true)
        null -> ready.copy(
            isModelDownloadable = true,
            unavailableReason = failure ?: "Gemini Nano の荒らし判定モデルの状態を確認できませんでした。"
        )
        GeminiNanoFeatureStatus.DOWNLOADABLE -> failure?.let { ready.copy(unavailableReason = it) } ?: ready
        else -> ready
    }
}

private fun promptDownloadAvailability(event: GeminiNanoDownloadEvent, total: Long?): AiAvailability = when (event) {
    is GeminiNanoDownloadEvent.Started ->
        geminiNanoDownloadAvailability("荒らし判定モデル", 0L, event.bytesToDownload, supportsThreadSummary = true)
    is GeminiNanoDownloadEvent.Progress ->
        geminiNanoDownloadAvailability("荒らし判定モデル", event.totalBytesDownloaded, total, supportsThreadSummary = true)
    GeminiNanoDownloadEvent.Completed -> AiAvailability(
        isAvailable = true,
        supportsThreadSummary = true,
        supportsPostModeration = false,
        unavailableReason = "Gemini Nano の荒らし判定モデルを確認中です。",
        providerLabel = GEMINI_NANO
    )
    is GeminiNanoDownloadEvent.Failed -> AiAvailability(
        isAvailable = true,
        supportsThreadSummary = true,
        supportsPostModeration = false,
        unavailableReason = event.message ?: "Gemini Nano の荒らし判定モデルダウンロードに失敗しました。",
        providerLabel = GEMINI_NANO
    )
}

internal fun geminiNanoDownloadAvailability(
    modelLabel: String,
    downloadedBytes: Long?,
    downloadTotalBytes: Long?,
    supportsThreadSummary: Boolean = false
): AiAvailability {
    val progressText = formatGeminiNanoDownloadProgress(downloadedBytes, downloadTotalBytes)
    return AiAvailability(
        isAvailable = supportsThreadSummary,
        supportsThreadSummary = supportsThreadSummary,
        unavailableReason = if (progressText == null) {
            "Gemini Nano の$modelLabel をダウンロード中です。"
        } else {
            "Gemini Nano の$modelLabel をダウンロード中です。$progressText"
        },
        providerLabel = GEMINI_NANO,
        isDownloadInProgress = true,
        downloadedBytes = downloadedBytes,
        downloadTotalBytes = downloadTotalBytes
    )
}

private fun formatGeminiNanoDownloadProgress(downloadedBytes: Long?, downloadTotalBytes: Long?): String? {
    val downloaded = downloadedBytes ?: return null
    val total = downloadTotalBytes ?: return null
    if (total <= 0L) return null
    val percent = com.valoser.futacha.shared.util.wholePercent(downloaded.toDouble() / total.toDouble())
    return "$percent%"
}

/**
 * P12-08: a screen that starts watching the availability while the futacha settings' download runs follows its
 * progress until it ends, instead of one frozen frame; the caller then checks the availability afresh.
 */
internal suspend fun followRunningModelDownload(
    active: kotlinx.coroutines.flow.StateFlow<AiAvailability?>,
    send: suspend (AiAvailability) -> Unit
) {
    active.takeWhile { it != null }.filterNotNull().collect { send(it) }
}

internal const val GEMINI_NANO_DOWNLOAD_TIMED_OUT_TEXT = "Gemini Nano のモデルのダウンロードが時間内に終わりませんでした。"

/**
 * F-2: the download request's client deadline (15 minutes) ended. AICore may still be fetching the model: while the
 * status check ([check], never starting a download) says DOWNLOADING, that is passed on as progress and checked again
 * after [pauseMillis], up to [maxChecks] times; a download still running then is handed back in progress (the status
 * row follows it). A ready model is returned as it is; a check that never answers or never saw the download running
 * ends with the time-out text as before.
 */
internal suspend fun followGeminiNanoDownloadAfterTimeout(
    check: suspend () -> AiAvailability?,
    send: suspend (AiAvailability) -> Unit,
    pauseMillis: Long = 30_000L,
    maxChecks: Int = 120
): AiAvailability {
    val timedOut = AiAvailability(isAvailable = false, unavailableReason = GEMINI_NANO_DOWNLOAD_TIMED_OUT_TEXT, providerLabel = GEMINI_NANO)
    var running: AiAvailability? = null
    for (index in 0 until maxChecks.coerceAtLeast(1)) {
        if (index > 0) delay(pauseMillis)
        val status = check() ?: return running ?: timedOut
        if (!status.isDownloadInProgress) {
            return if (status.isAvailable || running != null) status else timedOut
        }
        running = status
        send(status)
    }
    return running ?: timedOut
}
