package com.valoser.futacha.shared.audio

import kotlin.test.Test
import kotlin.test.assertTrue

/** 9-4: the read-aloud wake lock has a time limit, longer than any one utterance may take. */
class ReadAloudWakeLockTimeoutTest {
    @Test fun outlastsTheLongestUtterance() {
        assertTrue(AndroidSpeechPlaybackService.WAKE_LOCK_TIMEOUT_MILLIS > TEXT_SPEAKER_MAX_TIMEOUT_MS)
        assertTrue(AndroidSpeechPlaybackService.WAKE_LOCK_TIMEOUT_MILLIS > calculateTextSpeakerTimeoutMillis("あ".repeat(100_000), 0.5f))
    }
}
