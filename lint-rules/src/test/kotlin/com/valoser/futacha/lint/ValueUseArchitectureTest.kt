package com.valoser.futacha.lint

import java.io.File
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * Whether a value is read is answered once, by [ValueUse] (DroppedOutcomeOfARequestDetector follows the same steps
 * with its one more). Three checks once wrote their own walk up the code, and each stopped at a lambda: a Result or a
 * commit dropped inside `withContext { }`, `withLock { }` or the last line of a lambda giving Unit was taken as read.
 * A check that walks up blocks itself fails here.
 */
class ValueUseArchitectureTest {
    private val sources = File("src/main/kotlin/com/valoser/futacha/lint")

    @Test fun onlyTheSharedPartWalksUpToFindWhetherAValueIsRead() {
        val own = walkers(sources.listFiles().orEmpty().filter { it.extension == "kt" }.associate { it.name to it.readText() })
        assertEquals(setOf("ValueUse.kt", "DroppedOutcomeOfARequestDetector.kt"), own)
    }

    @Test fun theRuleFindsTheEarlierChecks() {
        val earlier = mapOf(
            "Failure.kt" to "if (parent.statements.lastOrNull() != element) return true",
            "Commit.kt" to "if (parent.expressions.lastOrNull() != element) return true",
        )
        assertEquals(earlier.keys, walkers(earlier))
        assertTrue(walkers(mapOf("Fine.kt" to "if (!ValueUse.dropped(outer)) return")).isEmpty())
    }

    private fun walkers(files: Map<String, String>): Set<String> =
        files.filterValues { WALK.containsMatchIn(it) }.keys

    private companion object {
        /** A walk up the code asking whether an expression is the last of its block. */
        val WALK = Regex("""\.(statements|expressions)\.lastOrNull\(\)\s*!=""")
    }
}
