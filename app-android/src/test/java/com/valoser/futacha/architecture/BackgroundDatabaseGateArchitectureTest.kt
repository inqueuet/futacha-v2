package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.ext.list.withParentNamed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 13 (owner 2026-12-07): the database gate's rules on the source syntax tree (Konsist), for every class of the
 * kind, not a list of file names or a text search from one function's name (a string search from
 * `onMessageReceived(` once missed `onDataChanged` and `onCapabilityChanged` in the same class).
 */
class BackgroundDatabaseGateArchitectureTest {
    private val main = Konsist.scopeFromProduction(moduleName = "app-android")

    // What a worker returns when the gate is closed: Result.success(), except the archive report worker, whose next run
    // is scheduled only by a run that reached the database; it retries within its limit (external review 12-07).
    private val closedGateResult = mapOf("ArchiveReportWorker" to "archiveReportRetryOrGiveUp(runAttemptCount)")

    @Test fun everyWorkerWaitsForTheDatabaseFirstAndSucceedsQuietly() {
        val workers = main.classes().withParentNamed("CoroutineWorker")
        // HistoryRefreshWorker, ArchiveReportWorker and StorageMaintenanceWorker today; a new one is checked too.
        assertTrue("the scope finds the app's workers: ${workers.map { it.name }}", workers.size >= 3)
        workers.forEach { worker ->
            val doWork = worker.functions().single { it.name == "doWork" }
            val body = doWork.text.substringAfter("doWork(): Result").trimStart()
            val quiet = closedGateResult[worker.name] ?: "Result.success()"
            assertTrue(
                "${worker.name}: doWork must start with the database gate and finish with $quiet when it is closed",
                body.startsWith("= BackgroundDatabaseGate.runWhenOpen(applicationContext, quiet = $quiet)"),
            )
        }
    }

    @Test fun everyEntryOfTheWatchListenerChecksTheGate() {
        val listeners = main.classes().withParentNamed("WearableListenerService")
        assertEquals("one watch listener on the phone", 1, listeners.size)
        val entries = listeners.single().functions().filter { it.hasOverrideModifier && it.name.startsWith("on") }
        assertTrue("the listener overrides its entries", entries.size >= 3)
        entries.forEach { entry ->
            assertTrue(
                "${entry.name}: every entry of the watch listener checks the database gate before serving",
                "databaseOpenForWatch()" in entry.text || "BackgroundDatabaseGate." in entry.text,
            )
        }
    }
}
