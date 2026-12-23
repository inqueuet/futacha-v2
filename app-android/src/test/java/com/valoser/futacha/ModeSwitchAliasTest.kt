package com.valoser.futacha

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// Gemini 12-07 H-09: a mode switch made with an icon change held (or from the old としあき(仮) alias) changed the
// launcher aliases, closed the task and relaunched from the application, which API 35+ blocks from the background.
class ModeSwitchAliasTest {
    private val activity = File("src/main/java/com/valoser/futacha/MainActivity.kt").readText()
    private val coordinator = File("src/main/java/com/valoser/futacha/compat/AndroidModeSwitchCoordinator.kt").readText()

    @Test fun theSwitchFromMainActivityLeavesTheAliasesToTheHeldIconChange() {
        val call = activity.indexOf("application.modeSwitchCoordinator.switchTo(")
        val leaves = activity.indexOf("reconcileAliases = false,", call)
        val quiesce = activity.indexOf("quiesceOldProfile = {", call)
        assertTrue(call > 0 && leaves in call until quiesce)
        assertTrue(coordinator.contains("if (reconcileAliases) {\n                    withContext(Dispatchers.IO) {\n                        aliasReconciler.reconcile("))
    }

    @Test fun onlyAStartedActivityStartsTheNewRootItself() {
        val started = activity.indexOf("val started = alive && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)")
        val front = activity.indexOf("relaunchFromFront = { link -> application.relaunchProfileRootFrom(this@MainActivity, link) }", started)
        val fromFront = activity.indexOf("newRoot.show(fromFront = true, thread)", front)
        assertTrue(started > 0 && front > started && fromFront > front)
        // The first start from the front is made only when started and no launcher alias changed (or might have).
        assertTrue(activity.substring(front, fromFront).contains("started && aliasesAfter != null && aliasesAfter == aliasesBefore ->"))
    }

    // Gemini 12-07 r2 R2-M08: a switch finished after the user left started the new root from the background, and the
    // rollback and recovery of a switch that left the aliases changed them anyway.
    @Test fun aSwitchFinishedInTheBackgroundWaitsForTheUserAndItsRollbackLeavesTheAliases() {
        val success = activity.substring(activity.indexOf("val aliasesAfter = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { withContext(Dispatchers.IO) { aliasManager.enabledAliases() } }")
            .also { assertTrue("the alias read after a switch was found", it >= 0) })
            .substringBefore("}.onFailure")
        val background = success.substringAfter("alive -> lifecycle.addObserver(").substringBefore("else -> Unit")
        assertTrue(background.contains("override fun onStart(") && background.contains("newRoot.show(fromFront = true, thread)"))
        assertTrue(
            "never from the application while hidden",
            !background.contains("scheduleProfileRootRelaunch") && !background.contains("fromFront = false")
        )
        assertTrue(coordinator.contains("if (reconcileAliases) aliasReconciler.reconcile(origin,"))
        assertTrue(coordinator.contains("recoverIncompleteSwitchLocked(reconcileAliases)"))
        assertTrue(coordinator.contains("rollBackFailedSwitchLocked(current, target, begun, failure, reconcileAliases)"))
    }
}
