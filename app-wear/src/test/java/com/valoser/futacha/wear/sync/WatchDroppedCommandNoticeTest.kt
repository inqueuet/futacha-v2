package com.valoser.futacha.wear.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchDroppedCommandNoticeTest {
    @Test
    fun aDropIsShownOnceAndALaterScreenWithTheSameCountStaysQuiet() {
        WatchPhoneModeStore.recordDroppedCommand()
        val count = WatchPhoneModeStore.observeDroppedCommands().value
        assertTrue(WatchPhoneModeStore.takeUnshownDroppedCommand(count))
        // A screen opened again in the same process starts with the same count.
        assertFalse(WatchPhoneModeStore.takeUnshownDroppedCommand(count))
        WatchPhoneModeStore.recordDroppedCommand()
        assertTrue(WatchPhoneModeStore.takeUnshownDroppedCommand(count + 1))
        assertFalse(WatchPhoneModeStore.takeUnshownDroppedCommand(0))
    }
}
