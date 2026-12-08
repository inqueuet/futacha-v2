package com.valoser.futacha.shared.ui.media

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.valoser.futacha.shared.media.analysis.*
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

    private class FakeInstaller : AiFeatureInstaller {
        override val state = MutableStateFlow<AiFeatureInstallState>(AiFeatureInstallState.Missing)
        var installs = 0
        var confirms = 0
        override fun install() { installs++ }
        override fun confirm() { confirms++ }
        override fun prefetch(modelsInstalled: Boolean) = Unit
    }

    @Test fun eachStateShowsItsTextAndTheNextStep() {
        val installer = FakeInstaller()
        var present = false
        compose.setContent { AiFeatureInstallSection(installer) { present } }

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

    // Audit 2026-12-08 G32: a fetch stuck at 準備中 offered nothing to press; after the installer's stale wait it can
    // be retried from the screen, and news (a new state) starts the wait again.
    @Test fun aFetchWithoutNewsForAMinuteOffersRetry() {
        val installer = FakeInstaller()
        installer.state.value = AiFeatureInstallState.Pending
        compose.mainClock.autoAdvance = false
        compose.setContent { AiFeatureInstallSection(installer) { false } }
        compose.mainClock.advanceTimeBy(AI_FEATURE_INSTALL_STALE_WAIT_MILLIS - 1_000L)
        compose.onAllNodesWithTag("ai-feature-install-retry").assertCountEquals(0)

        installer.state.value = AiFeatureInstallState.Downloading(1_000_000, 14_000_000)
        compose.mainClock.advanceTimeBy(AI_FEATURE_INSTALL_STALE_WAIT_MILLIS - 1_000L)
        compose.onAllNodesWithTag("ai-feature-install-retry").assertCountEquals(0)

        compose.mainClock.advanceTimeBy(2_000L)
        compose.onNodeWithTag("ai-feature-install-retry").performClick()
        assertEquals(1, installer.installs)
    }

    @Test fun aCarriedRuntimeShowsNothing() {
        compose.setContent { AiFeatureInstallSection(FakeInstaller()) { true } }
        compose.onAllNodesWithTag("ai-feature-install").assertCountEquals(0)
    }

    @Test fun usingAnEntryWithoutTheRuntimeStartsTheFetch() {
        val installer = FakeInstaller()
        val failure = runCatching { requireCpuInferenceBackend(null, installer) }.exceptionOrNull()
        assertEquals(1, installer.installs)
        assertEquals(AI_FEATURE_FETCHING_MESSAGE, failure?.message)
    }
}
