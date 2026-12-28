package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.audio.SpeechBackend
import com.valoser.futacha.shared.audio.SpeechSettings
import com.valoser.futacha.shared.audio.SpeechVoice
import com.valoser.futacha.shared.audio.TextSpeaker
import com.valoser.futacha.shared.ui.futaber.FUTABER_QUOTE_MARK
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/** A reading stopped in a quoted run leaves the base voice set: the lower quote voice stayed for every body after it. */
class QuoteVoiceCancelTest {
    @Test fun aReadingStoppedInAQuoteLeavesTheBaseVoice() = runBlocking<Unit> {
        val inQuote = CompletableDeferred<Unit>()
        var lastPitch = Float.NaN
        val backend = object : SpeechBackend {
            override val supportsPitch = true
            override suspend fun availableVoices(): List<SpeechVoice> = emptyList()
            override fun configure(settings: SpeechSettings) { lastPitch = settings.pitch }
            override suspend fun prepare() = Unit
            override suspend fun speak(text: String) {
                if (text == "引用") { inQuote.complete(Unit); awaitCancellation() }
            }
            override fun stop() = Unit
            override fun close() = Unit
        }
        val speaker = TextSpeaker(null, null) { backend }
        val base = SpeechSettings(pitch = 1f)
        val reading = launch { QuoteVoiceSpeaker(speaker, { base }, ::quoteVoiceSettings).speak("本文\n${FUTABER_QUOTE_MARK}引用\nつづき") }
        inQuote.await()
        assertEquals(0.5f, lastPitch, "the quote is read in the lower voice")
        reading.cancelAndJoin()
        speaker.speak("次の本文")
        assertEquals(1f, lastPitch, "the next body is read in the base voice")
    }
}
