package com.valoser.futacha.compat

import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.testing.SplitPreferences
import com.valoser.futacha.shared.testing.SplitPreferences.Outcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The coordinator itself, its last write failing in memory only: the screen's dialog reads "rolled back" from the
 * failure having no suppressed cause ([com.valoser.futacha.shared.mode.modeSwitchFailureMessage]). It says so only when
 * a new process opens the origin; a rollback left pending is recorded, and the dialog says to restart.
 */
class ModeSwitchCoordinatorMemoryOnlyTest {
    private fun switchWith(prefs: SplitPreferences): Result<Long> = runBlocking {
        AndroidModeSwitchCoordinator(AndroidExperienceProfileStore(prefs), { _, _ -> })
            .switchTo(ExperienceProfile.TOSHIAKI_COMPAT, com.valoser.futacha.shared.model.AppIconVariant.Current, reconcileAliases = false)
    }

    @Test fun theDialogSaysRolledBackOnlyWhenANewProcessOpensTheOrigin() {
        val clean = SplitPreferences()
        assertTrue(switchWith(clean).isSuccess)
        val writes = clean.made.getValue(Outcome.WRITE)
        for (rollbackFails in listOf(false, true)) {
            // The last write of the switch (its journal removed) fails in memory only; the rollback's first write too, or not.
            val prefs = SplitPreferences { index ->
                when {
                    index == writes - 1 -> Outcome.FAIL
                    rollbackFails && index == writes -> Outcome.FAIL
                    else -> Outcome.WRITE
                }
            }
            val error = switchWith(prefs).exceptionOrNull()
            assertNotNull("rollback ${if (rollbackFails) "failing" else "working"}: the switch failed", error)
            val saysRolledBack = error!!.suppressed.isEmpty()
            prefs.restart()
            val next = AndroidExperienceProfileStore(prefs)
            if (saysRolledBack) {
                assertEquals("told it stayed: a new process opens the origin", ExperienceProfile.FUTACHA, next.readActiveProfile())
                assertNull("told it stayed: no journal", next.readJournal())
            }
            assertEquals("rollback ${if (rollbackFails) "failing" else "working"}: says rolled back", !rollbackFails, saysRolledBack)
        }
    }
}
