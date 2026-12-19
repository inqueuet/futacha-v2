package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WorkManager is called only by `BackgroundWork.kt`, which answers what became of each registration and cancellation
 * (stored, refused, unknown). Before 2026-12-15 the callers dropped WorkManager's answer: a write that failed after the
 * call returned was taken as made.
 */
class BackgroundWorkArchitectureTest {
    private val use = Regex(
        """\bWorkManager\s*\.\s*getInstance\b|\bimport\s+androidx\.work\.WorkManager\b|""" +
            """\b(enqueueUniqueWork|enqueueUniquePeriodicWork|cancelUniqueWork|cancelAllWorkByTag|cancelWorkById|cancelAllWork|""" +
            """getWorkInfos\w*|getWorkInfoById\w*|pruneWork|beginUniqueWork|beginWith|updateWork)\s*\("""
    )

    private fun uses(text: String): List<Int> = blankCommentsAndStrings(text).let { code ->
        use.findAll(code).map { m -> code.substring(0, m.range.first).count { it == '\n' } + 1 }.toList()
    }

    @Test fun onlyThePartCallsWorkManager() {
        val found = ProductionCode.files.filter { it.nameWithExtension != "BackgroundWork.kt" }
            .flatMap { f -> uses(f.text).map { "${f.nameWithExtension}:$it" } }
        assertEquals("WorkManager called outside BackgroundWork.kt", emptyList<String>(), found)
        assertTrue("the part is found", ProductionCode.files.any { it.nameWithExtension == "BackgroundWork.kt" && uses(it.text).size >= 5 })
    }

    @Test fun theCheckFindsTheEarlierForms() {
        assertEquals(3, uses("import androidx.work.WorkManager\nval w = WorkManager.getInstance(c)\nw.cancelUniqueWork(\"a\")\n").size)
        assertEquals(1, uses("workManager.enqueueUniquePeriodicWork(NAME, KEEP, request)").size)
        assertEquals(0, uses("// WorkManager.getInstance(c) in a comment\nval s = \"cancelAllWorkByTag(\"").size)
    }
}
