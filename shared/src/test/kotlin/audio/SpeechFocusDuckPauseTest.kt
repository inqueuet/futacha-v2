package com.valoser.futacha.shared.audio

import android.media.AudioManager
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Audit 2026-12-08 S16-01: the system does not lower a speech player (nor the TTS engine's own process), so a
 * "can duck" loss must pause the reading like a short loss, and the request says the app pauses itself.
 */
@RunWith(RobolectricTestRunner::class)
class SpeechFocusDuckPauseTest {
    @Test
    fun aCanDuckLossPausesLikeAShortLoss() {
        assertEquals(SpeechFocusAction.PAUSE, speechFocusChangeAction(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK))
        assertEquals(SpeechFocusAction.PAUSE, speechFocusChangeAction(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT))
        assertEquals(SpeechFocusAction.STOP, speechFocusChangeAction(AudioManager.AUDIOFOCUS_LOSS))
        assertEquals(SpeechFocusAction.RESUME, speechFocusChangeAction(AudioManager.AUDIOFOCUS_GAIN))
    }

    @Test
    fun theRequestPausesInsteadOfBeingDucked() {
        val request = buildSpeechFocusRequest { }
        assertTrue(request.willPauseWhenDucked())
        assertEquals(AudioManager.AUDIOFOCUS_GAIN, request.focusGain)
    }
}
