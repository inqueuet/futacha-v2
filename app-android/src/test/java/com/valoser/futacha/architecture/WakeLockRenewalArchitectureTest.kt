package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every wake lock has a time limit (against a lock left behind), and the work it keeps awake may run longer: the
 * thread save's 3-hour lock lapsed under a longer save. Each place that makes one is listed with the test of how it stays
 * held: the thread save runs a save past the limit and finds it held; the reading takes it again before each utterance
 * ([theReadingRenewsBeforeEachUtterance]), and its test checks the limit outlasts the longest utterance. A new place
 * fails here until it has one.
 */
class WakeLockRenewalArchitectureTest {
    private val renewedIn = mapOf(
        "AndroidThreadSaveForegroundService.kt" to "shared/src/test/kotlin/service/ThreadSaveWakeLockRenewalTest.kt",
        "AndroidSpeechPlaybackService.kt" to "shared/src/test/kotlin/audio/ReadAloudWakeLockTimeoutTest.kt",
    )

    /** Both speakers take the reading's wake lock again before they speak, so no utterance outlives it. */
    @Test fun theReadingRenewsBeforeEachUtterance() {
        val speakers = mapOf("TextSpeaker.kt" to "private suspend fun speakPart(", "VoicePcmPlayer.kt" to "override suspend fun play(")
        speakers.forEach { (name, head) ->
            val code = ProductionCode.files.single { it.nameWithExtension == name }.text
            val body = code.substringAfter(head, "").substringBefore("\n    }\n")
            assertTrue("$name renews in ${head.trim()}", "AndroidSpeechPlaybackService.keepAwake()" in body)
        }
    }

    @Test fun everyWakeLockHasARenewalTest() {
        val makers = ProductionCode.files.filter { "newWakeLock(" in blankCommentsAndStrings(it.text) }
            .map { it.nameWithExtension }.sorted()
        assertEquals("list the new wake lock with its renewal test", renewedIn.keys.sorted(), makers)
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
        renewedIn.values.forEach { assertTrue("missing $it", File(root, it).isFile) }
    }
}
