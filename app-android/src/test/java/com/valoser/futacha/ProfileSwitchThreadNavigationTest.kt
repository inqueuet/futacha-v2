package com.valoser.futacha

import com.valoser.futacha.compat.PendingThreadNavigation
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.mode.ModeSwitchRecoveryException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ProfileSwitchThreadNavigationTest {
    /** Same single slot as AndroidExperienceProfileStore's pending thread navigation, numbered as it numbers asks. */
    private class FakeSlot {
        var kept: PendingThreadNavigation? = null
        var sequence = 0L

        /** The save keeps the ask in memory and then fails (as a SharedPreferences commit that could not write). */
        var saveFailsAfterKeeping = false

        fun read(target: ExperienceProfile): String? = kept?.takeIf { it.target == target }?.url

        /** One per switch, as MainActivity makes one per switch. */
        fun navigation() = ProfileSwitchThreadNavigation(
            ask = { url, target -> PendingThreadNavigation(++sequence, url, target) },
            save = { request ->
                kept = request
                if (saveFailsAfterKeeping) throw IOException("commit failed")
            },
            clear = { request -> if (request == null || kept == request) kept = null },
        )
    }

    private val link = "https://may.2chan.net/b/res/100.htm"

    @Test
    fun failedSwitchDoesNotLeaveItsLinkForALaterSwitch() = kotlinx.coroutines.runBlocking {
        val slot = FakeSlot()
        val failed = slot.navigation()
        failed.beforeSwitch(link, ExperienceProfile.TOSHIAKI_COMPAT)
        assertEquals(link, slot.read(ExperienceProfile.TOSHIAKI_COMPAT))

        failed.afterFailedSwitch()

        // A later switch without a link must not open (and preapprove) the old one.
        slot.navigation().beforeSwitch(null, ExperienceProfile.TOSHIAKI_COMPAT)
        assertNull(slot.read(ExperienceProfile.TOSHIAKI_COMPAT))
    }

    @Test
    fun switchWithoutLinkRemovesALinkLeftByAnEarlierFailure() = kotlinx.coroutines.runBlocking {
        // Left behind by a failed switch before this fix (or a lost cleanup), kept before asks were numbered.
        val slot = FakeSlot().apply { kept = PendingThreadNavigation(0L, link, ExperienceProfile.TOSHIAKI_COMPAT) }
        slot.navigation().beforeSwitch(null, ExperienceProfile.TOSHIAKI_COMPAT)
        assertNull(slot.read(ExperienceProfile.TOSHIAKI_COMPAT))
    }

    @Test
    fun switchWithLinkStoresItForTheTarget() = kotlinx.coroutines.runBlocking {
        val slot = FakeSlot()
        slot.navigation().beforeSwitch(link, ExperienceProfile.FUTACHA)
        assertEquals(link, slot.read(ExperienceProfile.FUTACHA))
        assertNull(slot.read(ExperienceProfile.TOSHIAKI_COMPAT))
    }

    @Test
    fun failureCleanupKeepsANewerLink() = kotlinx.coroutines.runBlocking {
        val slot = FakeSlot()
        val older = slot.navigation()
        older.beforeSwitch(link, ExperienceProfile.TOSHIAKI_COMPAT)
        val newer = "https://may.2chan.net/b/res/200.htm"
        slot.navigation().beforeSwitch(newer, ExperienceProfile.TOSHIAKI_COMPAT)

        older.afterFailedSwitch()
        assertEquals(newer, slot.read(ExperienceProfile.TOSHIAKI_COMPAT))

        // Nothing was stored for a switch without a link, so nothing is removed.
        val noLink = slot.navigation()
        noLink.afterFailedSwitch()
        assertEquals(newer, slot.read(ExperienceProfile.TOSHIAKI_COMPAT))
    }

    /** The same thread asked again (or for the other mode): the earlier switch's clean-up leaves the later ask. */
    @Test
    fun failureCleanupKeepsALaterAskOfTheSameThread() = kotlinx.coroutines.runBlocking {
        for (laterTarget in listOf(ExperienceProfile.TOSHIAKI_COMPAT, ExperienceProfile.FUTACHA)) {
            val slot = FakeSlot()
            val older = slot.navigation()
            older.beforeSwitch(link, ExperienceProfile.TOSHIAKI_COMPAT)
            slot.navigation().beforeSwitch(link, laterTarget)

            older.afterFailedSwitch(IllegalStateException("alias"))
            assertEquals("$laterTarget", link, slot.read(laterTarget))
        }
    }

    /** A save that failed part way (kept in memory, not on disk) is still taken back by its number. */
    @Test
    fun aSaveThatFailedPartWayIsTakenBack() = kotlinx.coroutines.runBlocking {
        val slot = FakeSlot().apply { saveFailsAfterKeeping = true }
        val switch = slot.navigation()
        val thrown = runCatching { switch.beforeSwitch(link, ExperienceProfile.TOSHIAKI_COMPAT) }.exceptionOrNull()
        assertTrue(thrown is IOException)
        switch.afterFailedSwitch(thrown)
        assertNull(slot.read(ExperienceProfile.TOSHIAKI_COMPAT))
    }

    @Test
    fun linkIsKeptWhenTheRollbackFailedBecauseTheNextLaunchCompletesTheSwitch() = kotlinx.coroutines.runBlocking {
        val slot = FakeSlot()
        val switch = slot.navigation()
        switch.beforeSwitch(link, ExperienceProfile.TOSHIAKI_COMPAT)
        val failure = IllegalStateException("alias").apply { addSuppressed(IllegalStateException("rollback")) }

        switch.afterFailedSwitch(failure)
        assertEquals(link, slot.read(ExperienceProfile.TOSHIAKI_COMPAT))
    }

    @Test
    fun linkIsRemovedWhenTheSwitchWasRolledBackOrNeverStarted() = kotlinx.coroutines.runBlocking {
        val rolledBack = FakeSlot()
        val switch = rolledBack.navigation()
        switch.beforeSwitch(link, ExperienceProfile.TOSHIAKI_COMPAT)
        switch.afterFailedSwitch(IllegalStateException("alias"))
        assertNull(rolledBack.read(ExperienceProfile.TOSHIAKI_COMPAT))

        // An earlier journal could not be finished: this switch never began (M4-1).
        val notStarted = FakeSlot()
        val other = notStarted.navigation()
        other.beforeSwitch(link, ExperienceProfile.TOSHIAKI_COMPAT)
        other.afterFailedSwitch(ModeSwitchRecoveryException(IllegalStateException("io")))
        assertNull(notStarted.read(ExperienceProfile.TOSHIAKI_COMPAT))
    }

    @Test
    fun anAskIsOpenedOnlyByItsOwnLinkAsTheScreenWasGivenIt() {
        val request = PendingThreadNavigation(3L, link, ExperienceProfile.TOSHIAKI_COMPAT)
        assertTrue(threadRequestOpenedBy(request, link))
        assertFalse(threadRequestOpenedBy(request, "https://may.2chan.net/b/res/200.htm"))
        assertFalse(threadRequestOpenedBy(request.copy(url = "x".repeat(100_000)), "x".repeat(100_000)))
    }
}
