package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A production thread sleeps for a time it was given only through `sleepUnlessStopped`, which looks whether to stop
 * while it waits. A plain `Thread.sleep` does not notice an OkHttp cancel (the cancel does not interrupt the thread), and
 * the Futaba retry pause held a cancelled call's thread for up to 61 s.
 */
class ThreadSleepArchitectureTest {
    @Test fun aThreadSleepsOnlyWhereItLooksWhetherToStop() {
        val found = ProductionCode.files.flatMap { file ->
            SLEEP.findAll(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}: ${it.value.trim()}" }.toList()
        }.toSet()
        assertEquals("sleeps that do not look whether to stop", KEPT, found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            try {
                Thread.sleep(millis)
            } catch (e: InterruptedException) {
        """.trimIndent()
        assertEquals(true, SLEEP.containsMatchIn(blankCommentsAndStrings(earlier)))
        assertEquals(true, SLEEP.containsMatchIn("SystemClock.sleep(500)"))
        assertEquals(true, SLEEP.containsMatchIn("TimeUnit.SECONDS.sleep(1)"))
    }

    private companion object {
        val SLEEP = Regex("""(?:\bThread|\bSystemClock|\bTimeUnit\.\w+)\s*\.\s*sleep\s*\([^)\n]*\)""")

        val KEPT = setOf(
            // The one place: it looks at its stop condition between short sleeps.
            "SleepUnlessStopped.kt: Thread.sleep(minOf((leftNanos + 999_999L)",
            // A fixed 25 ms between reads that gave nothing (at most 200 in a row): shorter than a stop check, and an
            // interrupt still ends it.
            "FileSystem.kt: Thread.sleep(EMPTY_READ_WAIT_MILLIS)",
            // A delay tests set (0 in the app), so a test can hold the identity read.
            "CompatDatabases.kt: Thread.sleep(identityDelayMillisForTest)",
            // Debug-only services for the kill tests: each sleeps on purpose until the test kills its process.
            "CompatibilitySnapshotCrashTestService.kt: Thread.sleep(KILL_DELAY_MILLIS)",
            "MigrationKillPointProvider.kt: Thread.sleep(10_000)",
            "MigrationKillTestService.kt: Thread.sleep(10_000)",
            "ProfileSwitchCrashTestService.kt: Thread.sleep(KILL_DELAY_MILLIS)",
        )
    }
}
