package com.valoser.futacha.shared.analytics

import kotlin.test.Test

class AnalyticsConfigureTest {
    // Audit 68: configure() marked analytics configured even when Firebase was not set up (no context here).
    @Test
    fun aConfigureThatSetsNothingUpIsNotConfigured() {
        AnalyticsTracker.configure(null)
        kotlin.test.assertFalse(AnalyticsTracker.isConfigured())
    }
}
