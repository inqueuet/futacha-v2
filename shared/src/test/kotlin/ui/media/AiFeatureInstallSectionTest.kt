package com.valoser.futacha.shared.ui.media

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.valoser.futacha.shared.media.analysis.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

/** 11-8: the model dialog's "AI の部品" part follows the fetch and offers the next step; a carried runtime shows nothing. */
@RunWith(RobolectricTestRunner::class)
class AiFeatureInstallSectionTest {
    @get:Rule val compose = createComposeRule()

    /** Keeps the wait the way the Play installer does: from its last news, on its own clock ([now]). */
    private class FakeInstaller(private val now: () -> Long = { 0L }) : AiFeatureInstaller {
        override val state = MutableStateFlow<AiFeatureInstallState>(AiFeatureInstallState.Missing)
        override val news = MutableStateFlow(0L)
        var lastNewsAt = 0L
        var installs = 0
        var confirms = 0
        fun hear(next: AiFeatureInstallState) { lastNewsAt = now(); state.value = next; news.value++ }
        override fun millisUntilRequestAllowed(): Long = when (state.value) {
            AiFeatureInstallState.Pending, AiFeatureInstallState.Installing, is AiFeatureInstallState.Downloading ->
                maxOf(0L, WAIT - (now() - lastNewsAt))
            else -> 0L
        }
        override fun install() { installs++ }
        override fun confirm() { confirms++ }
        override fun prefetch(modelsInstalled: Boolean) = Unit
    }

    @Test fun eachStateShowsItsTextAndTheNextStep() {
        val installer = FakeInstaller()
        var present = false
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { AiFeatureInstallSection(installer) { present } }}

        compose.onNodeWithTag("ai-feature-install-start").performClick()
        assertEquals(1, installer.installs)

        installer.state.value = AiFeatureInstallState.Downloading(3_000_000, 14_000_000)
        compose.onNodeWithText("AI の部品をダウンロードしています…").assertExists()
        compose.onAllNodesWithTag("ai-feature-install-start").assertCountEquals(0)

        installer.state.value = AiFeatureInstallState.NeedsConfirmation
        compose.onNodeWithTag("ai-feature-install-confirm").performClick()
        assertEquals(1, installer.confirms)

        installer.state.value = AiFeatureInstallState.Failed(AiFeatureFailure.NETWORK)
        compose.onNodeWithText("AI の部品を取り込めませんでした（通信できません）。").assertExists()
        compose.onNodeWithTag("ai-feature-install-retry").performClick()
        assertEquals(2, installer.installs)

        // A build not from Play cannot fetch it: the GitHub reference app is named and there is nothing to retry.
        installer.state.value = AiFeatureInstallState.Failed(AiFeatureFailure.NOT_FROM_PLAY)
        compose.onNodeWithText("GitHub 版", substring = true).assertExists()
        compose.onAllNodesWithTag("ai-feature-install-retry").assertCountEquals(0)

        // Phase 11 audit: installed by Play but not loadable in this running app. Retrying repeats the same failure,
        // so the text says what does help and there is no retry.
        installer.state.value = AiFeatureInstallState.Failed(AiFeatureFailure.RESTART_NEEDED)
        compose.onNodeWithText("開き直す", substring = true).assertExists()
        compose.onAllNodesWithTag("ai-feature-install-retry").assertCountEquals(0)

        present = true
        installer.state.value = AiFeatureInstallState.Installed
        compose.onAllNodesWithTag("ai-feature-install").assertCountEquals(0)
    }

    /** Whether the runtime is there is looked up off the main thread (its first look loads classes from disk). */
    @Test fun theRuntimeIsLookedUpOffTheMainThread() {
        val installer = FakeInstaller()
        val lookedOn = java.util.concurrent.ConcurrentLinkedQueue<Thread>()
        val main = Thread.currentThread()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { AiFeatureInstallSection(installer) { lookedOn += Thread.currentThread(); false } }}
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("ai-feature-install-start").fetchSemanticsNodes().isNotEmpty() }
        installer.state.value = AiFeatureInstallState.Pending
        compose.waitUntil(5_000) { lookedOn.size >= 2 }
        kotlin.test.assertTrue(lookedOn.none { it === main }, "looked up on the main thread")
    }

    // Audit 2026-12-08 G32: a fetch stuck at 準備中 offered nothing to press; after the installer's stale wait it can
    // be retried from the screen, and news (a new state) starts the wait again.
    @Test fun aFetchWithoutNewsForAMinuteOffersRetry() {
        compose.mainClock.autoAdvance = false
        val installer = FakeInstaller { compose.mainClock.currentTime }
        installer.hear(AiFeatureInstallState.Pending)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { AiFeatureInstallSection(installer) { false } }}
        compose.mainClock.advanceTimeBy(WAIT - 1_000L)
        compose.onAllNodesWithTag("ai-feature-install-retry").assertCountEquals(0)

        installer.hear(AiFeatureInstallState.Downloading(1_000_000, 14_000_000))
        compose.mainClock.advanceTimeBy(WAIT - 1_000L)
        compose.onAllNodesWithTag("ai-feature-install-retry").assertCountEquals(0)

        compose.mainClock.advanceTimeBy(2_000L)
        compose.onNodeWithTag("ai-feature-install-retry").performClick()
        assertEquals(1, installer.installs)
    }

    /**
     * The button and the installer decide on one clock. A news with the same values as before (the state does not change)
     * starts both waits again: before, only the installer's did, and the shown 再試行 made no request. A screen made again
     * does not count a fresh minute: before, it hid 再試行 for a minute the installer had already waited.
     */
    @Test fun retryShowsExactlyWhenTheInstallerTakesARequest() {
        compose.mainClock.autoAdvance = false
        val installer = FakeInstaller { compose.mainClock.currentTime }
        val progress = AiFeatureInstallState.Downloading(1_000_000, 14_000_000)
        installer.hear(progress)
        var shown by androidx.compose.runtime.mutableStateOf(true)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { if (shown) AiFeatureInstallSection(installer) { false } }}
        compose.mainClock.advanceTimeBy(WAIT - 1_000L)
        installer.hear(progress)
        compose.mainClock.advanceTimeBy(2_000L)
        compose.onAllNodesWithTag("ai-feature-install-retry").assertCountEquals(0)
        assertEquals(WAIT - 2_000L, installer.millisUntilRequestAllowed())

        compose.mainClock.advanceTimeBy(WAIT - 1_000L)
        compose.onNodeWithTag("ai-feature-install-retry").assertExists()
        assertEquals(0L, installer.millisUntilRequestAllowed())

        // Made again: nothing is waiting (the retry is shown), so the clock may run while the screen goes and comes back.
        compose.mainClock.autoAdvance = true
        shown = false
        compose.waitForIdle()
        compose.onAllNodesWithTag("ai-feature-install").assertCountEquals(0)
        shown = true
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("ai-feature-install").fetchSemanticsNodes().isNotEmpty() }
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(100L)
        compose.onNodeWithTag("ai-feature-install-retry").assertExists()

        // News again with the same values: hidden until the installer's wait is over once more, then shown again.
        installer.hear(progress)
        compose.mainClock.advanceTimeBy(1_000L)
        compose.onAllNodesWithTag("ai-feature-install-retry").assertCountEquals(0)
        compose.mainClock.advanceTimeBy(WAIT)
        compose.onNodeWithTag("ai-feature-install-retry").assertExists()
    }

    private companion object { const val WAIT = 60_000L }

    @Test fun aCarriedRuntimeShowsNothing() {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { AiFeatureInstallSection(FakeInstaller()) { true } }}
        compose.onAllNodesWithTag("ai-feature-install").assertCountEquals(0)
    }

    @Test fun usingAnEntryWithoutTheRuntimeStartsTheFetch() {
        val installer = FakeInstaller()
        val failure = runCatching { requireCpuInferenceBackend(null, installer) }.exceptionOrNull()
        assertEquals(1, installer.installs)
        assertEquals(AI_FEATURE_FETCHING_MESSAGE, failure?.message)
    }
}
