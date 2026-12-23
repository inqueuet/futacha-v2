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

    /**
     * What the watch shows never carries titles the phone's lock hid, whichever way it came in: the one write of the
     * shown history goes through the lock's cutoff, which is kept on disk (WatchTitlesHiddenUpTo), and no part keeps a
     * cutoff of its own in memory. Each kept one in memory only, so a new process took the history back with its titles.
     */
    @Test fun whatIsShownGoesThroughTheLocksCutoffKeptOnDisk() {
        val code = blankCommentsAndStrings(store.text)
        assertTrue("the shown history goes through the cutoff", Regex("""\bsnapshotState\.value\s*=\s*allowedNow\(""").containsMatchIn(code))
        val wear = Konsist.scopeFromProduction(moduleName = "app-wear").files
        val ownCutoffs = wear.filter { Regex("""\bvar\s+titlesHiddenUpTo\b""").containsMatchIn(it.text) }.map { it.nameWithExtension }
        assertEquals("cutoffs kept apart from WatchTitlesHiddenUpTo", emptyList<String>(), ownCutoffs)
        val alerts = wear.single { it.nameWithExtension == "WatchAlertNotifier.kt" && it.path.replace('\\', '/').contains("/live/") }
        assertTrue("the watch's alerts ask the cutoff", alerts.text.contains("WatchTitlesHiddenUpTo.hidden("))
    }

    /**
     * The phone's place among its snapshots reaches the watch both ways, so the watch can tell a history made after the
     * lock was taken off with no clock: every snapshot is numbered with the process's place, the lock word is made only by
     * the part that picks its form by what the watch declared, and the watch declares the ordered form. (Without the
     * order, a phone clock that was ahead at the lock and set right later kept the titles hidden for as long.)
     */
    @Test fun thePhonesOrderReachesTheWatchWithTheLockAndEachSnapshot() {
        val sync = ProductionCode.files.single { it.nameWithExtension == "WatchSyncManager.kt" }.text
        val code = blankCommentsAndStrings(sync)
        assertTrue("snapshots carry the process's place", Regex("""\.withWatchSendOrder\(\s*sessionOrder\s*\)""").containsMatchIn(code))
        val sends = Regex("""sendMessage\([^)]*WATCH_TITLES_HIDDEN_PATH\s*,\s*(\w+)""").findAll(code).toList()
        assertEquals("one send of the lock word", 1, sends.size)
        assertTrue("the lock word's form is picked by what the watch declared", Regex("""\bval\s+${sends.single().groupValues[1]}\s*=\s*watchTitlesHiddenPayloadFor\(""").containsMatchIn(code))
        val declared = java.io.File(java.io.File("..").canonicalFile, "app-wear/src/main/res/values/wear.xml").readText()
        assertTrue("the watch declares the ordered lock word", "<item>futacha_watch_lock_order</item>" in declared)
    }
}
