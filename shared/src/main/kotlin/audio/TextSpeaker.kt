@file:kotlin.OptIn(kotlin.ExperimentalMultiplatform::class)

package com.valoser.futacha.shared.audio

import com.valoser.futacha.shared.util.closeEach
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.valoser.futacha.shared.util.Logger
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Job
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

const val JAPANESE_TTS_UNAVAILABLE_MESSAGE = "日本語TTSが有効になっていません"

data class SpeechVoice(val id: String, val label: String)
enum class SpeechEngineKind { SYSTEM, VOICEVOX_ZUNDAMON }
data class SpeechSettings(val voiceId: String = "", val rate: Float = 1f, val pitch: Float = 1f,
    val engine: SpeechEngineKind = SpeechEngineKind.SYSTEM, val voicevoxPitch: Float = 0f)

const val SPEECH_ENGINE_KEY = "compat.speech.engine"
const val SPEECH_VOICEVOX_PITCH_KEY = "compat.speech.voicevox.pitchScale"

const val SPEECH_VOICE_KEY = "compat.speech.voice"
const val SPEECH_RATE_KEY = "compat.speech.rate"
const val SPEECH_PITCH_KEY = "compat.speech.pitch"

fun speechSettingsFromPreferences(preferences: Map<String, String>): SpeechSettings = SpeechSettings(
    // A voice id is never cut (a cut one names another voice or none): one over the limit is no choice.
    voiceId = preferences[SPEECH_VOICE_KEY].orEmpty().takeIf { it.length <= 512 }.orEmpty(),
    rate = preferences[SPEECH_RATE_KEY]?.toFloatOrNull()?.takeIf { it.isFinite() && it in 0.5f..2f } ?: 1f,
    pitch = preferences[SPEECH_PITCH_KEY]?.toFloatOrNull()?.takeIf { it.isFinite() && it in 0.5f..2f } ?: 1f,
    engine = if (preferences[SPEECH_ENGINE_KEY] == "voicevox_zundamon") SpeechEngineKind.VOICEVOX_ZUNDAMON else SpeechEngineKind.SYSTEM,
    voicevoxPitch = preferences[SPEECH_VOICEVOX_PITCH_KEY]?.toFloatOrNull()?.takeIf { it.isFinite() && it in -0.15f..0.15f } ?: 0f
)

internal interface SpeechBackend {
    val supportsPitch: Boolean
    suspend fun availableVoices(): List<SpeechVoice>
    fun configure(settings: SpeechSettings)
    suspend fun prepare()
    suspend fun speak(text: String)
    /** What will be spoken after the current text, in order; an engine may make it ahead. The OS voice ignores it. */
    fun hintNext(upcoming: List<UpcomingSpeech>) {}
    fun interrupt() { stop() }
    fun stop()
    fun close()
}

/** A text to come, with the voice settings it will be spoken with. */
data class UpcomingSpeech(val text: String, val settings: SpeechSettings)

/** Existing one-argument construction remains an OS-only compatibility API. */
class TextSpeaker internal constructor(
    context: android.content.Context?,
    private val runtime: SpeechRuntime?,
    voiceEngine: () -> SpeechBackend = { requireNotNull(runtime).createEngine() },
    systemEngine: () -> SpeechBackend = { createSystemSpeechEngine(context) }
) {
    /** The application's context: a given Activity is never kept past it. */
    private val context: android.content.Context? = context?.applicationContext
    constructor(platformContext: android.content.Context?) : this(platformContext, null)
    private val system = lazy(systemEngine)
    private val voice = lazy(voiceEngine)
    private val configuration = kotlinx.coroutines.flow.MutableStateFlow(SpeechSettings())
    private val closed = kotlinx.coroutines.flow.MutableStateFlow(false)
    private val fallbackNotified = kotlinx.coroutines.flow.MutableStateFlow(false)
    private fun notifyFallbackOnce() {
        if (runtime != null && fallbackNotified.compareAndSet(false, true)) runtime.notifyFallback()
    }
    private var effective: SpeechBackend? = null
    val supportsPitch: Boolean get() = if (configuration.value.engine == SpeechEngineKind.VOICEVOX_ZUNDAMON) true else system.value.supportsPitch
    suspend fun availableVoices(): List<SpeechVoice> = system.value.availableVoices()
    fun configure(settings: SpeechSettings) {
        if (configuration.value.engine != settings.engine) {
            stop()
            if (settings.engine == SpeechEngineKind.SYSTEM) runtime?.resetUnavailableFallbackNotice()
        }
        configuration.value = settings
    }
    suspend fun prepare() {
        check(!closed.value) { "読み上げは終了しました" }
        val settings = configuration.value
        val chosen = if (settings.engine == SpeechEngineKind.VOICEVOX_ZUNDAMON && runtime != null) {
            if (runtime.platform.available) runtime.assets.refresh()
            if (runtime.platform.available && runtime.assets.state.value.ready) voice.value
            else {
                notifyFallbackOnce()
                system.value
            }
        } else system.value
        if (effective !== chosen) effective?.stop()
        effective = chosen
        chosen.configure(settings)
        chosen.hintNext(upcoming.value)
        chosen.prepare()
    }
    suspend fun speak(text: String) {
        prepare()
        try { requireNotNull(effective).speak(text) }
        catch (unavailable: com.valoser.futacha.shared.audio.voicevox.VoicePackUnavailableException) {
            // The pack check runs before any audio. A corrupt/restored pack must
            // never result in a partly repeated utterance or silent voice change.
            notifyFallbackOnce()
            effective?.stop()
            val fallback = system.value
            effective = fallback
            fallback.configure(configuration.value)
            fallback.prepare()
            fallback.speak(text)
        }
    }
    // Kept until the engine is there: told before the first [speak] made the engine, the first post's hint was lost.
    private val upcoming = kotlinx.coroutines.flow.MutableStateFlow<List<UpcomingSpeech>>(emptyList())
    /** The texts after the current one, so ずんだもん can make them while this one is spoken. */
    fun hintNext(upcoming: List<UpcomingSpeech>) {
        this.upcoming.value = upcoming
        if (voice.isInitialized()) voice.value.hintNext(upcoming)
    }
    /** [hintNext] for texts spoken with the settings of now. */
    fun hintNextTexts(texts: List<String>) = hintNext(texts.map { UpcomingSpeech(it, configuration.value) })
    internal fun interrupt() {
        upcoming.value = emptyList()
        if (system.isInitialized()) system.value.interrupt()
        if (voice.isInitialized()) voice.value.interrupt()
    }
    fun stop() {
        fallbackNotified.value = false
        upcoming.value = emptyList()
        closeEach({ if (system.isInitialized()) system.value.stop() }, { if (voice.isInitialized()) voice.value.stop() })
    }
    fun close() {
        closed.value = true
        closeEach({ if (system.isInitialized()) system.value.close() }, { if (voice.isInitialized()) voice.value.close() })
    }
}

fun createTextSpeaker(platformContext: android.content.Context?): TextSpeaker = TextSpeaker(platformContext)
internal fun createTextSpeaker(platformContext: android.content.Context?, runtime: SpeechRuntime?): TextSpeaker = TextSpeaker(platformContext, runtime)

@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
internal class SystemSpeechEngine(platformContext: Context?) : SpeechBackend {
    override val supportsPitch: Boolean = true
    @Volatile private var speechSettings = SpeechSettings()
    private var defaultJapaneseVoice: String? = null
    override fun configure(settings: SpeechSettings) { speechSettings = settings }
    override suspend fun availableVoices(): List<SpeechVoice> {
        val engine = awaitTts()
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            engine.voices.orEmpty().filter { it.locale.language == "ja" }
                .sortedBy { it.name }.map { SpeechVoice(it.name, it.name + if (it.isNetworkConnectionRequired) "（ネットワーク）" else "（端末内）") }
        }
    }
    // FIX: Activity ContextではなくApplicationContextを使用してメモリリークを防止
    private val appContext = platformContext?.applicationContext
        ?: throw IllegalArgumentException("TextSpeaker requires an Android Context")
    private val lock = Any()
    // Replaced with a fresh deferred after a failed or timed-out initialization so a
    // slow engine (common on first boot) does not disable read-aloud until restart.
    private var initState = CompletableDeferred<Unit>()
    private val engineThread = HandlerThread("FutachaTextToSpeech").apply { start() }
    private val engineHandler = Handler(engineThread.looper)
    private val continuations = mutableMapOf<String, CancellableContinuation<Unit>>()
    private var tts: TextToSpeech? = null
    /** Gemini 12-07 M-11 (backlog 2-0 #5): [tts] finished starting up; one whose binding failed is never told to stop. */
    private var engineReady = false
    private var playbackLease: AutoCloseable? = null
    private var activeUtteranceId: String? = null
    private var activeUtteranceText: String? = null
    // Audio-focus pause: the playing utterance is stopped in the engine but its
    // continuation stays pending, and is spoken again from the start on resume.
    private var focusPaused = false
    private var replay: Pair<String, String>? = null
    private val stopsToIgnore = mutableMapOf<String, Int>()
    @Volatile
    private var closed = false
    private var initializationRequested = false

    companion object {
        private const val MAX_PENDING_UTTERANCES = 100
        private const val INITIALIZATION_TIMEOUT_MILLIS = 10_000L
    }

    /**
     * TextToSpeech construction performs a synchronous binder round trip on
     * some engines.  Constructing it from a composable therefore caused a
     * visible freeze when a thread was merely opened.  The engine is now
     * created only after the first speak request. A dedicated Looper keeps a
     * slow or broken engine binder from blocking Compose and its watchdog.
     */
    private fun requestInitialization(): CompletableDeferred<Unit> {
        val state: CompletableDeferred<Unit>
        var staleEngine: TextToSpeech? = null
        synchronized(lock) {
            if (closed) return initState
            if (initializationRequested && initState.isCancelled) {
                staleEngine = tts
                tts = null
                engineReady = false
                initState = CompletableDeferred()
                initializationRequested = false
            }
            if (initializationRequested) return initState
            initializationRequested = true
            state = initState
        }
        staleEngine?.let { engine ->
            engineHandler.post { val _ = runCatching { engine.shutdown() } }
        }
        engineHandler.post {
            val initState = state
            if (closed) {
                initState.completeExceptionally(CancellationException("TextSpeaker は既に閉じられています"))
                return@post
            }
            var createdEngine: TextToSpeech? = null
            val created = runCatching {
                TextToSpeech(appContext) { status ->
                    // Even if an engine invokes its callback during construction,
                    // posting one turn guarantees the created instance has been
                    // installed (or closed) before it is inspected.
                    engineHandler.post {
                        val engine = synchronized(lock) { tts?.takeIf { it === createdEngine } }
                        if (status == TextToSpeech.SUCCESS && engine != null) {
                            val result = engine.setLanguage(Locale.JAPAN)
                            if (result in TextToSpeech.LANG_AVAILABLE..TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE) {
                                defaultJapaneseVoice = engine.voice?.name
                                synchronized(lock) { if (tts === engine) engineReady = true }
                                initState.complete(Unit)
                            } else {
                                initState.completeExceptionally(IOException(JAPANESE_TTS_UNAVAILABLE_MESSAGE))
                            }
                        } else if (!initState.isCompleted) {
                            initState.completeExceptionally(IOException("TextToSpeech の初期化に失敗しました"))
                        }
                    }
                }
            }.getOrElse { error ->
                initState.completeExceptionally(error)
                return@post
            }
            createdEngine = created
            val keepEngine = synchronized(lock) {
                if (closed || this.initState !== state || state.isCompleted) false else {
                    tts = created
                    engineReady = false
                    true
                }
            }
            if (!keepEngine) {
                val _ = runCatching { created.shutdown() }
                initState.completeExceptionally(CancellationException("TextSpeaker を閉じました"))
                return@post
            }
            created.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    // No-op
                }

                override fun onDone(utteranceId: String?) {
                    handleUtteranceResult(utteranceId, null)
                }

                @Deprecated(
                    message = "Legacy callback for older APIs",
                    replaceWith = ReplaceWith("onError(utteranceId, TextToSpeech.ERROR)", "android.speech.tts.TextToSpeech")
                )
                override fun onError(utteranceId: String?) {
                    invalidateEngine(created, utteranceId)
                    handleUtteranceResult(utteranceId, IOException("読み上げ中にエラーが発生しました"))
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    if (errorCode == TextToSpeech.ERROR_SERVICE || errorCode == TextToSpeech.ERROR_OUTPUT ||
                        errorCode == TextToSpeech.ERROR_SYNTHESIS) invalidateEngine(created, utteranceId)
                    handleUtteranceResult(
                        utteranceId,
                        IOException("読み上げ中にエラーが発生しました (code: $errorCode)")
                    )
                }

                // QUEUE_FLUSH で中断された発話は onDone/onError ではなく onStop で
                // 通知されるため、ここで解放しないと continuation が30秒タイムアウト
                // まで残り続ける(iOS 側の didCancelSpeechUtterance に相当)
                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    handleUtteranceStopped(utteranceId)
                }
            })
        }
        return state
    }

    private suspend fun awaitTts(): TextToSpeech {
        val state = requestInitialization()
        try {
            withTimeout(INITIALIZATION_TIMEOUT_MILLIS) { state.await() }
        } catch (timeout: TimeoutCancellationException) {
            val failure = IOException("TextToSpeech の初期化がタイムアウトしました", timeout)
            // Fails only this attempt; the next request starts a new initialization.
            state.completeExceptionally(failure)
            throw failure
        }
        return synchronized(lock) { tts.takeIf { initState === state } }
            ?: throw IOException("TextToSpeech の初期化に失敗しました")
    }

    private suspend fun preparePlayback() {
        if (synchronized(lock) { playbackLease != null }) return
        val owner = currentCoroutineContext()[Job]
        val lease = AndroidSpeechPlaybackService.acquire(
            appContext,
            onStop = {
                owner?.cancel(CancellationException("読み上げを停止しました"))
                stop()
            },
            onFocusPause = ::pauseForFocus,
            onFocusResume = ::resumeAfterFocus
        )
        val keep = synchronized(lock) {
            if (closed || playbackLease != null) false else { playbackLease = lease; true }
        }
        if (!keep) lease.close()
    }

    override suspend fun prepare() {
        preparePlayback()
        try { awaitTts() } catch (failure: Throwable) { releasePlayback(); throw failure }
    }

    private fun releasePlayback() {
        synchronized(lock) { playbackLease.also { playbackLease = null } }?.close()
    }

    override suspend fun speak(text: String) {
        if (text.isBlank()) return
        // The engine refuses a text over its input limit (an ERROR that also dropped the engine): a longer post is read
        // in parts cut at sentence ends, one after the other (audit 2026-12-08 S16-02).
        for (part in splitTextForSpeech(text, maxSpeechPartChars(TextToSpeech.getMaxSpeechInputLength(), speechSettings.rate))) speakPart(part)
    }

    private suspend fun speakPart(text: String) {
        if (text.isBlank()) return
        if (closed) throw CancellationException("TextSpeaker は既に閉じられています")
        // タイムアウトを追加してコルーチンがハングするのを防ぐ
        // 初期化待ちもタイムアウト内に含める: TTSエンジンが初期化コールバックを
        // 返さない端末で speak() が永久サスペンドするのを防ぐ
        try {
            // Capture the session job before entering the per-utterance timeout.
            preparePlayback()
            AndroidSpeechPlaybackService.keepAwake()
            withSpeakingTimeout(calculateTextSpeakerTimeoutMillis(text, speechSettings.rate)) {
                val engine = awaitTts()
                suspendCancellableCoroutine<Unit> { continuation ->
                    val utteranceId = UUID.randomUUID().toString()
                    synchronized(lock) {
                        // 最大数チェックでメモリリークを防ぐ
                        if (continuations.size >= MAX_PENDING_UTTERANCES) {
                            Logger.w("TextSpeaker", "Too many pending utterances (${continuations.size}), clearing old ones")
                            // 古いcontinuationsをキャンセル
                            val oldContinuations = continuations.values.toList()
                            continuations.clear()
                            oldContinuations.forEach { it.cancel(CancellationException("Too many pending utterances")) }
                        }
                        continuations[utteranceId] = continuation
                    }
                    continuation.invokeOnCancellation {
                        synchronized(lock) { continuations.remove(utteranceId) }
                        engineHandler.post {
                            val shouldStop = synchronized(lock) {
                                if (activeUtteranceId == utteranceId) {
                                    activeUtteranceId = null
                                    true
                                } else false
                            }
                            if (shouldStop) { val _ = runCatching { engine.stop() } }
                        }
                    }
                    engineHandler.post {
                        if (!continuation.isActive) return@post
                        if (closed) {
                            handleUtteranceResult(
                                utteranceId,
                                CancellationException("TextSpeaker は既に閉じられています")
                            )
                            return@post
                        }
                        var deferredForFocus = false
                        val maySpeak = synchronized(lock) {
                            if (!continuation.isActive) false else {
                                activeUtteranceId = utteranceId
                                activeUtteranceText = text
                                if (focusPaused) {
                                    // Another app holds the audio focus for now: speak on resume.
                                    replay = utteranceId to text
                                    deferredForFocus = true
                                }
                                true
                            }
                        }
                        if (!maySpeak || deferredForFocus) return@post
                        startUtterance(engine, utteranceId, text)
                    }
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            throw IOException("読み上げがタイムアウトしました", timeout)
        } catch (timeout: SpeakingTimeLimitExceeded) {
            throw IOException("読み上げがタイムアウトしました", timeout)
        }
    }

    /** The utterance's time limit stops while it is paused for the audio focus (L117). */
    private suspend fun <T> withSpeakingTimeout(limitMillis: Long, block: suspend CoroutineScope.() -> T): T =
        withPauseAwareTimeout(limitMillis, isPaused = { synchronized(lock) { focusPaused } },
            onTimeout = ::SpeakingTimeLimitExceeded, block = block)

    private fun startUtterance(engine: TextToSpeech, utteranceId: String, text: String) {
        val settings = speechSettings
        val params = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
        }
        val speakResult = runCatching {
            val voices = engine.voices.orEmpty()
            val voice = voices.firstOrNull { it.name == settings.voiceId && it.locale.language == "ja" }
                ?: voices.firstOrNull { it.name == defaultJapaneseVoice }
            if (voice != null) engine.voice = voice
            engine.setSpeechRate(settings.rate.coerceIn(0.5f, 2f))
            engine.setPitch(settings.pitch.coerceIn(0.5f, 2f))
            engine.setAudioAttributes(speechAudioAttributes())
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        }.getOrElse { error ->
            invalidateEngine(engine, utteranceId)
            handleUtteranceResult(utteranceId, error)
            return
        }
        if (speakResult == TextToSpeech.ERROR) {
            invalidateEngine(engine, utteranceId)
            handleUtteranceResult(utteranceId, IOException("読み上げの開始に失敗しました"))
        }
    }

    /** A short audio-focus loss (call, prompt): silence the engine but keep the reading alive. */
    private fun pauseForFocus() {
        synchronized(lock) {
            if (focusPaused || closed) return
            focusPaused = true
            val id = activeUtteranceId
            val text = activeUtteranceText
            if (id != null && text != null && continuations.containsKey(id)) {
                replay = id to text
                // engine.stop() reports onStop for this utterance; that is not a user stop.
                stopsToIgnore[id] = (stopsToIgnore[id] ?: 0) + 1
            }
        }
        engineHandler.post { engineToStop()?.stop() }
    }

    /** The engine a stop goes to: none until it has started (one whose binding failed is left alone). */
    internal fun engineToStop(): TextToSpeech? = synchronized(lock) { tts?.takeIf { engineReady } }

    private fun resumeAfterFocus() {
        val pending = synchronized(lock) {
            if (!focusPaused) return
            focusPaused = false
            replay.also { replay = null }
        } ?: return
        val (utteranceId, text) = pending
        engineHandler.post {
            val engine = synchronized(lock) {
                if (closed || !continuations.containsKey(utteranceId)) null else {
                    activeUtteranceId = utteranceId
                    tts
                }
            } ?: return@post
            startUtterance(engine, utteranceId, text)
        }
    }

    override fun stop() {
        releasePlayback()
        cancelPending(CancellationException("ユーザーにより読み上げが停止されました"))
        engineHandler.post { engineToStop()?.stop() }
    }

    override fun close() {
        releasePlayback()
        val (engine, state) = synchronized(lock) {
            closed = true
            (tts to initState).also { tts = null; engineReady = false }
        }
        if (!state.isCompleted) {
            state.completeExceptionally(CancellationException("TextSpeaker を閉じました"))
        }
        cancelPending(CancellationException("TextSpeaker を閉じました"))
        engineHandler.post {
            val _ = runCatching { engine?.shutdown() }
            engineThread.quitSafely()
        }
    }

    private fun invalidateEngine(engine: TextToSpeech, utteranceId: String?) {
        val stale = synchronized(lock) {
            if (tts !== engine || activeUtteranceId != utteranceId) null else {
                tts = null
                engineReady = false
                initState = CompletableDeferred()
                initializationRequested = false
                engine
            }
        } ?: return
        engineHandler.post { val _ = runCatching { stale.shutdown() } }
    }

    private fun handleUtteranceResult(utteranceId: String?, error: Throwable?) {
        if (utteranceId == null) {
            Logger.w("TextSpeaker", "Received callback with null utteranceId")
            return
        }
        val continuation = synchronized(lock) {
            if (activeUtteranceId == utteranceId) activeUtteranceId = null
            if (replay?.first == utteranceId) replay = null
            stopsToIgnore.remove(utteranceId)
            continuations.remove(utteranceId)
        }
        if (continuation == null) {
            Logger.w("TextSpeaker", "Received callback for unknown utteranceId: $utteranceId (possibly cancelled or timed out)")
            return
        }
        if (!continuation.isActive) return
        runCatching {
            if (error == null) {
                continuation.resume(Unit)
            } else {
                continuation.resumeWithException(error)
            }
        }.onFailure {
            // TTS may report completion just after the speak timeout/cancellation.
            // Never let a late engine callback crash the UI process.
            Logger.w("TextSpeaker", "Ignoring a late TTS callback: ${it.message}")
        }
    }

    private fun handleUtteranceStopped(utteranceId: String?) {
        if (utteranceId == null) return
        val continuation = synchronized(lock) {
            val ignored = stopsToIgnore[utteranceId] ?: 0
            if (ignored > 0) {
                // Our own pause for audio focus: the utterance is still wanted.
                if (ignored == 1) stopsToIgnore.remove(utteranceId) else stopsToIgnore[utteranceId] = ignored - 1
                return
            }
            if (activeUtteranceId == utteranceId) activeUtteranceId = null
            continuations.remove(utteranceId)
        }
        continuation?.cancel(CancellationException("読み上げが停止されました"))
    }

    private fun cancelPending(reason: CancellationException) {
        val pending = synchronized(lock) {
            val copy = continuations.values.toList()
            continuations.clear()
            // A stopped speaker must not stay paused for a focus loss that no
            // longer concerns it, nor replay an utterance nobody waits for.
            focusPaused = false
            replay = null
            stopsToIgnore.clear()
            copy
        }
        pending.forEach { it.cancel(reason) }
    }
}

/** Device tests put a silent engine here: with none, a test of reading aloud depends on the voices its emulator has. */
@Volatile
internal var systemSpeechEngineForTest: (() -> SpeechBackend)? = null

internal fun createSystemSpeechEngine(platformContext: Context?): SpeechBackend =
    systemSpeechEngineForTest?.invoke() ?: SystemSpeechEngine(platformContext)

/** The utterance ran past its limit (not a cancellation: the caller shows it as an error). */
/**
 * [text] in parts of at most [maxLength] characters, each cut after the last sentence end (。！？!? or a line break)
 * that fits, or at [maxLength] when none does; a surrogate pair is never split. The whole text when it fits.
 */
internal fun splitTextForSpeech(text: String, maxLength: Int): List<String> {
    val limit = maxLength.coerceAtLeast(2)
    if (text.length <= limit) return listOf(text)
    val parts = mutableListOf<String>()
    var start = 0
    while (text.length - start > limit) {
        val window = text.substring(start, start + limit)
        var cut = window.indexOfLast { it in "。！？!?\n" } + 1
        if (cut <= 0) {
            cut = limit
            if (Character.isHighSurrogate(window[cut - 1])) cut -= 1
        }
        parts += text.substring(start, start + cut)
        start += cut
    }
    if (start < text.length) parts += text.substring(start)
    return parts
}

private class SpeakingTimeLimitExceeded : Exception("読み上げがタイムアウトしました")
