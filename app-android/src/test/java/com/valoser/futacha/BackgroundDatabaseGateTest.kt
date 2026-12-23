package com.valoser.futacha

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 12-S1 (design part 2, 1-4): the background entry points wait for the compatibility database and finish quietly when
 * it stays closed. The decision is tested here; each entry point is checked from its source (a Hilt worker, the watch
 * listener and the AppFunction service cannot start in a plain unit test). CompatDatabases.awaitOpen's own waiting
 * (open, stopped, failed, still opening after the timeout) is tested in shared (CompatDatabaseOpenerTest).
 */
class BackgroundDatabaseGateTest {
    @Test fun anOpenDatabaseRunsTheWork() = runBlocking {
        var ran = false
        assertEquals("done", BackgroundDatabaseGate.runWhenOpen(isOpen = { true }, quiet = "quiet") { ran = true; "done" })
        assertTrue(ran)
    }

    @Test fun aClosedGateFinishesQuietlyWithoutRunningTheWork() = runBlocking {
        var ran = false
        assertEquals("quiet", BackgroundDatabaseGate.runWhenOpen(isOpen = { false }, quiet = "quiet") { ran = true; "done" })
        assertFalse(ran)
    }

    @Test fun aFailingWaitCountsAsClosedAndThrowsNothing() = runBlocking {
        var ran = false
        val result = BackgroundDatabaseGate.runWhenOpen(isOpen = { error("stopped") }, quiet = "quiet") { ran = true; "done" }
        assertEquals("quiet", result)
        assertFalse(ran)
    }

    @Test fun aCancelledWaitIsNotTakenForAClosedGate() = runBlocking {
        var ran = false
        val thrown = runCatching {
            BackgroundDatabaseGate.runWhenOpen(isOpen = { throw kotlinx.coroutines.CancellationException("stopped by WorkManager") }, quiet = "quiet") {
                ran = true; "done"
            }
        }.exceptionOrNull()
        assertTrue("the cancellation goes on: $thrown", thrown is kotlinx.coroutines.CancellationException)
        assertFalse(ran)
    }

    private fun source(name: String) = File("src/main/java/com/valoser/futacha/$name").readText()

    // Each worker's doWork starting with the gate: architecture/BackgroundDatabaseGateArchitectureTest (every
    // CoroutineWorker, on the syntax tree; it replaced the list of three file names here).

    @Test fun theWatchIsAnsweredWithoutServingWhileTheDatabaseIsClosed() {
        val listener = source("PhoneWatchDataLayerListenerService.kt")
        val helper = listener.substringAfter("private fun databaseOpenForWatch(deadline: WaitDeadline): Boolean").substringBefore("\n\n")
        assertTrue(
            "the watch's gate waits for the database",
            helper.contains("BackgroundDatabaseGate.isOpen(applicationContext, deadline.remainingMillis()"),
        )
        assertTrue(
            "within the watch's limit",
            listener.contains("private fun watchWaitDeadline() = WaitDeadline(BackgroundDatabaseGate.WATCH_WAIT_MILLIS)"),
        )
        val received = listener.substringAfter("override fun onMessageReceived(")
        val gate = received.indexOf("val databaseOpen = databaseOpenForWatch(deadline)")
        val manager = received.indexOf("val manager = if (databaseOpen) activeManagerOrNull(deadline) else null")
        assertTrue("the watch listener checks the gate", gate >= 0)
        assertTrue("no manager (and the dropped answer) while the database is closed", manager > gate)
    }

    /** DB-GATE-WATCH: the DataItem and capability entries started the sync without the gate. */
    @Test fun theWatchsOtherEntriesDoNotStartTheSyncWhileTheDatabaseIsClosed() {
        val listener = source("PhoneWatchDataLayerListenerService.kt")
        val data = listener.substringAfter("override fun onDataChanged(").substringBefore("manager.start()")
        assertTrue("onDataChanged checks the gate before starting", data.contains("if (!databaseOpenForWatch(deadline)) return"))
        val capability = listener.substringAfter("override fun onCapabilityChanged(").substringBefore("PhoneWatchCapabilityAction.Stop")
        assertTrue(
            "a reachable watch starts the sync only through the gate",
            capability.contains("databaseOpenForWatch(deadline)) activeManagerOrNull(deadline)?.start("),
        )
        // Gemini 12-07 Low: another mode never waits on the gate.
        assertTrue("the mode is checked before the gate", capability.contains("if (isFutachaMode() && databaseOpenForWatch(deadline))"))
        val app = source("FutachaApplication.kt")
        val collector = app.substringAfter("CompatDatabases.status(this@FutachaApplication)").substringBefore("watchSyncManager.stopAndAwait()")
        assertTrue("the application starts the sync only while the database is open", collector.contains("profile == ExperienceProfile.FUTACHA && databaseOpen"))
    }

    @Test fun appFunctionsAnswerUnavailableWhileTheDatabaseIsClosed() {
        val execute = source("FutachaAppFunctionService.kt").substringAfter("override fun onExecuteFunction(")
        val gate = execute.indexOf("BackgroundDatabaseGate.isOpen(applicationContext)")
        val queue = execute.indexOf("queueWhenShown(command")
        assertTrue("AppFunctions check the gate before queuing a command", gate in 0 until queue)
        assertTrue(execute.contains("status = APP_FUNCTION_DATABASE_UNAVAILABLE_STATUS"))
    }
}
