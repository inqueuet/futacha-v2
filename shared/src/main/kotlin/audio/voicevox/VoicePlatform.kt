package com.valoser.futacha.shared.audio.voicevox


import kotlinx.coroutines.CoroutineDispatcher
import okio.Path
import android.content.Context
import android.os.Build
import android.os.Process
import com.valoser.futacha.shared.util.DiskSpace
import com.valoser.futacha.shared.util.detectDevicePerformanceProfile
import kotlinx.coroutines.asCoroutineDispatcher
import okio.Path.Companion.toPath
import java.util.concurrent.Executors

internal interface VoicePlatform {
    val available: Boolean
    val unavailableReason: String
    fun directory(): Path
    /** The free bytes for a download of [required] bytes (the system may clear its cache for it), or null when unknown. */
    fun availableBytes(required: Long): Long?
    fun createNative(pack: VoicePack): VoiceNativeSession
    fun createPlayer(): VoicePcmPlayer
}
internal class VoiceTextAnalysisException(message: String) : IllegalArgumentException(message)

internal interface VoiceNativeSession : AutoCloseable {
    fun query(text: String): String
    fun synthesize(query: String): ByteArray
}
internal interface VoicePcmPlayer : AutoCloseable {
    suspend fun prepare(onStop: () -> Unit)
    suspend fun play(wav: ByteArray)
    fun interrupt() { stop() }
    fun stop()
}

internal val voiceNativeDispatcher: CoroutineDispatcher by lazy {
    Executors.newSingleThreadExecutor { task -> Thread(task, "FutachaVoicevox").apply { isDaemon = true } }.asCoroutineDispatcher()
}
internal fun createVoicePlatform(context: Context?): VoicePlatform = AndroidVoicePlatform(requireNotNull(context).applicationContext)

private class AndroidVoicePlatform(context: Context) : VoicePlatform {
    /** The application's context: a given Activity is never kept past it. */
    private val context: Context = context.applicationContext
    override val available: Boolean get() = Build.VERSION.SDK_INT >= 29 && Process.is64Bit()
    override val unavailableReason = "ずんだもんにはAndroid 10以降の64bit環境が必要です"
    override fun directory(): Path = context.noBackupFilesDir.absolutePath.toPath().resolve("voice_assets")
    override fun availableBytes(required: Long): Long? = DiskSpace.freeFor(context, context.noBackupFilesDir, required)
    override fun createPlayer(): VoicePcmPlayer = AndroidVoicePcmPlayer(context)
    override fun createNative(pack: VoicePack): VoiceNativeSession {
        check(available) { unavailableReason }
        VoicevoxNative.ensureLoaded()
        // The threads the engine starts take this one's priority: they use every core, and give way to the screen.
        Process.setThreadPriority(VOICE_THREAD_PRIORITY)
        val handle = VoicevoxNative.open("libvoicevox_core.so", "libvoicevox_onnxruntime.so", pack.dictionary.toString(),
            pack.model.toString(), voiceThreads(detectDevicePerformanceProfile(context).isLowRam, Runtime.getRuntime().availableProcessors()))
        check(handle != 0L)
        return object : VoiceNativeSession {
            override fun query(text: String): String {
                val bytes = VoicevoxNative.query(handle, text.encodeToByteArray())
                if (bytes.isEmpty()) throw VoiceTextAnalysisException("入力テキストの解析に失敗しました")
                return bytes.decodeToString()
            }
            override fun synthesize(query: String): ByteArray = VoicevoxNative.synthesize(handle, query.encodeToByteArray())
            override fun close() = VoicevoxNative.close(handle)
        }
    }
}

/** Below the screen's threads, above the background group (which may get only the slowest cores). */
private const val VOICE_THREAD_PRIORITY = 5

/**
 * Every core, at most 8. On an 8-core phone (MT6835) two threads took 1.35 times as long as the voice lasts, so the
 * reading fell silent between sentences; eight took about as long as it lasts. The engine stops once
 * [VOICEVOX_SENTENCES_AHEAD] sentences are made.
 */
internal fun voiceThreads(lowRam: Boolean, cores: Int): Int = if (lowRam) 1 else cores.coerceIn(1, 8)

internal object VoicevoxNative {
    private val library = com.valoser.futacha.shared.util.NativeOnce { System.loadLibrary("futacha_voicevox_bridge") }
    fun ensureLoaded() = library.get()
    external fun open(core: String, runtime: String, dictionary: String, model: String, threads: Int): Long
    external fun query(handle: Long, utf8: ByteArray): ByteArray
    external fun synthesize(handle: Long, utf8: ByteArray): ByteArray
    external fun close(handle: Long)
}
