package com.valoser.futacha.compat

import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.mode.ModeSwitchJournal
import com.valoser.futacha.shared.mode.ModeSwitchPhase
import com.valoser.futacha.shared.mode.ModeSwitchRollback
import com.valoser.futacha.shared.mode.rollBackFailedModeSwitch
import com.valoser.futacha.shared.testing.SplitPreferences
import com.valoser.futacha.shared.testing.SplitPreferences.Outcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A mode switch whose writes fail the way Android's do (the memory takes the new values, the disk keeps the earlier
 * ones; or the write lands and its answer is lost), at every write of the switch, then rolled back as the coordinator
 * does, with every write of the rollback failing so too. What the person is told must be what a new process finds:
 *
 * - "rolled back" ([ModeSwitchRollback.RolledBack]) only when a new process opens the origin, with no journal left and a
 *   generation past every one the switch began;
 * - otherwise ([ModeSwitchRollback.Pending], "restart the app", which promises no mode) the next start finds one of
 *   the two modes, or a journal towards one of them that it completes.
 *
 * The earlier rollback read the journal back after the switch's last write failed, saw it gone in memory, did nothing,
 * and the person was told they stayed while the disk held the new mode.
 */
class ModeSwitchMemoryOnlySweepTest {
    private val origin = ExperienceProfile.FUTACHA
    private val target = ExperienceProfile.TOSHIAKI_COMPAT

    /** The switch as the coordinator writes it (without the alias and screen steps between), stopping at the first failure. */
    private suspend fun AndroidExperienceProfileStore.switchFully(): Long? {
        var begun: Long? = null
        runCatching {
            var journal = beginSwitch(origin, target)
            begun = journal.generation
            journal = advanceSwitch(journal, ModeSwitchPhase.OLD_PROFILE_QUIESCED)
            journal = persistRequestedProfile(journal)
            journal = advanceSwitch(journal, ModeSwitchPhase.LAUNCHER_ALIAS_UPDATED)
            completeSwitch(journal.copy(phase = ModeSwitchPhase.ROOT_REBUILT))
        }.onFailure { return begun ?: -1L }
        return null
    }

    @Test fun whatThePersonIsToldIsWhatANewProcessFinds() = runBlocking {
        val clean = SplitPreferences()
        assertNull(AndroidExperienceProfileStore(clean).switchFully())
        val switchWrites = clean.made.getValue(Outcome.WRITE)
        val made = mutableMapOf<Outcome, Int>()
        val told = mutableMapOf<String, Int>()
        for (k in 0 until switchWrites) for (outcome in listOf(Outcome.FAIL, Outcome.LOST)) for (j in -1 until 3) {
            // j: which write of the rollback fails the same way (-1: none).
            val where = "$outcome at switch write $k, rollback write ${if (j < 0) "none" else "$j"} failing"
            var n = 0
            var rollbackStart = Int.MAX_VALUE
            val prefs = SplitPreferences { index ->
                n = index
                when (index) {
                    k -> outcome
                    rollbackStart + j -> Outcome.FAIL
                    else -> Outcome.WRITE
                }
            }
            val store = AndroidExperienceProfileStore(prefs)
            val begun = store.switchFully()
            assertNotNull("$where: the switch failed", begun)
            rollbackStart = n + 1
            val outcomeOfRollback = rollBackFailedModeSwitch(store.asRollbackStore(), origin, target, begun?.takeIf { it >= 0 }) {}
            prefs.made.forEach { (o, c) -> made.merge(o, c, Int::plus) }
            told.merge(outcomeOfRollback::class.simpleName.orEmpty(), 1, Int::plus)

            prefs.restart()
            val next = AndroidExperienceProfileStore(prefs)
            when (outcomeOfRollback) {
                is ModeSwitchRollback.RolledBack -> {
                    assertEquals("$where: told it stayed, so a new process opens the origin", origin, next.readActiveProfile())
                    assertNull("$where: told it stayed, so no journal is left", next.readJournal())
                    assertEquals("$where: the generation said", outcomeOfRollback.generation, next.readGeneration())
                    assertTrue("$where: past the switch's", begun == null || begun < 0 || outcomeOfRollback.generation > begun)
                }
                is ModeSwitchRollback.Pending -> {
                    // "Restart the app" promises no mode: the next start finds either mode with no journal, or a journal
                    // towards one of them, which it completes before showing anything.
                    val journal: ModeSwitchJournal? = next.readJournal()
                    assertTrue("$where: a journal towards one of the two modes: $journal", journal == null || journal.to in setOf(origin, target))
                    assertTrue("$where: one of the two modes: ${next.readActiveProfile()}", next.readActiveProfile() in setOf(origin, target))
                }
            }
        }
        assertTrue("FAIL made: $made", (made[Outcome.FAIL] ?: 0) > 0)
        assertTrue("LOST made: $made", (made[Outcome.LOST] ?: 0) > 0)
        assertTrue("both answers told: $told", told.keys.containsAll(listOf("RolledBack", "Pending")))
    }
}

