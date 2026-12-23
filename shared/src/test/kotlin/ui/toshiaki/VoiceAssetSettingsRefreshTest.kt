package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.valoser.futacha.shared.audio.SpeechSettings
import com.valoser.futacha.shared.audio.voicevox.VoiceAssetFailureFixture
import com.valoser.futacha.shared.audio.voicevox.VoiceAssetStore
import com.valoser.futacha.shared.testing.NeverCalled
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test

/**
 * The voice settings screen checks the data again after each change of it, also one made by a runtime of an earlier
 * screen, which this screen's store did not see: the voice stayed selectable after its data was deleted.
 */
@RunWith(RobolectricTestRunner::class)
class VoiceAssetSettingsRefreshTest {
    @get:Rule val never = NeverCalled()

    @get:Rule val compose = createComposeRule()

    @Test fun aDeleteByAnotherRuntimeIsShownWithoutReopeningTheScreen() {
        val f = VoiceAssetFailureFixture()
        try {
            compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { VoiceAssetSettings(f.runtime, SpeechSettings(), onEngine = {}, onStop = {}) }}
            compose.waitUntil(10_000) { f.assets.state.value.ready }
            compose.onNodeWithTag("speech-zundamon-select").assertIsEnabled()
            runBlocking { VoiceAssetStore({ f.root }, { Long.MAX_VALUE }, downloader = { never("no transfer") }).delete() }
            compose.waitUntil(10_000) { !f.assets.state.value.ready }
            compose.onNodeWithTag("speech-zundamon-select").assertIsNotEnabled()
        } finally { f.close() }
    }
}
