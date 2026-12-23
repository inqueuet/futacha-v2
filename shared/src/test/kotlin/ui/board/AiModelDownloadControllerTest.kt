package com.valoser.futacha.shared.ui.board

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.onCompletion
import com.valoser.futacha.shared.ai.AiAvailability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.board.settings.rememberAiSettingsAvailability

/**
 * UI-03 (owner decision 2026-12-06): the futacha mode offers the Gemini Nano download behind a
 * button; only the button starts it. A fake stands for the model client's download flow.
 */
@RunWith(RobolectricTestRunner::class)
class AiModelDownloadControllerTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun tearDown() = scope.cancel()

    private val downloadable = AiAvailability(false, "Gemini Nano のモデルを準備中です。", isModelDownloadable = true)
    private val ready = AiAvailability(true, supportsThreadSummary = true, supportsPostModeration = true)

    private class FakeDownloads(private val script: () -> Flow<AiAvailability>) {
        var starts = 0
        fun download(): Flow<AiAvailability> { starts++; return script() }
    }

    @Test fun aDownloadableModelIsOnlyOfferedUntilTheButton() {
        val fake = FakeDownloads { flow { emit(ready) } }
        val controller = AiModelDownloadController(scope, fake::download)
        assertEquals(AiModelDownloadState.Idle, controller.state.value)
        controller.onAvailability(downloadable)
        controller.onAvailability(downloadable)
        assertEquals(AiModelDownloadState.Offered, controller.state.value)
        assertEquals(0, fake.starts, "availability updates never start a download")
    }

    @Test fun theButtonDownloadsWithProgressThenCompletes() = runBlocking {
        val steps = Channel<AiAvailability>(Channel.UNLIMITED)
        val fake = FakeDownloads { steps.receiveAsFlow() }
        val controller = AiModelDownloadController(scope, fake::download)
        controller.onAvailability(downloadable)
        controller.startDownload()
        assertEquals(1, fake.starts)
        assertIs<AiModelDownloadState.Downloading>(controller.state.value)
        steps.send(AiAvailability(false, isDownloadInProgress = true, downloadedBytes = 250L, downloadTotalBytes = 1_000L))
        val progress = assertIs<AiModelDownloadState.Downloading>(controller.state.value)
        assertEquals(0.25f, progress.progress)
        controller.startDownload()
        assertEquals(1, fake.starts, "a second press while downloading does nothing")
        controller.onAvailability(downloadable)
        assertIs<AiModelDownloadState.Downloading>(controller.state.value, "checks do not override a running download")
        steps.send(ready)
        steps.close()
        withTimeout(5_000) { controller.state.first { it == AiModelDownloadState.Completed } }
        controller.onAvailability(ready)
        assertEquals(AiModelDownloadState.Completed, controller.state.value)
    }

    @Test fun aFailureOffersRetryWhichDownloadsAgain() = runBlocking {
        var attempt = 0
        val fake = FakeDownloads {
            flow {
                attempt++
                emit(AiAvailability(false, isDownloadInProgress = true))
                if (attempt == 1) emit(AiAvailability(false, "ネットワークに接続できません", isModelDownloadable = true)) else emit(ready)
            }
        }
        val controller = AiModelDownloadController(scope, fake::download)
        controller.onAvailability(downloadable)
        controller.startDownload()
        val failed = assertIs<AiModelDownloadState.Failed>(controller.state.value)
        assertEquals("ネットワークに接続できません", failed.reason)
        controller.onAvailability(downloadable)
        assertIs<AiModelDownloadState.Failed>(controller.state.value, "the failure stays until the user retries")
        assertEquals(1, fake.starts)
        controller.startDownload()
        assertEquals(2, fake.starts)
        assertEquals(AiModelDownloadState.Completed, controller.state.value)
    }

    @Test fun anErrorOrAnEmptyDownloadIsAFailure() {
        val throwing = AiModelDownloadController(scope) { flow<AiAvailability> { throw IllegalStateException("AICore") } }
        throwing.onAvailability(downloadable)
        throwing.startDownload()
        assertEquals(AiModelDownloadState.Failed("AICore"), throwing.state.value)
        val empty = AiModelDownloadController(scope) { flow<AiAvailability> { } }
        empty.onAvailability(downloadable)
        empty.startDownload()
        assertEquals(AiModelDownloadState.Failed(null), empty.state.value)
    }

    @Test fun notDownloadableStatesDoNotOfferAndCannotStart() {
        val fake = FakeDownloads { flow { emit(ready) } }
        val controller = AiModelDownloadController(scope, fake::download)
        controller.onAvailability(ready)
        controller.onAvailability(AiAvailability(false, "この端末構成では Gemini Nano 要約を利用できません。"))
        controller.onAvailability(AiAvailability(false, "ダウンロード中", isDownloadInProgress = true))
        controller.onAvailability(downloadable.copy(isDownloadInProgress = true))
        assertEquals(AiModelDownloadState.Idle, controller.state.value)
        controller.startDownload()
        assertEquals(0, fake.starts)
    }

    @Test fun aDownloadAICoreKeepsRunningHandsBackToTheStatusRow() {
        val controller = AiModelDownloadController(scope) { flow { emit(AiAvailability(false, "ダウンロード中", isDownloadInProgress = true)) } }
        controller.onAvailability(downloadable)
        controller.startDownload()
        assertEquals(AiModelDownloadState.Idle, controller.state.value)
    }

    @Test fun progressTextShowsTheReportedSizeOnly() {
        assertEquals("モデルをダウンロード中…", aiModelDownloadProgressText(AiModelDownloadState.Downloading()))
        assertEquals(
            "モデルをダウンロード中… 512 MB / 1.00 GB（50%）",
            aiModelDownloadProgressText(AiModelDownloadState.Downloading(512L * 1024 * 1024, 1024L * 1024 * 1024))
        )
    }

    @Test fun theButtonInTheSettingsRowStartsTheDownloadAndShowsEachState() {
        val steps = Channel<AiAvailability>(Channel.UNLIMITED)
        val fake = FakeDownloads { steps.receiveAsFlow() }
        val controller = AiModelDownloadController(scope, fake::download)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            val state by controller.state.collectAsState()
            AiModelDownloadStatus(state, controller::startDownload)
        }}
        compose.onAllNodesWithTag("ai-model-download").assertCountEquals(0)
        compose.runOnIdle { controller.onAvailability(downloadable) }
        compose.onNodeWithText(AI_MODEL_DOWNLOAD_OFFER_TEXT).assertIsDisplayed()
        compose.waitForIdle()
        assertEquals(0, fake.starts)
        compose.onNodeWithText("モデルをダウンロード").performClick()
        compose.waitForIdle()
        assertEquals(1, fake.starts)
        compose.onNodeWithText("モデルをダウンロード中…").assertIsDisplayed()
        compose.onAllNodesWithTag("ai-model-download").assertCountEquals(0)
        steps.trySend(AiAvailability(false, "失敗しました", isModelDownloadable = true))
        steps.close()
        compose.waitForIdle()
        compose.onNodeWithText(aiModelDownloadFailedText("失敗しました")).assertIsDisplayed()
        compose.onNodeWithTag("ai-model-download").assertIsDisplayed()
        compose.onNodeWithText("再試行").assertIsDisplayed()
    }

    // C-9: only a completed download re-checked; one AICore went on with (Downloading -> Idle) left the row stale.
    @Test fun theSettingsRowChecksAgainWheneverADownloadEnds() {
        var checks = 0
        var answer = downloadable
        var state by mutableStateOf<AiModelDownloadState>(AiModelDownloadState.Offered)
        // The state each check ran in. The start of the download checks too, on the I/O thread, which waitForIdle does
        // not wait for: counted by number, that check landing late looked like a second check at the end (the test
        // failed now and then on a busy machine).
        val checkedIn = java.util.concurrent.CopyOnWriteArrayList<AiModelDownloadState>()
        val service = object : com.valoser.futacha.shared.ai.OnDeviceAiService {
            override suspend fun getAvailability(): AiAvailability {
                checks++
                checkedIn += state
                return answer
            }
            override suspend fun summarizeThread(input: com.valoser.futacha.shared.ai.ThreadSummaryInput) =
                Result.success(com.valoser.futacha.shared.ai.ThreadSummary("", emptyList(), ""))
            override suspend fun classifyPosts(input: com.valoser.futacha.shared.ai.PostModerationInput) =
                Result.success(emptyList<com.valoser.futacha.shared.ai.PostModerationResult>())
        }
        var shown: AiAvailability? = null
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { shown = rememberAiSettingsAvailability(service, ready, state) }}
        compose.waitUntil(5_000) { shown == downloadable }
        val opened = checks
        compose.runOnIdle { state = AiModelDownloadState.Downloading() }
        compose.waitForIdle()
        answer = AiAvailability(false, "Gemini Nano のモデルをダウンロード中です。完了後に利用できます。", isDownloadInProgress = true)
        val beforeEnd = checks
        compose.runOnIdle { state = AiModelDownloadState.Idle } // the wait ended, AICore goes on
        compose.waitForIdle()
        compose.waitUntil(5_000) { compose.waitForIdle(); shown == answer }
        assertTrue(checks > beforeEnd, "the end of the download checked again")
        assertTrue(checkedIn.any { it == AiModelDownloadState.Idle }, "no check ran after the download ended: $checkedIn")
        assertEquals(true, checks > opened)
    }

    // P12-08: the row is a LazyColumn item; scrolling it away (or rotating, leaving) cancelled its scope's download.
    @Test fun theDownloadKeepsRunningWhenItsRowLeavesTheComposition() {
        val steps = Channel<AiAvailability>(Channel.UNLIMITED)
        var cancelled = false
        val fake = FakeDownloads {
            steps.receiveAsFlow().onCompletion { cause -> if (cause is kotlinx.coroutines.CancellationException) cancelled = true }
        }
        var shown by mutableStateOf(true)
        lateinit var controller: AiModelDownloadController
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            if (shown) {
                controller = rememberAiModelDownload()
                val state by controller.state.collectAsState()
                AiModelDownloadStatus(state) { controller.startDownload(fake::download) }
            }
        }}
        compose.runOnIdle { controller.onAvailability(downloadable) }
        compose.onNodeWithText("モデルをダウンロード").performClick()
        compose.waitForIdle()
        assertEquals(1, fake.starts)
        compose.runOnIdle { shown = false }
        compose.waitForIdle()
        steps.trySend(AiAvailability(false, isDownloadInProgress = true, downloadedBytes = 500L, downloadTotalBytes = 1_000L))
        runBlocking { withTimeout(5_000) { controller.state.first { it is AiModelDownloadState.Downloading && it.downloadedBytes == 500L } } }
        steps.trySend(ready)
        steps.close()
        runBlocking { withTimeout(5_000) { controller.state.first { it == AiModelDownloadState.Completed } } }
        assertEquals(false, cancelled, "leaving the row did not cancel the download")
        // Shown again: the same controller; leaving it once more forgets the finished download.
        compose.runOnIdle { shown = true }
        compose.waitForIdle()
        compose.onNodeWithText(AI_MODEL_DOWNLOAD_COMPLETED_TEXT).assertIsDisplayed()
        compose.runOnIdle { shown = false }
        compose.waitForIdle()
        assertEquals(AiModelDownloadState.Idle, AiModelDownloads.controller.state.value)
    }

    /** A state whose next read lets something else write right after it, as the download job on another thread can. */
    @OptIn(kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi::class)
    private class InterleavingState(
        private val inner: kotlinx.coroutines.flow.MutableStateFlow<AiModelDownloadState>
    ) : kotlinx.coroutines.flow.MutableStateFlow<AiModelDownloadState> by inner {
        var afterNextRead: (() -> Unit)? = null
        override var value: AiModelDownloadState
            get() = inner.value.also { afterNextRead?.let { hook -> afterNextRead = null; hook() } }
            set(v) { inner.value = v }
    }

    // F-4: onAvailability read Downloading, the job wrote its end, then onAvailability wrote Downloading back: the row
    // said 「モデルをダウンロード中…」 with no download until the process ended.
    @Test fun anAvailabilityCheckRacingTheEndOfTheDownloadKeepsTheEnd() {
        val steps = Channel<AiAvailability>(Channel.UNLIMITED)
        val state = InterleavingState(kotlinx.coroutines.flow.MutableStateFlow(AiModelDownloadState.Idle))
        val controller = AiModelDownloadController(scope, state) { steps.receiveAsFlow() }
        controller.onAvailability(downloadable)
        controller.startDownload()
        assertIs<AiModelDownloadState.Downloading>(controller.state.value)
        state.afterNextRead = { steps.trySend(ready); steps.close() }
        controller.onAvailability(AiAvailability(false, "ダウンロード中", isDownloadInProgress = true))
        assertEquals(AiModelDownloadState.Completed, controller.state.value)
    }

    /**
     * The download outlives the settings row, whose service the row closes when it leaves the screen: the download makes
     * a service of its own, keeps it while it runs, and closes it once at its end. Before, the row's service went in, and
     * closing the row stopped a download of hundreds of MB half way.
     */
    @Test fun theDownloadKeepsItsOwnServiceUntilItEndsAndClosesItOnce() = runBlocking {
        val steps = Channel<AiAvailability>(Channel.UNLIMITED)
        val made = mutableListOf<ClosingService>()
        val controller = AiModelDownloadController(scope) { error("the default download is not used") }
        controller.onAvailability(downloadable)
        controller.startDownload(downloadWithItsOwnService { ClosingService(steps).also(made::add) })
        steps.send(AiAvailability(false, isDownloadInProgress = true, downloadedBytes = 1L, downloadTotalBytes = 4L))
        assertEquals(1, made.size)
        assertEquals(0, made.single().closes, "the service stays open while the download runs")
        assertIs<AiModelDownloadState.Downloading>(controller.state.value)
        steps.send(AiAvailability(true, isModelDownloadable = false))
        steps.close()
        withTimeout(5_000) { controller.state.first { it == AiModelDownloadState.Completed } }
        assertEquals(1, made.single().closes, "closed once, when the download ended")
    }

    private class ClosingService(private val steps: Channel<AiAvailability>) : com.valoser.futacha.shared.ai.OnDeviceAiService {
        var closes = 0
        override suspend fun getAvailability(): AiAvailability = error("not used")
        override fun downloadModel(): Flow<AiAvailability> = steps.receiveAsFlow()
        override suspend fun summarizeThread(input: com.valoser.futacha.shared.ai.ThreadSummaryInput) = error("not used")
        override suspend fun classifyPosts(input: com.valoser.futacha.shared.ai.PostModerationInput) = error("not used")
        override fun close() { closes++ }
    }
}
