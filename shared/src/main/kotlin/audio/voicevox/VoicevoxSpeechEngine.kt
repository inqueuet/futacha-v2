package com.valoser.futacha.shared.audio.voicevox

import com.valoser.futacha.shared.util.cleanUpBestEffort
import com.valoser.futacha.shared.audio.*
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

// Includes old roots whose cancelled synchronous native call has not returned yet.
private val nativeExecution = Mutex()
private val voicePlayback = Mutex()
private class SharedVoiceModel(val key: Pair<VoicePlatform, VoicePack>, val session: VoiceNativeSession, var users: Int = 0)
// Multiple speakers in one root (thread and settings sample) share the loaded model.
// Access, reference counts and all C calls are serialized by nativeExecution.
private val nativeModels = mutableMapOf<Pair<VoicePlatform, VoicePack>, SharedVoiceModel>()

internal class VoicevoxSpeechEngine(
    private val runtime: SpeechRuntime,
    private val acquirePack: suspend () -> VoicePackLease = runtime.assets::acquireVerifiedPack
) : SpeechBackend {
    override val supportsPitch = true
    private val settings = MutableStateFlow(SpeechSettings())
    private class Utterance(val job: Job) { val retainModel = MutableStateFlow(false) }
    private data class Resources(val generation: Long, val pack: VoicePackLease, val native: SharedVoiceModel)
    private val active = MutableStateFlow<Utterance?>(null)
    private val player = MutableStateFlow<VoicePcmPlayer?>(null)
    private val closed = MutableStateFlow(false)
    private val generation = MutableStateFlow(0L)
    private val execution = Mutex()
    private val prepareLock = Mutex()
    // Changed only under nativeExecution, on the native dispatcher.
    @Volatile private var resources: Resources? = null
    /** One sentence as it is spoken: another speed or pitch is another sound. */
    private data class SentenceKey(val sentence: String, val rate: Float, val pitch: Float)

    /**
     * The sentences made before their turn: the rest of this post's, then the posts told by [hintNext], at most
     * [VOICEVOX_SENTENCES_AHEAD]. They go on being made while the voice plays and after [speak] returned, so a short post
     * does not leave the long one after it to be made in silence. One that is no longer to come (a skip, a stop, new
     * settings) is dropped, and is never spoken for another text. A dropped one already in the engine ends there first;
     * the model is released after it ([nativeExecution]).
     */
    private val aheadLock = Any()
    // Guarded by aheadLock. The run whose model is loaded, or null while nothing may be made ahead.
    private var aheadRun: Long? = null
    private var rest: List<SentenceKey> = emptyList()
    private var upcoming: List<SentenceKey> = emptyList()
    private val made = LinkedHashMap<SentenceKey, Deferred<ByteArray?>>()
    private val making = CoroutineScope(SupervisorJob() + voiceNativeDispatcher)
    private val cleanup = CoroutineScope(SupervisorJob() + voiceNativeDispatcher + CoroutineExceptionHandler { _, failure ->
        Logger.e("VoicevoxSpeechEngine", "音声エンジンの解放に失敗しました", failure)
    })

    override fun configure(settings: SpeechSettings) { this.settings.value = settings }
    override fun hintNext(upcoming: List<UpcomingSpeech>) {
        val keys = upcoming.asSequence().flatMap { sentencesOf(it.text, it.settings) }.take(VOICEVOX_SENTENCES_AHEAD).toList()
        synchronized(aheadLock) { this.upcoming = keys; makeAhead() }
    }

    private fun sentencesOf(text: String, settings: SpeechSettings): List<SentenceKey> =
        voicevoxTextChunks(text).filter(::voicevoxHasSpokenText).map { SentenceKey(it, settings.rate, settings.voicevoxPitch) }

    /** A post begins: what was made for neither it nor the posts after it is dropped. */
    private fun postBegins(sentences: List<SentenceKey>, run: Long) = synchronized(aheadLock) {
        aheadRun = run
        rest = sentences
        // Only here: the posts after this one are told before it begins, when what was made for it is not among them.
        (made.keys - wanted()).forEach { made.remove(it)?.cancel() }
        makeAhead()
    }

    /** Tells what is left of the post being spoken, and makes what comes next. */
    private fun restIs(sentences: List<SentenceKey>) = synchronized(aheadLock) { rest = sentences; makeAhead() }

    private fun wanted(): Set<SentenceKey> =
        (rest.asSequence() + upcoming.asSequence()).distinct().take(VOICEVOX_SENTENCES_AHEAD).toSet()

    /** Under [aheadLock]. */
    private fun makeAhead() {
        val run = aheadRun?.takeIf { it == generation.value } ?: return
        for (key in wanted()) {
            if (key in made) continue
            if (made.size >= VOICEVOX_SENTENCES_AHEAD) break
            made[key] = making.async { synthesize(key, run) }
        }
    }

    /** [andUpcoming] false keeps what the next reading has told already. */
    private fun dropAhead(andUpcoming: Boolean) = synchronized(aheadLock) {
        aheadRun = null
        rest = emptyList()
        if (andUpcoming) upcoming = emptyList()
        made.values.forEach { it.cancel() }
        made.clear()
    }

    /** The sound of [key], or null when the engine cannot read it. */
    private suspend fun synthesize(key: SentenceKey, run: Long): ByteArray? = nativeExecution.withLock {
        currentCoroutineContext().ensureActive()
        val native = resources?.takeIf { it.generation == run }?.native?.session ?: throw CancellationException("読み上げを停止しました")
        val analyzed = try { native.query(key.sentence) } catch (_: VoiceTextAnalysisException) { return@withLock null }
        val original = Json.parseToJsonElement(analyzed).jsonObject
        val query = JsonObject(original + voicevoxQueryOverrides(key.rate, key.pitch)).toString()
        currentCoroutineContext().ensureActive()
        native.synthesize(query).also { currentCoroutineContext().ensureActive() }
    }

    /** The sound of [key], made ahead or now. A failure of one made ahead is not the answer: it is made again. */
    private suspend fun soundOf(key: SentenceKey, run: Long): ByteArray? {
        val ahead = synchronized(aheadLock) { made.remove(key) }
        if (ahead != null) try { return ahead.await() }
        catch (_: CancellationException) { currentCoroutineContext().ensureActive() }
        catch (failure: Exception) { Logger.w("VoicevoxSpeechEngine", "先に作った文を作り直します: ${failure.message}") }
        return withContext(voiceNativeDispatcher) { synthesize(key, run) }
    }

    override suspend fun availableVoices(): List<SpeechVoice> = emptyList()
    override suspend fun prepare() = prepareLock.withLock {
        check(!closed.value && runtime.platform.available) { runtime.platform.unavailableReason }
        if (player.value == null) {
            val created = runtime.platform.createPlayer()
            if (closed.value || !player.compareAndSet(null, created)) created.close()
        }
        check(!closed.value)
    }

    override suspend fun speak(text: String) {
        // MED-04: the reading session (the caller), as the system voice takes it. Headphones unplugged or the focus
        // lost between replies end the reading, instead of the next reply being spoken from the speaker.
        val session = currentCoroutineContext()[Job]
        // P12-07: the player registers its stop callback once per held playback protection, and skip/seek/pause keep
        // the protection: the callback goes through audioStopTarget, so it ends the session reading now, not the first.
        audioStopTarget = { session?.cancel(CancellationException("読み上げを停止しました")); stop() }
        speakIn(text, audioStop)
    }

    @Volatile private var audioStopTarget: (() -> Unit)? = null
    private val audioStop: () -> Unit = { audioStopTarget?.invoke() }

    private suspend fun speakIn(text: String, onAudioStop: () -> Unit) = coroutineScope {
        check(!closed.value)
        val call = Utterance(currentCoroutineContext()[Job]!!)
        active.exchange(call)?.job?.cancel()
        val configuration = settings.value
        val run = generation.value
        try {
            // Not on the native thread: it may be making a sentence ahead while this one starts to play.
            withContext(Dispatchers.Default) {
                execution.withLock {
                    voicePlayback.withLock {
                        ensureActive()
                        if (closed.value || run != generation.value) throw CancellationException("読み上げを停止しました")
                        val output = requireNotNull(player.value)
                        var completed = false
                        try {
                            output.prepare(onAudioStop)
                            if (resources?.generation != run) {
                                releaseResources()
                                val pack = acquirePack()
                                try {
                                    withContext(voiceNativeDispatcher) { nativeExecution.withLock {
                                        val key = runtime.platform to pack.pack
                                        val native = nativeModels.getOrPut(key) { SharedVoiceModel(key, runtime.platform.createNative(pack.pack)) }
                                        native.users++
                                        // Own synchronous creates before checking cancellation.
                                        resources = Resources(run, pack, native)
                                        try { ensureActive() }
                                        catch (cancelled: CancellationException) {
                                            if (!call.retainModel.value) releaseResourcesLocked()
                                            throw cancelled
                                        }
                                    } }
                                } catch (failure: Throwable) {
                                    if (resources?.pack !== pack) pack.close()
                                    throw failure
                                }
                            }
                            val sentences = sentencesOf(text, configuration)
                            postBegins(sentences, run)
                            for ((index, sentence) in sentences.withIndex()) {
                                ensureActive()
                                val wav = soundOf(sentence, run)
                                restIs(sentences.subList(index + 1, sentences.size))
                                ensureActive() // A stopped call never emits its late result.
                                if (wav == null) continue
                                require(wav.size in 44..16 * 1024 * 1024) { "音声データの長さが不正です" }
                                output.play(wav)
                            }
                            completed = true
                        } finally {
                            if (!completed) {
                                if (!call.retainModel.value) dropAhead(andUpcoming = false)
                                try { if (call.retainModel.value) output.interrupt() else output.stop() }
                                finally { if (!call.retainModel.value) cleanUpBestEffort("the speech resources") { releaseResources() } }
                            }
                        }
                    }
                }
            }
        } finally { active.compareAndSet(call, null) }
    }

    /** Skip/seek cancels the current utterance while keeping the verified model. */
    override fun interrupt() {
        dropAhead(andUpcoming = true)
        active.exchange(null)?.let { call ->
            call.retainModel.value = true
            call.job.cancel(CancellationException("読み上げ位置を変更しました"))
        }
        player.value?.interrupt()
    }

    override fun stop() {
        val stopped = generation.updateAndGet { it + 1 }
        dropAhead(andUpcoming = true)
        active.exchange(null)?.job?.cancel(CancellationException("読み上げを停止しました"))
        player.value?.stop()
        cleanup.launch {
            execution.withLock {
                if (resources?.generation?.let { it < stopped } == true) withContext(NonCancellable) { releaseResources() }
            }
        }
    }

    // Native destruction and releasing the pack are ordered after any synchronous
    // query/synthesis. Deletion cannot remove files which that call is still using.
    private suspend fun releaseResources() = withContext(NonCancellable + voiceNativeDispatcher) {
        nativeExecution.withLock { releaseResourcesLocked() }
    }

    private fun releaseResourcesLocked() {
        val old = resources ?: return
        resources = null
        try {
            if (--old.native.users == 0) {
                nativeModels.remove(old.native.key)
                old.native.session.close()
            }
        } finally { old.pack.close() }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        stop()
        making.cancel()
        player.exchange(null)?.close()
        cleanup.launch {
            try { execution.withLock { withContext(NonCancellable) { releaseResources() } } }
            finally { cleanup.cancel() }
        }
        runtime.remove(this)
    }
}

/** How many sentences are kept made before their turn: at most about 40 s of voice (2 MB) at the usual speed. */
internal const val VOICEVOX_SENTENCES_AHEAD = 4

/**
 * From this many letters on, a sentence is cut at a comma. The voice of a sentence is heard only once all of it is made,
 * which a slow phone does more slowly than it speaks: a sentence of 73 letters kept it silent for 15 seconds.
 */
private const val VOICEVOX_COMMA_CUT_LETTERS = 40
private const val VOICEVOX_SHORTEST_CUT_LETTERS = 10

internal fun voicevoxTextChunks(text: String, maximum: Int = 128): List<String> {
    require(maximum > 1)
    // C strings cannot contain NUL; preserve the remaining visible text.
    val value = text.replace('\u0000', ' ').encodeToByteArray().decodeToString()
    val result = ArrayList<String>()
    var start = 0
    while (start < value.length) {
        var end = start
        var boundary = -1
        var count = 0
        while (end < value.length && count < maximum) {
            val ch = value[end++]
            if (ch.isHighSurrogate() && end < value.length && value[end].isLowSurrogate()) end++
            count++
            if (ch in "。！？!?\n") { boundary = end; break }
            if (ch in "、，,　 " && count >= VOICEVOX_SHORTEST_CUT_LETTERS) boundary = end
            if (count >= VOICEVOX_COMMA_CUT_LETTERS && boundary > start) break
        }
        if (end < value.length && boundary > start) end = boundary
        result += value.substring(start, end)
        start = end
    }
    return result
}

/** Open JTalk rejects emoji/symbol-only sentences instead of returning silence.
 * Keep their original positions in chunking, but do not submit those sentences.
 * Supplementary CJK ideographs occupy surrogate pairs and must remain readable. */
internal fun voicevoxHasSpokenText(text: String): Boolean {
    if (text.any { it.isLetterOrDigit() }) return true
    for (index in 0 until text.lastIndex) {
        val high = text[index]
        val low = text[index + 1]
        if (high.isHighSurrogate() && low.isLowSurrogate()) {
            val scalar = 0x10000 + ((high.code - 0xd800) shl 10) + low.code - 0xdc00
            if (scalar in 0x20000..0x323af) return true
        }
    }
    return false
}

/** The query settings put over the analysed sentence; the pauses around a sentence are shorter than VOICEVOX's 0.1 s. */
internal fun voicevoxQueryOverrides(rate: Float, pitch: Float): Map<String, JsonPrimitive> = mapOf(
    "speedScale" to JsonPrimitive(rate.coerceIn(0.5f, 2f)),
    "pitchScale" to JsonPrimitive(pitch.coerceIn(-0.15f, 0.15f)),
    "prePhonemeLength" to JsonPrimitive(VOICEVOX_EDGE_PAUSE_SECONDS),
    "postPhonemeLength" to JsonPrimitive(VOICEVOX_EDGE_PAUSE_SECONDS),
    "outputSamplingRate" to JsonPrimitive(24000),
    "outputStereo" to JsonPrimitive(false)
)

internal const val VOICEVOX_EDGE_PAUSE_SECONDS = 0.04f
