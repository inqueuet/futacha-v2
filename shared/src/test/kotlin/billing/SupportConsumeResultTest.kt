package com.valoser.futacha.shared.billing

import com.android.billingclient.api.BillingClient.BillingResponseCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SupportConsumeResultTest {
    @Test
    fun aConsumeIsASuccessOnlyWhenItIsProven() {
        assertEquals(SupportConsumeAnswer.Consumed, supportConsumeAnswer(BillingResponseCode.OK, consumedByThisApp = false))
        assertEquals(SupportPurchaseResult.Success, supportFlowResultOf(SupportConsumeAnswer.Consumed))
        // Not owned, and this app consumed the token before: done.
        assertEquals(SupportConsumeAnswer.ConsumedBeforeByThisApp, supportConsumeAnswer(BillingResponseCode.ITEM_NOT_OWNED, consumedByThisApp = true))
        assertEquals(SupportPurchaseResult.Success, supportFlowResultOf(SupportConsumeAnswer.ConsumedBeforeByThisApp))
    }

    /** ITEM_NOT_OWNED was taken as a waiting flow's success; nothing proves this app consumed it (a refund, another device). */
    @Test
    fun notOwnedWithoutProofIsUnconfirmedNotSuccess() {
        val answer = supportConsumeAnswer(BillingResponseCode.ITEM_NOT_OWNED, consumedByThisApp = false)
        assertEquals(SupportConsumeAnswer.NotOwned, answer)
        assertEquals(SupportPurchaseResult.Unconfirmed(SUPPORT_PURCHASE_NOT_OWNED_MESSAGE), supportFlowResultOf(answer))
    }

    @Test
    fun otherFailuresStayFailures() {
        for (code in listOf(BillingResponseCode.NETWORK_ERROR, BillingResponseCode.ERROR, BillingResponseCode.SERVICE_UNAVAILABLE)) {
            val answer = supportConsumeAnswer(code, consumedByThisApp = true)
            assertEquals(SupportConsumeAnswer.Failed(code), answer)
            assertTrue(supportFlowResultOf(answer) is SupportPurchaseResult.Failed)
        }
    }

    @Test
    fun theTokensThisAppConsumedAreKeptBounded() {
        SupportConsumedTokens.add("t-first")
        assertTrue(SupportConsumedTokens.contains("t-first"))
        repeat(64) { SupportConsumedTokens.add("t-$it") }
        assertFalse(SupportConsumedTokens.contains("t-first"))
        assertTrue(SupportConsumedTokens.contains("t-63"))
    }
}
