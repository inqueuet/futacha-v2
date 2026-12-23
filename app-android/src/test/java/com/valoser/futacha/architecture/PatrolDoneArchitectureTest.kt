package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Checked" and "covered" are said only by what was really done. The stored times of the patrol's checks are written in
 * one place, from how each check ended; and a run other runs are appended behind never ends as failed (they would fail
 * with it).
 */
class PatrolDoneArchitectureTest {
    private val files = ProductionCode.files

    @Test fun theCheckTimesAreWrittenOnlyFromHowTheChecksEnded() {
        val write = Regex("""(?:savePreference\(\s*|put\(\s*|\(\s*)CLASSIC_BACKGROUND_(?:UPDATE|EXISTENCE|WATCH)_TIME_PREFERENCE\s*(?:,|to\b)""")
        val writers = files.filter { write.containsMatchIn(it.text) }.map { it.nameWithExtension }.toSet()
        assertEquals("a check time is written outside recordPatrolEnds", setOf("PatrolChecks.kt"), writers)
    }

    @Test fun aRunOthersAreAppendedBehindNeverEndsAsFailed() {
        val appended = files.filter { file ->
            file.text.let { "APPEND_OR_REPLACE" in it.withoutComments() && "CoroutineWorker(" in it }
        }
        assertTrue("no appended worker found: the check looks at nothing", appended.any { it.nameWithExtension == "ArchiveReportWorker.kt" })
        val failing = appended.filter { Regex("""(?<![\w.])Result\.failure\(\)""").containsMatchIn(it.text.withoutComments()) }
        assertEquals("a failed run takes the runs appended behind it with it", emptyList<String>(), failing.map { it.nameWithExtension })
    }

    private fun String.withoutComments() = lineSequence().filterNot { it.trim().startsWith("*") || it.trim().startsWith("//") || it.trim().startsWith("/*") }.joinToString("\n")
}
