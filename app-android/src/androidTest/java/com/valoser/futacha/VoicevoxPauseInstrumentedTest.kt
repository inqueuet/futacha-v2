package com.valoser.futacha

import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.audio.SpeechEngineKind
import com.valoser.futacha.shared.audio.SpeechRuntime
import com.valoser.futacha.shared.audio.SpeechSettings
import com.valoser.futacha.shared.audio.createTextSpeaker
import com.valoser.futacha.shared.audio.voicevox.VoiceAssetManifest
import com.valoser.futacha.shared.audio.voicevox.VoiceAssetStore
import com.valoser.futacha.shared.audio.voicevox.VoiceNativeSession
import com.valoser.futacha.shared.audio.voicevox.VoicePack
import com.valoser.futacha.shared.audio.voicevox.VoicePcmPlayer
import com.valoser.futacha.shared.audio.voicevox.VoicePlatform
import com.valoser.futacha.shared.audio.voicevox.createVoicePlatform
import com.valoser.futacha.shared.audio.voicevox.voicePcm
import com.valoser.futacha.shared.download.AssetDistribution
import com.valoser.futacha.shared.download.AssetDownloader
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okio.BufferedSink
import okio.Path.Companion.toPath
import okio.source
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume
import org.junit.Test

/**
 * How long the reading is silent between posts with the real voice on this device. Nothing sounds: the player only waits
 * as long as the sentence lasts. Prints one line per sentence and the pauses (logcat tag VoicePause).
 */
class VoicevoxPauseInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.noBackupFilesDir, "voice-pause-${System.nanoTime()}")
    private val fixtures = InstrumentationRegistry.getArguments().getString("voiceFixtureRoot")?.let(::File)
        ?: File(context.getExternalFilesDir(null), "voice-fixtures")

    /** [lasts] is how long the sound is: a pause is counted from its end, not from when the waiting coroutine ran again. */
    private class Played(val from: Long, val lasts: Long)

    private val made = CopyOnWriteArrayList<Pair<Long, Long>>()
    private val played = CopyOnWriteArrayList<Played>()

    private val platform = object : VoicePlatform by createVoicePlatform(context) {
        override fun directory() = root.absolutePath.toPath()
        override fun createNative(pack: VoicePack): VoiceNativeSession {
            val real = createVoicePlatform(context).createNative(pack)
            return object : VoiceNativeSession by real {
                override fun synthesize(query: String): ByteArray {
                    val from = System.nanoTime()
                    log("make start")
                    val wav = real.synthesize(query)
                    made += (System.nanoTime() - from) / 1_000_000 to voicePcm(wav).bytes / 48L
                    log("make end, took ${made.last().first} ms for ${made.last().second} ms")
                    return wav
                }
            }
        }
        override fun createPlayer() = object : VoicePcmPlayer {
            override suspend fun prepare(onStop: () -> Unit) = Unit
            override suspend fun play(wav: ByteArray) {
                val lasts = voicePcm(wav).bytes / 48L
                played += Played(System.nanoTime(), lasts)
                log("play start, $lasts ms")
                delay(lasts)
                log("play end")
            }
            override fun stop() = Unit
            override fun close() = Unit
        }
    }
    private val assets = VoiceAssetStore({ root.absolutePath.toPath() }, { Long.MAX_VALUE }, downloader = {
        object : AssetDownloader {
            override suspend fun download(distribution: AssetDistribution, sink: BufferedSink) {
                val file = File(fixtures, if (distribution == VoiceAssetManifest.model) "0.vvm" else "dictionary.tar.gz")
                file.source().use { sink.writeAll(it) }
            }
        }
    })

    private val began = System.nanoTime()
    private fun log(what: String) { android.util.Log.i("VoicePause", "${(System.nanoTime() - began) / 1_000_000} $what") }

    @After fun cleanUp() { runBlocking { assets.delete() }; root.deleteRecursively() }

    @Test fun pausesBetweenPosts() = runBlocking {
        Assume.assumeTrue(platform.available && File(fixtures, "0.vvm").exists())
        assets.install()
        val runtime = SpeechRuntime(context, platform, assets)
        val speaker = createTextSpeaker(context, runtime)
        try {
            speaker.configure(SpeechSettings(engine = SpeechEngineKind.VOICEVOX_ZUNDAMON))
            POSTS.forEachIndexed { index, text ->
                speaker.hintNextTexts(POSTS.drop(index + 1).take(4))
                log("post ${index + 1} speak")
                speaker.speak(text)
            }
        } finally { speaker.close(); runtime.close() }
        assertEquals("every sentence is made once", played.size, made.size)
        val pauses = played.zipWithNext { a, b -> (b.from - a.from) / 1_000_000 - a.lasts }
        android.util.Log.i("VoicePause", "pauses ms: $pauses")
        android.util.Log.i("VoicePause", "total made ${made.sumOf { it.first }} ms for ${made.sumOf { it.second }} ms of voice; " +
            "silent ${pauses.sum()} ms, longest ${pauses.maxOrNull()} ms")
        Unit
    }

    private companion object {
        /** Short posts between long ones, as a thread has them. */
        val POSTS = listOf(
            "立て乙",
            "色々更新してくれてありがとう、そんなやってくれてる中大変かも知れないけどカタログをリストで表示させたときサムネイルを大きくする方法ってないだろうか",
            "草",
            "お疲れ様です更新頻度高くてどんどん良くなってると思う可能ならカタログで消したらそのまま非表示にする機能もほしい",
            "わかる",
            "それな",
            "あと一時期カタログやスレの読み込みエラーが頻発したんだけどおま環だろうか、ログも無いからと全く詳細不明だけど",
            "なるほど。ありがとう。試してみるね。",
            "条件不明なんだけどそうだね入れる時にたまにエラーが出る事が有る、立ち上げ直すと解消されるんだけどね",
        )
    }
}
