package com.valoser.futacha

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateDialogSnoozeTest {
    @Test fun laterKeepsTheDialogAwayUntilTheSnoozeEnds() {
        UpdateDialogSnooze.resetForTest()
        assertFalse(UpdateDialogSnooze.isSnoozed(1_000L))
        UpdateDialogSnooze.snooze(1_000L)
        assertTrue(UpdateDialogSnooze.isSnoozed(2_000L))
        assertFalse(UpdateDialogSnooze.isSnoozed(1_000L + UpdateDialogSnooze.SNOOZE_MILLIS))
        UpdateDialogSnooze.resetForTest()
    }
}
