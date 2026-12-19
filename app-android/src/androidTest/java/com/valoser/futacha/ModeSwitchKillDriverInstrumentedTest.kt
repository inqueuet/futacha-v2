package com.valoser.futacha

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.model.AppIconVariant
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drives one real mode switch through the app's own coordinator for tools/dev/mode-switch-kill.sh, which has written a
 * kill point beforehand: the debug build's MigrationKillPointProvider kills this process at that write of the switch,
 * and the script checks the next start's recovery on the device. Runs only when the script asks (`-e modeSwitchKill 1`):
 * in a normal run it would change the app's mode under the other tests.
 */
@RunWith(AndroidJUnit4::class)
class ModeSwitchKillDriverInstrumentedTest {
    @Test fun switchOnce() = runBlocking {
        assumeTrue("only for tools/dev/mode-switch-kill.sh", InstrumentationRegistry.getArguments().getString("modeSwitchKill") == "1")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FutachaApplication
        val current = com.valoser.futacha.compat.AndroidExperienceProfileStore(app).readActiveProfile()
        val target = if (current == ExperienceProfile.FUTACHA) ExperienceProfile.TOSHIAKI_COMPAT else ExperienceProfile.FUTACHA
        val result = app.modeSwitchCoordinator.switchTo(target, AppIconVariant.Current, reconcileAliases = false)
        // Reached only when the kill point was not on this switch's way: the script then fails the point.
        println("mode-switch-kill: switched without a kill to $target: $result")
    }
}
