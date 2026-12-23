package com.valoser.futacha.shared.ui.ftutter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FtutterViewerSoundTest {
    /** From every volume, muted or not: the slider is heard as set, and one tap always changes what is heard. */
    @Test fun theSliderAndTheMuteAlwaysDoWhatTheySay() {
        for (volume in listOf(0f, 0.01f, 0.5f, 1f)) for (muted in listOf(false, true)) {
            val sound = FtutterViewerSound(volume, muted)
            for (set in listOf(-1f, 0f, 0.3f, 1f, 2f)) {
                assertEquals(FtutterViewerSound(set.coerceIn(0f, 1f), muted = false), sound.at(set))
            }
            assertEquals(!sound.isSilent, sound.toggled().isSilent, "$sound")
            // Muting keeps the volume to come back to.
            if (!sound.isSilent) assertEquals(sound, sound.toggled().toggled())
        }
        assertFalse(FtutterViewerSound().isSilent)
        assertTrue(FtutterViewerSound(0f).isSilent)
    }
}
