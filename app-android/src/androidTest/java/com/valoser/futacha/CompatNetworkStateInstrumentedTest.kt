@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package com.valoser.futacha

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.util.compatUnmeteredNetworkState
import com.valoser.futacha.shared.util.isCompatWifiConnected
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * Phase 14 stage 4 (11-S8): the default-network listener follows a real switch. Wi-Fi off and on again on the AVD;
 * after each, the kept state must come to equal what the system says when asked directly.
 */
class CompatNetworkStateInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    private fun shell(command: String) {
        instrumentation.uiAutomation.executeShellCommand(command).close()
    }

    @After fun wifiBackOn() = shell("svc wifi enable")

    private fun askedDirectly(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = manager.activeNetwork?.let(manager::getNetworkCapabilities) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** Polls [done] every 100 ms for at most [millis]. */
    private fun pollUntil(millis: Long, done: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + millis
        while (SystemClock.elapsedRealtime() < deadline && !done()) SystemClock.sleep(100)
    }

    /** Waits for the direct read to leave [before] (the switch has taken effect), at most 10 s. */
    private fun awaitDirectReadOtherThan(before: Boolean) = pollUntil(10_000) { askedDirectly() != before }

    private fun awaitAgreement(step: String) {
        val state = compatUnmeteredNetworkState(context)
        assertNotNull(state)
        pollUntil(20_000) { state!!.value == askedDirectly() && isCompatWifiConnected(context) == state.value }
        assertEquals("$step: the kept state", askedDirectly(), state!!.value)
    }

    @Test fun theKeptStateFollowsWifiOffAndOn() {
        awaitAgreement("start")
        val onValue = askedDirectly()
        shell("svc wifi disable")
        awaitDirectReadOtherThan(onValue)
        awaitAgreement("Wi-Fi off")
        val offValue = compatUnmeteredNetworkState(context)!!.value
        shell("svc wifi enable")
        awaitDirectReadOtherThan(offValue)
        awaitAgreement("Wi-Fi on")
        android.util.Log.i("MEASURE", "11-S8|off=$offValue|on=${compatUnmeteredNetworkState(context)!!.value}")
    }
}
