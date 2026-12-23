package com.valoser.futacha.shared.billing

import com.valoser.futacha.shared.testing.NeverCalled
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule

class SupportPurchaseFlowSelectionTest {
    @get:Rule val never = NeverCalled()

    @Test
    fun purchaseTaggedWithTheOpenFlowIsSelected() {
        assertEquals(FlowPurchaseMatch.Ours(1), matchFlowPurchase(listOf("earlier", "open", null), flowToken = "open"))
    }

    /**
     * An untagged purchase is neither proven this flow's nor an earlier one's, whenever it was bought: it is told as
     * unconfirmed (before, one bought up to 10 minutes before the flow opened was taken as this flow's success, so an
     * earlier pending payment approved meanwhile could be shown as the new purchase).
     */
    @Test
    fun anUntaggedPurchaseIsNeitherOursNorAnothersWhateverItsTime() {
        assertEquals(FlowPurchaseMatch.Untagged(0), matchFlowPurchase(listOf(null), flowToken = "open"))
        assertEquals(FlowPurchaseMatch.Untagged(1), matchFlowPurchase(listOf("earlier", ""), flowToken = "open"))
        // A tagged purchase of the flow wins over an untagged one beside it.
        assertEquals(FlowPurchaseMatch.Ours(1), matchFlowPurchase(listOf(null, "open"), flowToken = "open"))
    }

    @Test
    fun earlierFlowsPurchasesAndClosedFlowsSelectNothing() {
        assertEquals(FlowPurchaseMatch.None, matchFlowPurchase(listOf("earlier"), flowToken = "open"))
        assertEquals(FlowPurchaseMatch.None, matchFlowPurchase(emptyList(), flowToken = "open"))
        assertEquals(FlowPurchaseMatch.None, matchFlowPurchase(listOf(null, "open"), flowToken = null))
    }

    /** Audit 52: a resume recovery that left the purchases to an open support screen is not a finished run. */
    @Test
    fun aRecoverySkippedForTheSupportScreenIsNotFinished() {
        kotlin.test.assertFalse(supportRecoveryConsumesHere(recoveryRun = true, supportScreenOpen = true))
        kotlin.test.assertTrue(supportRecoveryConsumesHere(recoveryRun = true, supportScreenOpen = false))
        kotlin.test.assertTrue(supportRecoveryConsumesHere(recoveryRun = false, supportScreenOpen = true))
    }

    /** A flow whose answer never comes ends as unconfirmed once the wait passes, not waiting for ever. */
    @Test
    fun aFlowWithoutAnAnswerEndsUnconfirmedAtTheCap() = kotlinx.coroutines.test.runTest {
        var asked = 0
        val result = waitForFlowResult(SUPPORT_PURCHASE_RESULT_WAIT_MILLIS, onNoAnswer = {
            asked++
            SupportPurchaseResult.Unconfirmed(SUPPORT_PURCHASE_NO_ANSWER_MESSAGE)
        }) { kotlinx.coroutines.awaitCancellation() }
        assertEquals(SupportPurchaseResult.Unconfirmed(SUPPORT_PURCHASE_NO_ANSWER_MESSAGE), result)
        assertEquals(1, asked)
        assertEquals(SUPPORT_PURCHASE_RESULT_WAIT_MILLIS, testScheduler.currentTime)
        // An answer in time is the answer, and nothing else is asked.
        val answered = waitForFlowResult(SUPPORT_PURCHASE_RESULT_WAIT_MILLIS, onNoAnswer = { never("not asked") }) {
            kotlinx.coroutines.delay(1_000)
            SupportPurchaseResult.Success
        }
        assertEquals(SupportPurchaseResult.Success, answered)
    }

    /** The open screen reads the purchases again each time it comes back to the front. */
    @Test
    fun theOpenScreenRechecksOnEveryResume() {
        var rechecks = 0
        val owner = object : androidx.lifecycle.LifecycleOwner {
            val registry = androidx.lifecycle.LifecycleRegistry.createUnsafe(this)
            override val lifecycle: androidx.lifecycle.Lifecycle get() = registry
        }
        owner.registry.addObserver(SupportResumeRecheck { rechecks++ })
        owner.registry.handleLifecycleEvent(androidx.lifecycle.Lifecycle.Event.ON_RESUME)
        owner.registry.handleLifecycleEvent(androidx.lifecycle.Lifecycle.Event.ON_PAUSE)
        owner.registry.handleLifecycleEvent(androidx.lifecycle.Lifecycle.Event.ON_STOP)
        owner.registry.handleLifecycleEvent(androidx.lifecycle.Lifecycle.Event.ON_RESUME)
        assertEquals(2, rechecks)
    }
}
