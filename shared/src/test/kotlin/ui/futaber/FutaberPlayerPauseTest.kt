package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.ui.compat.compatWebViewPaused
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** audit2 S13-01: ふたばー風's player stops its sound in the background and under the app lock. */
class FutaberPlayerPauseTest {
    @Test
    fun thePageIsPausedOutOfTheForegroundOrWhenTheCallerPausesIt() {
        assertFalse(compatWebViewPaused(appResumed = true, pausedByCaller = false))
        assertTrue(compatWebViewPaused(appResumed = false, pausedByCaller = false))
        assertTrue(compatWebViewPaused(appResumed = true, pausedByCaller = true))
    }

    @Test
    fun thePlayerFollowsTheLifecycleAndTheAppLock() {
        val web = File("src/main/kotlin/ui/compat/CompatReverseImageSearchWebView.android.kt").readText()
        assertTrue("Lifecycle.Event.ON_PAUSE -> resumed = false" in web)
        assertTrue("if (pausedNow) view.onPause() else view.onResume()" in web)
        val player = File("src/main/kotlin/ui/futaber/FutaberPlayer.kt").readText()
        assertTrue("paused = !com.valoser.futacha.shared.ui.LocalFutachaAppUnlocked.current" in player)
    }
}
