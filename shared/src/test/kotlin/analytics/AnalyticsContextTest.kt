package com.valoser.futacha.shared.analytics

import kotlin.test.Test
import kotlin.test.assertEquals

class AnalyticsContextTest {

    @Test
    fun failureCategoryBoundsUntrustedMessagesBeforeClassification() {
        val hugeMessage = "x".repeat(2_000_000) + " timeout"

        assertEquals("unknown", analyticsFailureCategory(IllegalStateException(hugeMessage)))
        assertEquals("timeout", analyticsFailureCategory(IllegalStateException("request timeout")))
    }
}
