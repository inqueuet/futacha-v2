package com.valoser.futacha.shared.billing

import kotlin.test.Test
import kotlin.test.assertEquals

class SupportPurchaseFlowSelectionTest {
    @Test
    fun purchaseTaggedWithTheOpenFlowIsSelected() {
        assertEquals(1, selectCurrentFlowPurchaseIndex(listOf("earlier", "open", null), flowToken = "open"))
    }

    @Test
    fun purchaseWithoutAccountInfoIsTakenAsTheOpenFlowsInsteadOfWaitingForever() {
        assertEquals(0, selectCurrentFlowPurchaseIndex(listOf(null), flowToken = "open"))
        assertEquals(1, selectCurrentFlowPurchaseIndex(listOf("earlier", ""), flowToken = "open"))
    }

    @Test
    fun earlierFlowsPurchasesAndClosedFlowsSelectNothing() {
        assertEquals(-1, selectCurrentFlowPurchaseIndex(listOf("earlier"), flowToken = "open"))
        assertEquals(-1, selectCurrentFlowPurchaseIndex(emptyList(), flowToken = "open"))
        assertEquals(-1, selectCurrentFlowPurchaseIndex(listOf(null, "open"), flowToken = null))
    }

    /** Audit 53: an untagged purchase from before the flow opened is not shown as this flow's result. */
    @Test
    fun anUntaggedPurchaseFromBeforeTheFlowIsNotTaken() {
        val opened = 1_800_000_000_000L
        val old = opened - SUPPORT_FLOW_CLOCK_SLACK_MILLIS - 1
        assertEquals(-1, selectCurrentFlowPurchaseIndex(listOf(null), "open", listOf(old), opened))
        assertEquals(1, selectCurrentFlowPurchaseIndex(listOf(null, null), "open", listOf(old, opened + 5_000), opened))
        // Within the clock slack it is still taken, rather than waiting for a tag that never comes.
        assertEquals(0, selectCurrentFlowPurchaseIndex(listOf(""), "open", listOf(opened - 60_000), opened))
        // A tagged purchase is this flow's whatever its time.
        assertEquals(0, selectCurrentFlowPurchaseIndex(listOf("open"), "open", listOf(old), opened))
    }

    /** Audit 52: a resume recovery that left the purchases to an open support screen is not a finished run. */
    @Test
    fun aRecoverySkippedForTheSupportScreenIsNotFinished() {
        kotlin.test.assertFalse(supportRecoveryConsumesHere(recoveryRun = true, supportScreenOpen = true))
        kotlin.test.assertTrue(supportRecoveryConsumesHere(recoveryRun = true, supportScreenOpen = false))
        kotlin.test.assertTrue(supportRecoveryConsumesHere(recoveryRun = false, supportScreenOpen = true))
    }
}
