package com.valoser.futacha.shared.classic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.mode.BackGestureBus

class BackGestureBusTest {
    /** Phase 14 11-D8: a bus is an instance (one per Activity). */
    private val bus = BackGestureBus()

    @Test
    fun gestureCompletesOnceAndUsesOnlyItsOriginalScreen() {
        val owner = Any()
        var opens = 0
        try {
            bus.register(owner) { opens++; true }
            val request = checkNotNull(bus.captureDrawerRequest())
            assertEquals(0, opens)
            assertTrue(request())
            assertFalse(request())
            assertEquals(1, opens)
            val staleRequest = checkNotNull(bus.captureDrawerRequest())
            bus.unregister(owner)
            assertFalse(staleRequest())
            assertNull(bus.captureDrawerRequest())
            assertEquals(1, opens)
        } finally {
            bus.unregister(owner)
        }
    }

    @Test
    fun screenReplacementInvalidatesGestureAndOldDisposalKeepsNewOwner() {
        val first = Any()
        val second = Any()
        var opens = 0
        try {
            bus.register(first) { error("Disposed screen received gesture") }
            val staleRequest = checkNotNull(bus.captureDrawerRequest())
            bus.register(second) { opens++; true }
            bus.unregister(first)
            assertFalse(staleRequest())
            assertTrue(checkNotNull(bus.captureDrawerRequest())())
            assertEquals(1, opens)
        } finally {
            bus.unregister(first)
            bus.unregister(second)
        }
    }

    @Test
    fun registeredFollowsTheCurrentOwnerOnly() {
        val first = Any()
        val second = Any()
        try {
            assertFalse(bus.registered.value)
            bus.register(first) { true }
            assertTrue(bus.registered.value)
            bus.register(second) { true }
            // An old screen's disposal after its successor registered keeps the successor.
            bus.unregister(first)
            assertTrue(bus.registered.value)
            bus.unregister(second)
            assertFalse(bus.registered.value)
        } finally {
            bus.unregister(first)
            bus.unregister(second)
        }
    }
}
