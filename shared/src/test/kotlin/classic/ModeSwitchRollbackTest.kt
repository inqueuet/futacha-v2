package com.valoser.futacha.shared.classic

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.mode.ModeSwitchJournal
import com.valoser.futacha.shared.mode.ModeSwitchPhase
import com.valoser.futacha.shared.mode.ModeSwitchRollback
import com.valoser.futacha.shared.mode.ModeSwitchRollbackStore
import com.valoser.futacha.shared.mode.rollBackFailedModeSwitch

class ModeSwitchRollbackTest {
    private class FakeStore(
        var active: ExperienceProfile,
        var generation: Long,
        var journal: ModeSwitchJournal?
    ) : ModeSwitchRollbackStore {
        var failPersist = false
        override suspend fun readJournal() = journal
        override suspend fun readGeneration() = generation
        override suspend fun writeJournal(journal: ModeSwitchJournal) {
            this.journal = journal
        }
        override suspend fun persistProfile(journal: ModeSwitchJournal) {
            if (failPersist) error("disk full")
            active = journal.to
            generation = journal.generation
            this.journal = journal.copy(phase = ModeSwitchPhase.PROFILE_PERSISTED)
        }
        override suspend fun clearJournal(journal: ModeSwitchJournal) {
            this.journal = null
        }

        /** What commit gates check: no journal and the expected profile/generation. */
        fun commitAllowed(profile: ExperienceProfile, generation: Long) =
            journal == null && active == profile && this.generation == generation
    }

    private fun failedJournal(phase: ModeSwitchPhase) = ModeSwitchJournal(
        from = ExperienceProfile.FUTACHA,
        to = ExperienceProfile.TOSHIAKI_COMPAT,
        phase = phase,
        generation = 6L
    )

    @Test
    fun failureBeforeProfilePersistenceReturnsToOriginWithNewGeneration() = runBlocking {
        val store = FakeStore(ExperienceProfile.FUTACHA, 5L, failedJournal(ModeSwitchPhase.OLD_PROFILE_QUIESCED))
        val reconciled = mutableListOf<String>()
        // Before the fix the journal stayed and this gate refused every commit.
        assertEquals(false, store.commitAllowed(ExperienceProfile.FUTACHA, 5L))

        val outcome = rollBackFailedModeSwitch(store, ExperienceProfile.FUTACHA, ExperienceProfile.TOSHIAKI_COMPAT, 6L) { reconciled += "origin" }

        assertEquals(ModeSwitchRollback.RolledBack(7L), outcome)
        assertNull(store.journal)
        assertEquals(ExperienceProfile.FUTACHA, store.active)
        assertEquals(true, store.commitAllowed(ExperienceProfile.FUTACHA, 7L))
        // Work captured for the abandoned switch or the quiesced old run stays invalid.
        assertEquals(false, store.commitAllowed(ExperienceProfile.FUTACHA, 5L))
        assertEquals(false, store.commitAllowed(ExperienceProfile.TOSHIAKI_COMPAT, 6L))
        assertEquals(listOf("origin"), reconciled)
    }

    @Test
    fun failureAfterProfilePersistenceRestoresTheOriginProfile() = runBlocking {
        val store = FakeStore(ExperienceProfile.TOSHIAKI_COMPAT, 6L, failedJournal(ModeSwitchPhase.PROFILE_PERSISTED))

        val outcome = rollBackFailedModeSwitch(store, ExperienceProfile.FUTACHA, ExperienceProfile.TOSHIAKI_COMPAT, 6L) {}

        assertEquals(ModeSwitchRollback.RolledBack(7L), outcome)
        assertEquals(ExperienceProfile.FUTACHA, store.active)
        assertEquals(true, store.commitAllowed(ExperienceProfile.FUTACHA, 7L))
    }

    @Test
    fun iconReconcileFailureStillClearsTheJournal() = runBlocking {
        val store = FakeStore(ExperienceProfile.TOSHIAKI_COMPAT, 6L, failedJournal(ModeSwitchPhase.PROFILE_PERSISTED))

        assertEquals(ModeSwitchRollback.RolledBack(7L), rollBackFailedModeSwitch(store, ExperienceProfile.FUTACHA, ExperienceProfile.TOSHIAKI_COMPAT, 6L) { error("package manager") })

        assertNull(store.journal)
        assertEquals(true, store.commitAllowed(ExperienceProfile.FUTACHA, 7L))
    }

    @Test
    fun interruptedRollbackLeavesAJournalTowardsTheOrigin() = runBlocking {
        val store = FakeStore(ExperienceProfile.TOSHIAKI_COMPAT, 6L, failedJournal(ModeSwitchPhase.PROFILE_PERSISTED))
        store.failPersist = true

        val outcome = rollBackFailedModeSwitch(store, ExperienceProfile.FUTACHA, ExperienceProfile.TOSHIAKI_COMPAT, 6L) {}
        assertIs<ModeSwitchRollback.Pending>(outcome)
        assertEquals("disk full", outcome.cause.message)

        // Next-launch recovery completes towards journal.to: the profile the user stayed in.
        assertEquals(ExperienceProfile.FUTACHA, store.journal?.to)
        assertEquals(7L, store.journal?.generation)
    }

    /**
     * The switch's last write (removing the journal) failed the way Android's do: the memory shows the journal gone and
     * the profile switched, the disk still holds the journal. The rollback read "no journal", did nothing and answered
     * as if nothing needed undoing; the person was told they stayed in the origin. It writes the origin back whatever it
     * reads, and says rolled back only then.
     */
    @Test
    fun aJournalSeenGoneIsRolledBackStill() = runBlocking {
        val store = FakeStore(ExperienceProfile.TOSHIAKI_COMPAT, 6L, journal = null)
        var reconciled = false

        val outcome = rollBackFailedModeSwitch(store, ExperienceProfile.FUTACHA, ExperienceProfile.TOSHIAKI_COMPAT, 6L) { reconciled = true }

        assertEquals(ModeSwitchRollback.RolledBack(7L), outcome)
        assertEquals(ExperienceProfile.FUTACHA, store.active)
        assertEquals(true, store.commitAllowed(ExperienceProfile.FUTACHA, 7L))
        assertEquals(true, reconciled)
    }

    /** A failure before the switch began its journal: the origin is written back with a generation past what is read. */
    @Test
    fun aSwitchThatNeverBeganIsRolledBackPastTheGenerationRead() = runBlocking {
        val store = FakeStore(ExperienceProfile.FUTACHA, 5L, journal = null)

        val outcome = rollBackFailedModeSwitch(store, ExperienceProfile.FUTACHA, ExperienceProfile.TOSHIAKI_COMPAT, null) {}

        assertEquals(ModeSwitchRollback.RolledBack(6L), outcome)
        assertNull(store.journal)
    }
}
