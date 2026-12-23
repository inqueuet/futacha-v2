package com.valoser.futacha

import com.valoser.futacha.shared.audio.SpeechBackend
import com.valoser.futacha.shared.audio.SpeechSettings
import com.valoser.futacha.shared.audio.SpeechVoice
import com.valoser.futacha.shared.audio.systemSpeechEngineForTest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/**
 * The device's voice for the length of a test: makes no sound, keeps what it was asked to say, and says the first text
 * until it is stopped, as the real engine does. A device test of reading aloud so never depends on the voices the
 * emulator has (it used to end early, and count as passed, on one with none).
 */
internal class SilentSpeech : SpeechBackend {
    val spoken = CopyOnWriteArrayList<String>()
    private val saying = AtomicReference<CompletableDeferred<Unit>?>()
    override val supportsPitch = true
    override suspend fun availableVoices() = emptyList<SpeechVoice>()
    override fun configure(settings: SpeechSettings) = Unit
    override suspend fun prepare() = Unit
    override suspend fun speak(text: String) {
        val now = CompletableDeferred<Unit>()
        saying.set(now)
        spoken += text
        now.await()
    }
    override fun stop() { saying.getAndSet(null)?.cancel(CancellationException("stopped")) }
    override fun close() = stop()

    /** True while a text is being said: neither ended nor stopped. */
    val speaking: Boolean get() = saying.get()?.isActive == true
}

/** Runs [block] with the device's voice replaced by a silent one that is given to it. */
internal fun withSilentSpeech(block: (SilentSpeech) -> Unit) {
    val speech = SilentSpeech()
    systemSpeechEngineForTest = { speech }
    try { block(speech) } finally { systemSpeechEngineForTest = null }
}
