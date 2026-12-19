package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the watch shows (WatchSnapshotStore's `snapshotState` and `newReplyBaselines`) is written only by its publish
 * functions, which run inside the store's queue from a save's commit. A write anywhere else could publish a result an
 * older piece of work decided, or one whose save did not land (the store published before only after its own commit, but
 * nothing kept a new write from doing otherwise).
 */
class WatchSnapshotPublishArchitectureTest {
    private val store by lazy {
        Konsist.scopeFromProduction(moduleName = "app-wear").files.single { it.nameWithExtension == "WatchSnapshotStore.kt" }
    }

    /** Which named functions may write which field. */
    private val writers = mapOf(
        Regex("""\bsnapshotState\.value\s*=(?!=)""") to setOf("publish"),
        Regex("""\bnewReplyBaselines\s*=(?!=)""") to setOf("rememberBaselines"),
    )

    private val function = Regex("""\bfun\s+(?:[A-Za-z_.<>]+\.)?([A-Za-z_][A-Za-z0-9_]*)\s*\(""")

    @Test fun whatTheWatchShowsIsWrittenOnlyByItsPublishFunctions() {
        val code = blankCommentsAndStrings(store.text)
        val found = writers.flatMap { (write, allowed) -> writesOutside(code, write, allowed) }
        assertEquals("written outside the publish functions", emptyList<String>(), found)
        assertTrue("the publish function writes the snapshot", writers.keys.first().containsMatchIn(code))
    }

    @Test fun theRuleFindsAWriteOutside() {
        val earlier = """
            object Store {
                fun publish(s: S) { snapshotState.value = s }
                private fun rememberBaselines(b: B) { newReplyBaselines = b }
                suspend fun loadPersisted() { snapshotState.value = loaded }
                private suspend fun loadBaselines() = read().also { newReplyBaselines = it }
                fun same() = snapshotState.value == null
            }
        """.trimIndent()
        val found = writers.flatMap { (write, allowed) -> writesOutside(earlier, write, allowed) }
        assertEquals(listOf("loadPersisted", "loadBaselines"), found.map { it.substringBefore(":") })
    }

    /** The function each write is in (the last `fun` before it); those not in [allowed], as "name:line". */
    private fun writesOutside(code: String, write: Regex, allowed: Set<String>): List<String> =
        write.findAll(code).mapNotNull { match ->
            val owner = function.findAll(code.substring(0, match.range.first)).lastOrNull()?.groupValues?.get(1)
            if (owner in allowed) null else "$owner:${code.substring(0, match.range.first).count { it == '\n' } + 1}"
        }.toList()
}
