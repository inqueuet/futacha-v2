package com.valoser.futacha

import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DatabaseStopScreenChoiceTest {
    private val open = CompatDatabases.Status.Open(onRoom = true, legacyReason = null)
    private val stopped = CompatDatabases.Status.Stopped("壊れています", null)

    @Test fun theModesScreensComeOnlyOnceTheDatabaseIsOpenWithNothingPending() {
        assertFalse(showsDatabaseStopScreen(open, retrying = false, retryFailed = false))
        assertFalse(showsDatabaseStopScreen(CompatDatabases.Status.Opening, retrying = false, retryFailed = false))
        assertTrue(showsDatabaseStopScreen(stopped, retrying = false, retryFailed = false))
        assertTrue(showsDatabaseStopScreen(open, retrying = true, retryFailed = false))
    }

    // Gemini 12-07 M-01: opening after a failed retry restarts the process; no mode's screen is composed meanwhile.
    @Test fun aRetryThatFailedKeepsTheStopScreenEvenOnceTheDatabaseOpens() {
        assertTrue(showsDatabaseStopScreen(CompatDatabases.Status.Opening, retrying = false, retryFailed = true))
        assertTrue(showsDatabaseStopScreen(open, retrying = false, retryFailed = true))
    }
}
