package com.valoser.futacha.shared.ui.futaber

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FutaberMediaPlayActionTest {
    @Test fun playResumesAPausedRun() {
        assertEquals(FutaberMediaPlayAction.Resume, futaberMediaPlayAction(isReading = true, isPaused = true))
    }

    @Test fun playWhileReadingDoesNothing() {
        assertEquals(FutaberMediaPlayAction.None, futaberMediaPlayAction(isReading = true, isPaused = false))
    }

    @Test fun playWithNothingPausedStartsReadingTheOpenThread() {
        assertEquals(FutaberMediaPlayAction.Start, futaberMediaPlayAction(isReading = false, isPaused = false))
    }

    @Test fun anOpenThreadRegistersIdleOnlyWhileUnlocked() {
        val idle = assertNotNull(futaberMediaControlState(false, false, appUnlocked = true, "", "虹裏", -1, 0))
        assertTrue(idle.idle)
        assertFalse(idle.isPlaying)
        assertEquals("読み上げ", idle.title)
        assertNull(futaberMediaControlState(false, false, appUnlocked = false, "題", null, -1, 0))
        val paused = assertNotNull(futaberMediaControlState(true, true, appUnlocked = true, "題", null, 2, 9))
        assertFalse(paused.idle)
        assertFalse(paused.isPlaying)
        assertEquals(2, paused.index)
    }
}
