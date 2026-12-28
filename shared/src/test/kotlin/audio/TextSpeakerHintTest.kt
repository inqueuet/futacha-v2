package com.valoser.futacha.shared.audio

import com.valoser.futacha.shared.audio.voicevox.VoiceAssetFailureFixture
import com.valoser.futacha.shared.ui.board.thread.QuoteVoiceSpeaker
import com.valoser.futacha.shared.ui.futaber.FUTABER_QUOTE_MARK
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the voice is told to make ahead reaches it, from the first post on and for every part of a post. */
class TextSpeakerHintTest {
    private class Voice : SpeechBackend {
        val events = mutableListOf<String>()
        private var pitch = 0f
        override val supportsPitch = true
        override suspend fun availableVoices() = emptyList<SpeechVoice>()
        override fun configure(settings: SpeechSettings) { pitch = settings.voicevoxPitch }
        override suspend fun prepare() = Unit
        override fun hintNext(upcoming: List<UpcomingSpeech>) {
            val told = "next " + upcoming.joinToString(" ") { it.text + "@" + it.settings.voicevoxPitch }
            if (events.lastOrNull() != told) events += told
        }
        override suspend fun speak(text: String) { events += "speak $text@$pitch" }
        override fun stop() = Unit
        override fun close() = Unit
    }

    private val base = SpeechSettings(engine = SpeechEngineKind.VOICEVOX_ZUNDAMON)

    private fun reading(block: suspend (TextSpeaker) -> Unit): List<String> {
        val fixture = VoiceAssetFailureFixture()
        val voice = Voice()
        val speaker = TextSpeaker(null, fixture.runtime, systemEngine = { error("the voice is ready") }, voiceEngine = { voice })
        speaker.configure(base)
        runBlocking { block(speaker) }
        return voice.events
    }

    /** The engine is made by the first speaking: told before it, the hint for the first post was lost. */
    @Test
    fun theHintBeforeTheFirstPostReachesTheEngine() {
        assertEquals(listOf("next 二@0.0 三@0.0", "speak 一@0.0"), reading { it.hintNextTexts(listOf("二", "三")); it.speak("一") })
    }

    @Test
    fun aStopOrASkipForgetsWhatWasTold() {
        for (end in listOf<(TextSpeaker) -> Unit>({ it.stop() }, { it.interrupt() }))
            assertEquals(listOf("next ", "speak 四@0.0"), reading { it.hintNextTexts(listOf("二")); end(it); it.speak("四") })
    }

    @Test
    fun everyPartOfAPostIsToldInTheVoiceItIsSpokenIn() {
        val q = FUTABER_QUOTE_MARK
        val events = reading { speaker ->
            val quoting = QuoteVoiceSpeaker(speaker, { base }) { it.copy(voicevoxPitch = -0.15f) }
            quoting.hintNext(listOf("${q}次の引用\n次の本文"))
            quoting.speak("${q}引用\n本文")
        }
        val next = "次の引用@-0.15 次の本文@0.0"
        assertEquals(listOf("next 本文@0.0 $next", "speak 引用@-0.15", "next $next", "speak 本文@0.0"), events)
    }
}
