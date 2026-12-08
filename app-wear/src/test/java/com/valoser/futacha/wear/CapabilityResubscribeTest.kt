package com.valoser.futacha.wear

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Audit 85: a failed listener registration and a failed first lookup were not tried again while the screen stayed
// on, so a returning phone was not noticed until the next lifecycle start.
class CapabilityResubscribeTest {
    @Test fun aFailedRegistrationOrLookupIsTriedAgainAFewTimes() {
        assertTrue(shouldResubscribeToPhoneCapability(listenerRegistered = false, firstLookupFailed = false, attempts = 0))
        assertTrue(shouldResubscribeToPhoneCapability(listenerRegistered = true, firstLookupFailed = true, attempts = 2))
        assertFalse(shouldResubscribeToPhoneCapability(listenerRegistered = false, firstLookupFailed = true, attempts = WATCH_CAPABILITY_RESUBSCRIBE_MAX_ATTEMPTS))
    }

    @Test fun aWorkingOrPendingRegistrationIsLeftAlone() {
        assertFalse(shouldResubscribeToPhoneCapability(listenerRegistered = true, firstLookupFailed = false, attempts = 0))
        assertFalse(shouldResubscribeToPhoneCapability(listenerRegistered = null, firstLookupFailed = false, attempts = 0))
    }
}
