package com.valoser.futacha.shared.billing

import com.android.billingclient.api.BillingClient.BillingResponseCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BillingErrorMessageTest {
    @Test fun knownCodesGetJapaneseText() {
        for (code in listOf(BillingResponseCode.SERVICE_UNAVAILABLE, BillingResponseCode.NETWORK_ERROR, BillingResponseCode.BILLING_UNAVAILABLE, BillingResponseCode.ITEM_UNAVAILABLE)) {
            val text = billingErrorMessage(code, "x")
            assertTrue(text.any { it in 'ぁ'..'ン' }, text)
        }
    }

    @Test fun otherCodesUseTheFallbackWithTheCode() {
        assertEquals("購入処理に失敗しました（コード 6）", billingErrorMessage(BillingResponseCode.ERROR, "購入処理に失敗しました"))
    }

    @Test fun recoveryRunsAtMostOnceAnHour() {
        val interval = 60 * 60 * 1000L
        assertTrue(isSupportPurchaseRecoveryDue(0L, 5L))
        kotlin.test.assertFalse(isSupportPurchaseRecoveryDue(1_000L, 1_000L + interval - 1))
        assertTrue(isSupportPurchaseRecoveryDue(1_000L, 1_000L + interval))
        assertTrue(isSupportPurchaseRecoveryDue(1_000L + interval, 1_000L)) // the clock went back
    }
}
