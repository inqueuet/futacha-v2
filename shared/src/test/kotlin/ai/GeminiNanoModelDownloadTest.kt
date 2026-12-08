package com.valoser.futacha.shared.ai

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.*

/**
 * UI-03 (owner decision 2026-12-06): Gemini Nano is downloaded only when the user presses the
 * futacha mode's button. The availability check alone never downloads and reports a downloadable
 * model with the same reason text as before (the frozen modes show it unchanged).
 */
class GeminiNanoModelDownloadTest {
    private class FakeModelClient(
        var summary: GeminiNanoFeatureStatus?,
        var prompt: GeminiNanoFeatureStatus?,
        private val summaryEvents: List<GeminiNanoDownloadEvent> = listOf(
            GeminiNanoDownloadEvent.Started(1_000L),
            GeminiNanoDownloadEvent.Progress(500L),
            GeminiNanoDownloadEvent.Completed
        ),
        private val summaryDownloadSucceeds: Boolean = true,
        private val promptDownloadSucceeds: Boolean = true
    ) : GeminiNanoModelClient {
        var summaryDownloads = 0
        var promptDownloads = 0
        override suspend fun summaryStatus() = summary
        override suspend fun downloadSummary(onEvent: (GeminiNanoDownloadEvent) -> Unit): Boolean {
            summaryDownloads++
            summaryEvents.forEach(onEvent)
            if (summaryDownloadSucceeds) summary = GeminiNanoFeatureStatus.AVAILABLE
            return summaryDownloadSucceeds
        }
        override suspend fun promptStatus() = prompt
        override suspend fun downloadPrompt(onEvent: (GeminiNanoDownloadEvent) -> Unit) {
            promptDownloads++
            onEvent(GeminiNanoDownloadEvent.Started(200L))
            if (promptDownloadSucceeds) {
                onEvent(GeminiNanoDownloadEvent.Completed)
                prompt = GeminiNanoFeatureStatus.AVAILABLE
            } else {
                onEvent(GeminiNanoDownloadEvent.Failed("network"))
            }
        }
    }

    @Test fun aCheckWithoutTheButtonNeverDownloads() = runBlocking {
        val client = FakeModelClient(GeminiNanoFeatureStatus.DOWNLOADABLE, GeminiNanoFeatureStatus.DOWNLOADABLE)
        val progress = mutableListOf<AiAvailability>()
        val result = resolveGeminiNanoAvailability(client, startDownload = false, onProgress = { progress += it })
        assertEquals(0, client.summaryDownloads)
        assertEquals(0, client.promptDownloads)
        assertTrue(progress.isEmpty())
        assertFalse(result.isAvailable)
        assertTrue(result.isModelDownloadable)
        assertFalse(result.isDownloadInProgress)
        assertEquals("Gemini Nano のモデルを準備中です。しばらくしてから再確認してください。", result.unavailableReason)
    }

    @Test fun aReadySummaryWithADownloadablePromptModelIsOfferedButNotDownloaded() = runBlocking {
        val client = FakeModelClient(GeminiNanoFeatureStatus.AVAILABLE, GeminiNanoFeatureStatus.DOWNLOADABLE)
        val result = resolveGeminiNanoAvailability(client, startDownload = false, onProgress = null)
        assertEquals(0, client.promptDownloads)
        assertTrue(result.isAvailable && result.supportsThreadSummary)
        assertFalse(result.supportsPostModeration)
        assertTrue(result.isModelDownloadable)
        assertNull(result.unavailableReason)
    }

    @Test fun downloadingAndUnavailableAndAvailableAreNotOffered() = runBlocking {
        val downloading = resolveGeminiNanoAvailability(FakeModelClient(GeminiNanoFeatureStatus.DOWNLOADING, null), false, null)
        assertTrue(downloading.isDownloadInProgress)
        assertFalse(downloading.isModelDownloadable)
        assertEquals("Gemini Nano のモデルをダウンロード中です。完了後に利用できます。", downloading.unavailableReason)
        val unavailable = resolveGeminiNanoAvailability(FakeModelClient(GeminiNanoFeatureStatus.UNAVAILABLE, null), false, null)
        assertFalse(unavailable.isModelDownloadable)
        assertEquals("この端末構成では Gemini Nano 要約を利用できません。", unavailable.unavailableReason)
        val timedOut = resolveGeminiNanoAvailability(FakeModelClient(null, null), false, null)
        assertFalse(timedOut.isModelDownloadable)
        val available = resolveGeminiNanoAvailability(
            FakeModelClient(GeminiNanoFeatureStatus.AVAILABLE, GeminiNanoFeatureStatus.AVAILABLE), false, null
        )
        assertTrue(available.isAvailable && available.supportsThreadSummary && available.supportsPostModeration)
        assertFalse(available.isModelDownloadable)
    }

    @Test fun theButtonDownloadsBothModelsWithProgressAndEndsReady() = runBlocking {
        val client = FakeModelClient(GeminiNanoFeatureStatus.DOWNLOADABLE, GeminiNanoFeatureStatus.DOWNLOADABLE)
        val progress = mutableListOf<AiAvailability>()
        val result = resolveGeminiNanoAvailability(client, startDownload = true, onProgress = { progress += it })
        assertEquals(1, client.summaryDownloads)
        assertEquals(1, client.promptDownloads)
        val half = progress.first { it.downloadedBytes == 500L }
        assertEquals(1_000L, half.downloadTotalBytes, "the size is the one the download reported")
        assertEquals(0.5f, half.downloadProgress)
        assertTrue(half.isDownloadInProgress)
        assertTrue(result.isAvailable && result.supportsThreadSummary && result.supportsPostModeration)
        assertFalse(result.isModelDownloadable)
    }

    @Test fun aFailedPromptDownloadStaysDownloadable() = runBlocking {
        val client = FakeModelClient(GeminiNanoFeatureStatus.AVAILABLE, GeminiNanoFeatureStatus.DOWNLOADABLE, promptDownloadSucceeds = false)
        val progress = mutableListOf<AiAvailability>()
        val result = resolveGeminiNanoAvailability(client, startDownload = true, onProgress = { progress += it })
        assertEquals("network", progress.last().unavailableReason)
        assertTrue(result.isModelDownloadable)
        assertFalse(result.supportsPostModeration)
    }

    @Test fun anUnfinishedSummaryDownloadIsReportedAsItStands() = runBlocking {
        val client = FakeModelClient(GeminiNanoFeatureStatus.DOWNLOADABLE, null, summaryDownloadSucceeds = false)
        val result = resolveGeminiNanoAvailability(client, startDownload = true, onProgress = {})
        assertFalse(result.isAvailable)
        assertTrue(result.isModelDownloadable, "still DOWNLOADABLE, so the button comes back for a retry")
    }

    @Test fun routedServiceForwardsTheDownloadAndTheFlag() = runBlocking {
        val device = object : OnDeviceAiService {
            var downloads = 0
            override suspend fun getAvailability() = AiAvailability(false, "x", isModelDownloadable = true)
            override fun downloadModel() = flowOf(AiAvailability(true, supportsThreadSummary = true)).also { downloads++ }
            override suspend fun summarizeThread(input: ThreadSummaryInput) = Result.success(ThreadSummary("", emptyList(), ""))
            override suspend fun classifyPosts(input: PostModerationInput) = Result.success(emptyList<PostModerationResult>())
        }
        val routed = RoutedAiService(device, device, "DEVICE")
        assertTrue(routed.getAvailability().isModelDownloadable)
        assertEquals(0, device.downloads, "checking availability does not download")
        assertEquals(1, routed.downloadModel().toList().size)
        assertEquals(1, device.downloads)
    }

    @Test fun servicesWithoutADeviceModelDownloadNothing() = runBlocking {
        val external = object : OnDeviceAiService {
            override suspend fun getAvailability() = AiAvailability(true)
            override suspend fun summarizeThread(input: ThreadSummaryInput) = Result.success(ThreadSummary("", emptyList(), ""))
            override suspend fun classifyPosts(input: PostModerationInput) = Result.success(emptyList<PostModerationResult>())
        }
        assertTrue(external.downloadModel().toList().isEmpty())
    }

    // P12-08: a failed summary download said "…ダウンロード中です" and lost the real reason.
    @Test fun aFailedSummaryDownloadKeepsItsReasonInsteadOfSayingItIsDownloading() = runBlocking {
        val client = FakeModelClient(
            GeminiNanoFeatureStatus.DOWNLOADABLE, null,
            summaryEvents = listOf(GeminiNanoDownloadEvent.Started(1_000L), GeminiNanoDownloadEvent.Failed("disk full")),
            summaryDownloadSucceeds = false
        )
        val result = resolveGeminiNanoAvailability(client, startDownload = true, onProgress = {})
        assertEquals("disk full", result.unavailableReason)
        assertTrue(result.isModelDownloadable, "the button comes back for a retry")
        val controller = com.valoser.futacha.shared.ui.board.AiModelDownloadController(
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        ) { flowOf(AiAvailability(false, isDownloadInProgress = true), result) }
        controller.onAvailability(AiAvailability(false, isModelDownloadable = true))
        controller.startDownload()
        assertEquals(com.valoser.futacha.shared.ui.board.AiModelDownloadState.Failed("disk full"), controller.state.value)
        // Still downloading after the wait: that text stays.
        val running = FakeModelClient(GeminiNanoFeatureStatus.DOWNLOADABLE, null, summaryDownloadSucceeds = false)
        running.summary = GeminiNanoFeatureStatus.DOWNLOADABLE
        val stillRunning = object : GeminiNanoModelClient by running {
            override suspend fun downloadSummary(onEvent: (GeminiNanoDownloadEvent) -> Unit): Boolean {
                running.summary = GeminiNanoFeatureStatus.DOWNLOADING
                return false
            }
        }
        val waiting = resolveGeminiNanoAvailability(stillRunning, startDownload = true, onProgress = {})
        assertEquals("Gemini Nano のモデルをダウンロード中です。完了後に利用できます。", waiting.unavailableReason)
        assertTrue(waiting.isDownloadInProgress)
    }

    // C-8: after the moderation model's download its status could be unknown (the check failed) or still DOWNLOADING,
    // and the row said 「完了しました」 while moderation stayed off.
    @Test fun theModerationModelIsReportedAsItStandsAfterItsDownload() = runBlocking {
        fun clientEndingWith(after: GeminiNanoFeatureStatus?): GeminiNanoModelClient {
            val base = FakeModelClient(GeminiNanoFeatureStatus.AVAILABLE, GeminiNanoFeatureStatus.DOWNLOADABLE)
            return object : GeminiNanoModelClient by base {
                override suspend fun downloadPrompt(onEvent: (GeminiNanoDownloadEvent) -> Unit) {
                    onEvent(GeminiNanoDownloadEvent.Started(200L))
                    base.prompt = after
                }
            }
        }
        fun finalState(after: GeminiNanoFeatureStatus?): com.valoser.futacha.shared.ui.board.AiModelDownloadState {
            val client = clientEndingWith(after)
            val controller = com.valoser.futacha.shared.ui.board.AiModelDownloadController(
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
            ) {
                kotlinx.coroutines.flow.flow {
                    val steps = mutableListOf<AiAvailability>()
                    val result = resolveGeminiNanoAvailability(client, startDownload = true, onProgress = { steps += it })
                    steps.forEach { emit(it) }
                    emit(result)
                }
            }
            controller.onAvailability(AiAvailability(true, supportsThreadSummary = true, isModelDownloadable = true))
            controller.startDownload()
            return controller.state.value
        }
        assertIs<com.valoser.futacha.shared.ui.board.AiModelDownloadState.Failed>(finalState(null))
        assertEquals(com.valoser.futacha.shared.ui.board.AiModelDownloadState.Idle, finalState(GeminiNanoFeatureStatus.DOWNLOADING))
        assertEquals(com.valoser.futacha.shared.ui.board.AiModelDownloadState.Completed, finalState(GeminiNanoFeatureStatus.AVAILABLE))
    }

    // P12-08: watching the availability during a download followed one frame and froze there.
    @Test fun aWatcherFollowsARunningDownloadToItsEnd() = runBlocking {
        val active = kotlinx.coroutines.flow.MutableStateFlow<AiAvailability?>(AiAvailability(false, isDownloadInProgress = true, downloadedBytes = 1L))
        val seen = mutableListOf<AiAvailability>()
        val watcher = launch(kotlinx.coroutines.Dispatchers.Unconfined) { followRunningModelDownload(active) { seen += it } }
        active.value = AiAvailability(false, isDownloadInProgress = true, downloadedBytes = 2L)
        active.value = null
        kotlinx.coroutines.withTimeout(5_000) { watcher.join() }
        assertEquals(listOf(1L, 2L), seen.map { it.downloadedBytes })
    }

    // F-2: a download longer than the client's 15-minute deadline ended as a red failure while AICore still reported
    // DOWNLOADING; it is now followed until it ends, and a still-running one hands back to the status row.
    @Test fun aDownloadOutlastingTheClientDeadlineIsFollowedNotFailed() = runBlocking {
        val downloading = AiAvailability(false, "Gemini Nano のモデルをダウンロード中です。完了後に利用できます。", isDownloadInProgress = true)
        val ready = AiAvailability(true, supportsThreadSummary = true, supportsPostModeration = true)
        fun checks(vararg answers: AiAvailability?): suspend () -> AiAvailability? {
            val queue = ArrayDeque(answers.toList())
            return { queue.removeFirstOrNull() }
        }
        val seen = mutableListOf<AiAvailability>()
        val done = followGeminiNanoDownloadAfterTimeout(checks(downloading, downloading, ready), { seen += it }, pauseMillis = 0L)
        assertEquals(ready, done)
        assertEquals(2, seen.size)
        assertTrue(seen.all { it.isDownloadInProgress })
        val stillRunning = followGeminiNanoDownloadAfterTimeout(checks(downloading, downloading, downloading), {}, pauseMillis = 0L, maxChecks = 3)
        assertTrue(stillRunning.isDownloadInProgress)
        val lostAfterwards = followGeminiNanoDownloadAfterTimeout(checks(downloading, null), {}, pauseMillis = 0L)
        assertTrue(lostAfterwards.isDownloadInProgress)
        // As before: no answer, or not downloading at all, is the time-out failure.
        assertEquals(GEMINI_NANO_DOWNLOAD_TIMED_OUT_TEXT, followGeminiNanoDownloadAfterTimeout(checks(null), {}, pauseMillis = 0L).unavailableReason)
        assertEquals(
            GEMINI_NANO_DOWNLOAD_TIMED_OUT_TEXT,
            followGeminiNanoDownloadAfterTimeout(checks(AiAvailability(false, "x", isModelDownloadable = true)), {}, pauseMillis = 0L).unavailableReason
        )
        fun endState(vararg answers: AiAvailability?): com.valoser.futacha.shared.ui.board.AiModelDownloadState {
            val controller = com.valoser.futacha.shared.ui.board.AiModelDownloadController(
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
            ) {
                kotlinx.coroutines.flow.flow {
                    emit(downloading)
                    emit(followGeminiNanoDownloadAfterTimeout(checks(*answers), { emit(it) }, pauseMillis = 0L, maxChecks = 3))
                }
            }
            controller.onAvailability(AiAvailability(false, "x", isModelDownloadable = true))
            controller.startDownload()
            return controller.state.value
        }
        assertEquals(com.valoser.futacha.shared.ui.board.AiModelDownloadState.Completed, endState(downloading, ready))
        assertEquals(com.valoser.futacha.shared.ui.board.AiModelDownloadState.Idle, endState(downloading, downloading, downloading))
    }

    // F-2: a failure the status check later reports as still DOWNLOADING (AICore went on) leaves the red row.
    @Test fun aFailedRowGivesWayWhenTheCheckSaysTheModelIsStillDownloading() {
        val controller = com.valoser.futacha.shared.ui.board.AiModelDownloadController(
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        ) { flowOf(AiAvailability(false, GEMINI_NANO_DOWNLOAD_TIMED_OUT_TEXT)) }
        controller.onAvailability(AiAvailability(false, "x", isModelDownloadable = true))
        controller.startDownload()
        assertIs<com.valoser.futacha.shared.ui.board.AiModelDownloadState.Failed>(controller.state.value)
        controller.onAvailability(AiAvailability(false, "Gemini Nano のモデルをダウンロード中です。完了後に利用できます。", isDownloadInProgress = true))
        assertEquals(com.valoser.futacha.shared.ui.board.AiModelDownloadState.Idle, controller.state.value)
    }

    // F-3: after the summary model's download, a status check that did not answer (or a model still DOWNLOADABLE with
    // no failure event) gave no reason, and the row showed 「…要約モデルを確認中です。」 (the Completed frame) as the failure.
    @Test fun anUnknownSummaryStatusAfterTheDownloadHasItsOwnReason() = runBlocking {
        fun endState(after: GeminiNanoFeatureStatus?): com.valoser.futacha.shared.ui.board.AiModelDownloadState {
            val base = FakeModelClient(GeminiNanoFeatureStatus.DOWNLOADABLE, GeminiNanoFeatureStatus.AVAILABLE)
            val client = object : GeminiNanoModelClient by base {
                override suspend fun downloadSummary(onEvent: (GeminiNanoDownloadEvent) -> Unit): Boolean {
                    onEvent(GeminiNanoDownloadEvent.Started(1_000L))
                    onEvent(GeminiNanoDownloadEvent.Completed)
                    base.summary = after
                    return true
                }
            }
            val controller = com.valoser.futacha.shared.ui.board.AiModelDownloadController(
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
            ) {
                kotlinx.coroutines.flow.flow {
                    val steps = mutableListOf<AiAvailability>()
                    val result = resolveGeminiNanoAvailability(client, startDownload = true, onProgress = { steps += it })
                    steps.forEach { emit(it) }
                    emit(result)
                }
            }
            controller.onAvailability(AiAvailability(false, "x", isModelDownloadable = true))
            controller.startDownload()
            return controller.state.value
        }
        val unknown = assertIs<com.valoser.futacha.shared.ui.board.AiModelDownloadState.Failed>(endState(null))
        assertEquals("Gemini Nano の要約モデルの状態を確認できませんでした。", unknown.reason)
        val notDone = assertIs<com.valoser.futacha.shared.ui.board.AiModelDownloadState.Failed>(endState(GeminiNanoFeatureStatus.DOWNLOADABLE))
        assertEquals("Gemini Nano の要約モデルのダウンロードが完了しませんでした。", notDone.reason)
        assertEquals(com.valoser.futacha.shared.ui.board.AiModelDownloadState.Completed, endState(GeminiNanoFeatureStatus.AVAILABLE))
    }
}
