package com.valoser.futacha.shared.util

import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.model.AppIconVariant
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A request of an icon whose reads or writes fail is told, not thrown on the icon thread, and the same request is tried
 * again. Before 2026-12-15 a read outside the write's catch ended the process there, and the request was never retried.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class AppIconRequestTest {
    @AfterTest fun reset() { launcherComponentsForTest = null }

    @Test fun aRequestWhoseReadFailsIsTriedAgainByTheSameRequest() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        var reads = 0
        var failing = true
        val written = mutableMapOf<String, Int>()
        launcherComponentsForTest = {
            object : LauncherComponents {
                override fun state(className: String): Int {
                    reads++
                    if (failing) throw IllegalStateException("package manager died")
                    return written[className] ?: COMPONENT_ENABLED_STATE_DEFAULT
                }
                override val setsAtOnce = true
                override fun set(states: List<Pair<String, Int>>) = states.forEach { (name, state) -> written[name] = state }
            }
        }
        applyAppIconVariant(context, AppIconVariant.Midnight)
        awaitIconWorkForTest()
        val firstReads = reads
        failing = false
        applyAppIconVariant(context, AppIconVariant.Midnight)
        awaitIconWorkForTest()
        assertEquals(true, reads > firstReads, "tried again")
        assertEquals(setOf(LauncherAliases.MIDNIGHT), LauncherAliases.ALL.filterTo(mutableSetOf()) {
            LauncherAliases.shows(it, written[it] ?: COMPONENT_ENABLED_STATE_DEFAULT)
        })
    }
}
