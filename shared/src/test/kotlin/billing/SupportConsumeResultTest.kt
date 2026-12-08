package com.valoser.futacha.shared.billing

import com.android.billingclient.api.BillingClient.BillingResponseCode
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SupportConsumeResultTest {
    @Test
    fun aFlowWhosePurchaseTheRecoveryConsumedFirstReportsSuccess() {
        assertTrue(supportConsumeSucceeded(BillingResponseCode.OK, forWaitingFlow = true))
        assertTrue(supportConsumeSucceeded(BillingResponseCode.OK, forWaitingFlow = false))
        assertTrue(supportConsumeSucceeded(BillingResponseCode.ITEM_NOT_OWNED, forWaitingFlow = true))
    }

    @Test
    fun otherFailuresStayFailures() {
        assertFalse(supportConsumeSucceeded(BillingResponseCode.ITEM_NOT_OWNED, forWaitingFlow = false))
        assertFalse(supportConsumeSucceeded(BillingResponseCode.NETWORK_ERROR, forWaitingFlow = true))
        assertFalse(supportConsumeSucceeded(BillingResponseCode.ERROR, forWaitingFlow = true))
    }
}
