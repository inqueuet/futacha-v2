package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A command from another app is refused while the app is locked or AI commands are off, judged against how the lock
 * looked when it arrived and checked again in the same step that queues it (queueExternalAiCommand). Before, the check
 * ran once, after waits (the database opening, the activity starting) in which the lock could change: a command that
 * came while locked was accepted after an unlock, and a lock set during the wait did not stop it.
 *
 * Every production place that puts a command into the bridge is listed with why it may. The App Functions service takes
 * the arrival before any wait and hands the bridge only to queueExternalAiCommand.
 */
class AppFunctionAdmissionArchitectureTest {
    private val enqueue = Regex("""\bFutachaAiCommandBridge(\.enqueue\(|::enqueue\b)""")

    /** File → why it may queue a command. */
    private val queuers = mapOf(
        "FutachaAppFunctionService.kt" to "another app's command, only through queueExternalAiCommand",
        "WatchSyncManager.kt" to "the person's own paired watch; the command waits for the unlock with the lock screen shown",
    )

    private fun code(text: String) = text.lines().joinToString("\n") { it.substringBefore("//") }

    private val service by lazy { code(ProductionCode.files.single { it.nameWithExtension == "FutachaAppFunctionService.kt" }.text) }

    @Test fun everyPlaceThatQueuesACommandIsListed() {
        val found = ProductionCode.files.filter { enqueue.containsMatchIn(it.text) }.map { it.nameWithExtension }.toSet()
        assertEquals(queuers.keys, found)
    }

    @Test fun theServiceQueuesOnlyThroughTheCheckedStep() {
        assertTrue("the bridge is handed only to queueExternalAiCommand", queuesOnlyThroughTheStep(service))
        assertTrue("the arrival is taken before any wait", arrivalTakenFirst(service))
        assertTrue("the refusal is asked before the activity is opened", refusedBeforeOpening(service))
    }

    @Test fun theRulesFindTheEarlierCode() {
        assertTrue(!queuesOnlyThroughTheStep("if (FutachaAiCommandBridge.enqueue(command)) return true"))
        assertTrue(queuesOnlyThroughTheStep("queueExternalAiCommand(\n command,\n enqueue = FutachaAiCommandBridge::enqueue,\n)"))
        assertTrue(!arrivalTakenFirst("if (BackgroundDatabaseGate.isOpen(c)) x()\nval a = ExternalAiArrival.now()"))
        assertTrue(arrivalTakenFirst("execute(r, ExternalAiArrival.now())\nif (BackgroundDatabaseGate.isOpen(c)) x()"))
        assertTrue(!refusedBeforeOpening("queueWhenShown(command)\nval r = externalAiCommandRefusal(store, command, arrival)"))
    }

    private fun queuesOnlyThroughTheStep(text: String): Boolean {
        val uses = enqueue.findAll(text).toList()
        return uses.isNotEmpty() && uses.all { use ->
            val step = text.lastIndexOf("queueExternalAiCommand(", use.range.first)
            step >= 0 && !text.substring(step, use.range.first).contains("\n)") && text.substring(use.range.first).startsWith("FutachaAiCommandBridge::")
        }
    }

    private fun arrivalTakenFirst(text: String): Boolean {
        val arrival = text.indexOf("ExternalAiArrival.now()")
        val firstWait = text.indexOf("BackgroundDatabaseGate")
        return arrival >= 0 && Regex("""ExternalAiArrival\.now\(\)""").findAll(text).count() == 1 && (firstWait < 0 || arrival < firstWait)
    }

    private fun refusedBeforeOpening(text: String): Boolean {
        val refusal = text.indexOf("externalAiCommandRefusal(")
        val queued = text.indexOf("queueWhenShown(")
        return refusal >= 0 && queued > refusal
    }
}
