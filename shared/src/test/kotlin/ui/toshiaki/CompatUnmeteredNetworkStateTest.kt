package com.valoser.futacha.shared.ui.toshiaki

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.valoser.futacha.shared.util.CompatUnmeteredNetworkState

/** Phase 14 stage 4 (11-S8): the metered switch as the default-network callback reports it. */
class CompatUnmeteredNetworkStateTest {
    @Test fun followsMeteredUnmeteredAndLost() {
        val network = CompatUnmeteredNetworkState(initial = false)
        network.onCapabilities(hasInternet = true, notMetered = true)    // Wi-Fi
        assertTrue(network.state.value)
        network.onCapabilities(hasInternet = true, notMetered = false)   // to mobile data
        assertFalse(network.state.value)
        network.onCapabilities(hasInternet = false, notMetered = true)   // unmetered but no internet (captive)
        assertFalse(network.state.value)
        network.onCapabilities(hasInternet = true, notMetered = true)
        network.onLost()
        assertFalse(network.state.value)
    }

    @Test fun theInitialReadHoldsUntilTheFirstReport() {
        assertTrue(CompatUnmeteredNetworkState(initial = true).state.value)
        assertFalse(CompatUnmeteredNetworkState(initial = false).state.value)
    }

    @Test fun collectorsSeeEachSwitch() = runBlocking {
        val network = CompatUnmeteredNetworkState(initial = false)
        val seen = mutableListOf<Boolean>()
        val job = launch { network.state.take(3).toList(seen) }
        yield()
        network.onCapabilities(hasInternet = true, notMetered = true); yield()
        network.onCapabilities(hasInternet = true, notMetered = false); yield()
        job.join()
        assertEquals(listOf(false, true, false), seen)
    }
}
