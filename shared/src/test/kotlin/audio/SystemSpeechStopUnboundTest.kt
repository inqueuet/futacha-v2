package com.valoser.futacha.shared.audio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowTextToSpeech
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

// Gemini 12-07 M-11 (backlog 2-0 #5): a device without a working engine got stop() on an engine never bound.
@RunWith(RobolectricTestRunner::class)
class SystemSpeechStopUnboundTest {
    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < until) { "timed out" }
            Thread.sleep(20)
        }
    }

    @Test fun aStopGoesOnlyToAnEngineThatHasStarted() {
        val engine = SystemSpeechEngine(org.robolectric.RuntimeEnvironment.getApplication())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            scope.launch { runCatching { engine.availableVoices() } } // makes the engine
            waitFor { ShadowTextToSpeech.getLastTextToSpeechInstance() != null }
            val tts = assertNotNull(ShadowTextToSpeech.getLastTextToSpeechInstance())
            // Until the engine reports it started, it has not (or never binds): nothing to stop.
            assertNull(engine.engineToStop(), "not bound yet: nothing to stop")
            ShadowTextToSpeech.addLanguageAvailability(Locale.JAPAN)
            shadowOf(tts).onInitListener.onInit(android.speech.tts.TextToSpeech.SUCCESS)
            waitFor { engine.engineToStop() != null }
            assertSame(tts, engine.engineToStop())
        } finally {
            engine.close()
            scope.cancel()
        }
    }
}
