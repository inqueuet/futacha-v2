package com.valoser.futacha.shared.audio.voicevox

import com.valoser.futacha.shared.audio.SpeechRuntime
import com.valoser.futacha.shared.audio.SpeechSettings
import kotlinx.coroutines.*
import okio.Path.Companion.toPath
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

class VoicevoxLookaheadTest {
    @Test
    fun theNextSentenceIsMadeWhileTheCurrentOnePlays() = runBlocking {
        val events = CopyOnWriteArrayList<String>()
        val platform = object : VoicePlatform {
            override val available = true
            override val unavailableReason = ""
            override fun directory() = "/lookahead".toPath()
            override fun availableBytes(required: Long) = Long.MAX_VALUE
            override fun createNative(pack: VoicePack) = object : VoiceNativeSession {
                override fun query(text: String) = "{}"
                override fun synthesize(query: String): ByteArray { events += "make"; return ByteArray(48) }
                override fun close() {}
            }
            override fun createPlayer() = object : VoicePcmPlayer {
                override suspend fun prepare(onStop: () -> Unit) {}
                override suspend fun play(wav: ByteArray) { events += "play-start"; delay(200); events += "play-end" }
                override fun stop() {}
                override fun close() {}
            }
        }
        val access = VoiceAssetAccess()
        val engine = VoicevoxSpeechEngine(SpeechRuntime(null, platform)) {
            access.lease { VoicePack("/l/0.vvm".toPath(), "/l/dict".toPath()) }
        }
        try {
            engine.prepare()
            engine.speak("一つ目の文。".repeat(30) + "二つ目の文。".repeat(30))
        } finally { engine.close() }
        val firstEnd = events.indexOf("play-end")
        assertTrue(events.count { it == "make" } >= 2, events.toString())
        assertTrue(events.lastIndexOf("make") < events.lastIndexOf("play-end"), events.toString())
        assertTrue(events.subList(0, firstEnd).count { it == "make" } >= 2, "the second sentence waits for the first to end: $events")
    }

    @Test
    fun thePausesAroundASentenceAreShort() {
        val overrides = voicevoxQueryOverrides(1f, 0f)
        assertEquals(VOICEVOX_EDGE_PAUSE_SECONDS, overrides.getValue("prePhonemeLength").content.toFloat())
        assertEquals(VOICEVOX_EDGE_PAUSE_SECONDS, overrides.getValue("postPhonemeLength").content.toFloat())
        assertTrue(VOICEVOX_EDGE_PAUSE_SECONDS < 0.1f)
    }

    private fun told(vararg texts: String, rate: Float = 1f) = texts.map { com.valoser.futacha.shared.audio.UpcomingSpeech(it, SpeechSettings(rate = rate)) }

    /** Short posts are over before a long one after them is made: it is begun while the posts before it are read. */
    @Test
    fun severalPostsAreMadeAheadUpToTheLimitEachInItsOwnVoice() = runBlocking {
        val r = Recording()
        try {
            r.engine.prepare()
            val posts = told("二。") + com.valoser.futacha.shared.audio.UpcomingSpeech("引用。", SpeechSettings(voicevoxPitch = -0.15f)) + told("四。", "五。", "六。", "七。")
            r.engine.hintNext(posts)
            r.engine.speak("一。")
            assertEquals(listOf("一。", "二。", "引用。", "四。", "五。"), r.made(), "no more than $VOICEVOX_SENTENCES_AHEAD ahead")
            r.engine.hintNext(posts.drop(3))
            r.events.clear()
            r.engine.configure(SpeechSettings(voicevoxPitch = -0.15f))
            // The second post is passed over; the quote was made in the voice it is spoken in.
            r.engine.speak("引用。")
            assertFalse("引用。" in r.made(), "made ahead in its own voice: ${r.events}")
            r.engine.stop()
        } finally { r.engine.close() }
    }

    /** A post is over when its voice is: it does not wait for the sentences being made for the posts after it. */
    @Test
    fun speakingReturnsWhileTheNextPostIsStillBeingMade() = runBlocking {
        val r = Recording()
        try {
            r.engine.prepare()
            val release = java.util.concurrent.CountDownLatch(1)
            r.hold = { if ("長い" in it) check(release.await(10, java.util.concurrent.TimeUnit.SECONDS)) }
            r.engine.hintNext(told("長いレス。"))
            try { withTimeout(5_000) { r.engine.speak("短い。") } } finally { release.countDown() }
            r.engine.hintNext(emptyList())
            r.engine.speak("長いレス。")
            assertEquals(listOf("短い。", "長いレス。"), r.made())
        } finally { r.engine.close() }
    }

    /** A sentence made ahead that fails is made again at its turn; the reading does not end for it. */
    @Test
    fun aFailureMadeAheadIsNotTheAnswer() = runBlocking {
        val r = Recording()
        try {
            r.engine.prepare()
            var failures = 1
            r.hold = { if ("次" in it && failures-- > 0) error("once") }
            r.engine.hintNext(told("次。"))
            r.engine.speak("今。")
            r.engine.hintNext(emptyList())
            r.engine.speak("次。")
            assertEquals(listOf("今。", "次。", "次。"), r.made())
            assertEquals(2, r.events.count { it == "play" })
        } finally { r.engine.close() }
    }

    @Test
    fun aLongSentenceIsCutAtACommaAndAShortOneIsNot() {
        val long = "あと一時期カタログやスレの読み込みエラーが頻発したんだけどおま環だろうか、ログも無いからと全く詳細不明だけど、気になっているので書いておく"
        val chunks = voicevoxTextChunks(long)
        assertEquals(long, chunks.joinToString(""))
        assertTrue(chunks.size >= 2 && chunks.all { it.length <= 60 }, chunks.toString())
        assertEquals(listOf("はい、そうです、ありがとう。"), voicevoxTextChunks("はい、そうです、ありがとう。"))
        val none = "区切りの無い長い文".repeat(8)
        assertEquals(listOf(none), voicevoxTextChunks(none), "never cut inside a word below the engine's limit")
    }

    @Test
    fun everyCoreIsUsedUpToEight() {
        assertEquals(listOf(1, 4, 8, 8), listOf(1, 4, 8, 12).map { voiceThreads(lowRam = false, cores = it) })
        assertEquals(1, voiceThreads(lowRam = true, cores = 8))
        assertTrue("threads <= 8 ?" in java.io.File("src/nativeInterop/voicevox/FutachaVoicevox.c").readText(), "the native side takes as many")
    }

    private class Recording {
        @Volatile var hold: (String) -> Unit = {}
        fun made() = events.filter { it.startsWith("make:") }.map { it.removePrefix("make:") }
        val events = CopyOnWriteArrayList<String>()
        val platform = object : VoicePlatform {
            override val available = true
            override val unavailableReason = ""
            override fun directory() = "/lookahead".toPath()
            override fun availableBytes(required: Long) = Long.MAX_VALUE
            override fun createNative(pack: VoicePack) = object : VoiceNativeSession {
                override fun query(text: String) = "{\"t\":\"" + text + "\"}"
                override fun synthesize(query: String): ByteArray {
                    events += "make:" + query.substringAfter("\"t\":\"").substringBefore('"'); hold(query); return ByteArray(48)
                }
                override fun close() {}
            }
            override fun createPlayer() = object : VoicePcmPlayer {
                override suspend fun prepare(onStop: () -> Unit) {}
                override suspend fun play(wav: ByteArray) { events += "play"; delay(100) }
                override fun stop() {}
                override fun close() {}
            }
        }
        val access = VoiceAssetAccess()
        val engine = VoicevoxSpeechEngine(SpeechRuntime(null, platform)) {
            access.lease { VoicePack("/l/0.vvm".toPath(), "/l/dict".toPath()) }
        }
    }

    /** may 1449255847: the next post's first sentence is made while this post plays, and not made again. */
    @Test
    fun theNextPostsStartIsMadeWhileThisPostPlays() = runBlocking {
        val r = Recording()
        try {
            r.engine.prepare()
            r.engine.hintNext(told("次のレス。"))
            r.engine.speak("今のレス。")
            assertEquals(setOf("make:今のレス。", "make:次のレス。", "play"), r.events.toSet(), r.events.toString())
            assertEquals("make:今のレス。", r.events.first())
            r.events.clear()
            // As every reading does: what follows is told before the post is spoken, and does not drop what was made for it.
            r.engine.hintNext(emptyList())
            r.engine.speak("次のレス。")
            assertEquals(listOf("play"), r.events.toList(), "the made-ahead sentence is played without making it again")
        } finally { r.engine.close() }
    }

    @Test
    fun aStopOrNewSettingsDropTheMadeAheadSentence() = runBlocking {
        val r = Recording()
        try {
            r.engine.prepare()
            r.engine.hintNext(told("次のレス。"))
            r.engine.speak("今のレス。")
            r.engine.configure(SpeechSettings(rate = 1.5f))
            r.events.clear()
            r.engine.speak("次のレス。")
            assertEquals(listOf("make:次のレス。", "play"), r.events.toList(), "new settings make it again")

            r.engine.hintNext(told("三つ目。", rate = 1.5f))
            r.engine.speak("今のレス。")
            r.engine.stop()
            r.engine.prepare()
            r.events.clear()
            r.engine.speak("三つ目。")
            assertEquals(listOf("make:三つ目。", "play"), r.events.toList(), "a stop makes it again")

            r.engine.hintNext(told("四つ目。", rate = 1.5f))
            r.engine.speak("今のレス。")
            r.events.clear()
            r.engine.speak("別のレス。")
            assertEquals(listOf("make:別のレス。", "play"), r.events.toList(), "another post (a skip) is not given the made-ahead one")
        } finally { r.engine.close() }
    }

    @Test
    fun withoutAHintNothingIsMadeAhead() = runBlocking {
        val r = Recording()
        try {
            r.engine.prepare()
            r.engine.speak("今のレス。")
            assertEquals(listOf("make:今のレス。", "play"), r.events.toList())
        } finally { r.engine.close() }
    }
}
