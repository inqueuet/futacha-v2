package com.valoser.futacha.shared.network

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HttpRetrySupportTest {
    @Test
    fun automaticRetry_isLimitedToReadOnlyMethods() {
        assertTrue(isSafeAutomaticRetryMethod("GET"))
        assertTrue(isSafeAutomaticRetryMethod("HEAD"))
        assertTrue(isSafeAutomaticRetryMethod("OPTIONS"))
        assertFalse(isSafeAutomaticRetryMethod("POST"))
        assertFalse(isSafeAutomaticRetryMethod("PUT"))
        assertFalse(isSafeAutomaticRetryMethod("DELETE"))
        assertFalse(isSafeAutomaticRetryMethod("PATCH"))
    }

    @Test
    fun automaticRetry_isSuppressedWhenHigherLayerOwnsRetryLoop() {
        assertTrue(shouldUseClientAutomaticRetry("GET", higherLayerRetryManaged = false))
        assertFalse(shouldUseClientAutomaticRetry("GET", higherLayerRetryManaged = true))
        assertFalse(shouldUseClientAutomaticRetry("POST", higherLayerRetryManaged = false))
    }
}
