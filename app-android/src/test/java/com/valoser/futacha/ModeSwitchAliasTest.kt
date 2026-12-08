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
        val relaunch = activity.indexOf("application.relaunchProfileRootFrom(this@MainActivity")
        val started = activity.lastIndexOf("val started = alive && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)", relaunch)
        assertTrue(started > 0 && activity.substring(started, relaunch).contains("started && aliasesAfter == aliasesBefore ->"))
    }

    // Gemini 12-07 r2 R2-M08: a switch finished after the user left started the new root from the background, and the
    // rollback and recovery of a switch that left the aliases changed them anyway.
    @Test fun aSwitchFinishedInTheBackgroundWaitsForTheUserAndItsRollbackLeavesTheAliases() {
        val success = activity.substring(activity.indexOf("val aliasesAfter = withContext(Dispatchers.IO) { aliasManager.enabledAliases() }"))
            .substringBefore("}.onFailure")
        val background = success.substringAfter("alive -> lifecycle.addObserver(")
        assertTrue(background.substringBefore("else -> Unit").contains("override fun onStart("))
        assertTrue("never from the application while hidden", !background.substringBefore("else -> Unit").contains("scheduleProfileRootRelaunch"))
        assertTrue(coordinator.contains("if (reconcileAliases) aliasReconciler.reconcile(origin,"))
        assertTrue(coordinator.contains("recoverIncompleteSwitchLocked(reconcileAliases)"))
        assertTrue(coordinator.contains("rollBackFailedSwitchLocked(current, failure, reconcileAliases)"))
    }
}
