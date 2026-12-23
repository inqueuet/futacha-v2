package com.valoser.futacha.shared.audio.voicevox

import android.content.Context
import android.media.AudioFormat
import android.media.AudioTrack
import com.valoser.futacha.shared.audio.AndroidSpeechPlaybackService
import com.valoser.futacha.shared.audio.exchange
import com.valoser.futacha.shared.audio.speechAudioAttributes
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class AndroidVoicePcmPlayer(context: Context) : VoicePcmPlayer {
    /** The application's context: a given Activity is never kept past it. */
    private val context: Context = context.applicationContext
    private val track = MutableStateFlow<AudioTrack?>(null)
    private val lease = MutableStateFlow<AutoCloseable?>(null)
    private val prepareLock = Mutex()
    @Volatile private var closed = false
    private val paused = MutableStateFlow(false)
    override suspend fun prepare(onStop: () -> Unit) = prepareLock.withLock {
        check(!closed)
        if (lease.value == null) {
            paused.value = false
            val caller = currentCoroutineContext()[Job]
            val held = AndroidSpeechPlaybackService.acquire(context,
                onFocusPause = { paused.value = true; val _ = runCatching { track.value?.pause() } },
                onFocusResume = { paused.value = false; val _ = runCatching { track.value?.play() } },
                onStop = { caller?.cancel(); onStop() })
            if (closed || !lease.compareAndSet(null, held)) held.close()
            try { currentCoroutineContext().ensureActive() }
            catch (cancelled: CancellationException) { stop(); throw cancelled }
        }
    }
    override suspend fun play(wav: ByteArray) = withContext(Dispatchers.IO) {
        ensureActive()
        AndroidSpeechPlaybackService.keepAwake()
        val pcm = voicePcm(wav)
        val (output, static) = createOutput(pcm)
        try {
            ensureActive()
            check(!closed && track.compareAndSet(null, output))
            val watchdog = VoicePcmPlaybackWatchdog()
            var written = 0
            if (static) {
                // A static write replaces the shared buffer, so load the complete
                // clip in one call before play (including a one-frame clip).
                written = output.write(wav, pcm.offset, pcm.bytes, AudioTrack.WRITE_NON_BLOCKING)
                check(written == pcm.bytes) { "音声データを準備できませんでした" }
                ensureActive()
                startUnlessPaused(output)
            } else {
                startUnlessPaused(output)
                while (written < pcm.bytes) {
                    ensureActive()
                    val count = output.write(wav, pcm.offset + written, minOf(8192, pcm.bytes - written), AudioTrack.WRITE_NON_BLOCKING)
                    check(count >= 0) { "音声を再生できませんでした" }
                    written += count
                    watchdog.observe(written, output.playbackHeadPosition.toLong() and 0xffffffffL, paused.value)
                    if (count == 0) delay(10)
                }
            }
            while (true) {
                ensureActive()
                val played = output.playbackHeadPosition.toLong() and 0xffffffffL
                if (played >= pcm.bytes / 2) break
                watchdog.observe(written, played, paused.value)
                delay(10)
            }
        } finally {
            track.compareAndSet(output, null)
            val _ = runCatching { output.stop() }
            output.release()
        }
    }

    /**
     * Plays [output] unless the reading is paused for another sound. A pause that lands between the check and the play
     * paused the track before it played, and the play then went on over the other sound: the check is made again after.
     */
    private fun startUnlessPaused(output: AudioTrack) {
        // Until the track is as asked: a resume that landed between the check and the pause left it paused for ever.
        while (!paused.value) {
            output.play()
            if (!paused.value) return
            val _ = runCatching { output.pause() }
        }
    }

    private fun createOutput(pcm: VoicePcm): Pair<AudioTrack, Boolean> {
        fun build(mode: Int, bytes: Int): AudioTrack = AudioTrack.Builder()
            .setAudioAttributes(speechAudioAttributes())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(pcm.sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(mode).setBufferSizeInBytes(bytes).build()
        val bufferBytes = maxOf(16384, AudioTrack.getMinBufferSize(pcm.sampleRate,
            AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT))
        val streaming = build(AudioTrack.MODE_STREAM, bufferBytes)
        val fillsBuffer = try { pcm.bytes / 2 >= streaming.bufferCapacityInFrames }
        catch (failure: Throwable) { streaming.release(); throw failure }
        if (fillsBuffer) return streaming to false
        // The actual capacity may be rounded up by the output device. Short clips
        // use a fully preloaded static buffer, supported on every voice-capable OS.
        streaming.release()
        return build(AudioTrack.MODE_STATIC, pcm.bytes) to true
    }
    override fun interrupt() {
        val _ = runCatching { track.value?.pause() }
        val _ = runCatching { track.value?.flush() }
    }
    override fun stop() {
        interrupt()
        lease.exchange(null)?.close()
    }
    override fun close() { closed = true; stop() }
}
