package com.valoser.futacha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An older watch app (no futacha_watch_v2) gets "unsupported" and the phone asks for an update (Phase 9, 9-1). */
class OutdatedWatchDecisionTest {
    @Test
    fun aWatchWithoutTheV2CapabilityIsOutdated() {
        assertTrue(isOutdatedWatchRequest("old", v2WatchNodeIds = setOf("new")))
        assertTrue(isOutdatedWatchRequest("old", v2WatchNodeIds = emptySet()))
        assertFalse(isOutdatedWatchRequest("new", v2WatchNodeIds = setOf("new")))
    }

    @Test
    fun aFailedLookupOrMissingSourceIsNotTreatedAsOutdated() {
        assertFalse(isOutdatedWatchRequest("old", v2WatchNodeIds = null))
        assertFalse(isOutdatedWatchRequest(null, v2WatchNodeIds = emptySet()))
        assertFalse(isOutdatedWatchRequest("", v2WatchNodeIds = emptySet()))
    }

    @Test
    fun theBannerIsShownOncePerWatch() {
        assertTrue(shouldShowOutdatedWatchNotice("old", dismissedNodeIds = emptySet()))
        assertFalse(shouldShowOutdatedWatchNotice("old", dismissedNodeIds = setOf("old")))
        assertTrue(shouldShowOutdatedWatchNotice("other", dismissedNodeIds = setOf("old")))
    }

    @Test
    fun theStatusCarriesProtocolVersionTwo() {
        val payload = buildWatchPhoneStatusPayload(phoneNowMillis = 1L, watchSentAtMillis = 0L, isSupported = false)
        assertTrue(payload.decodeToString().contains("\"protocolVersion\":2"))
        assertEquals(false, payload.decodeToString().contains("\"isSupported\":true"))
    }

    /** Audit 1: a fresh v2 watch whose capability has not propagated yet still declares itself. */
    @Test
    fun aV2WatchDeclaresItsVersionInEveryRequestAndCommand() {
        val request = com.valoser.futacha.shared.watch.encodeWatchClockRequestPayload(1_800_000_000_000L)
        assertEquals(2, declaredWatchProtocolVersion(PhoneWatchRoute.RequestSnapshot, request))
        assertEquals(1, declaredWatchProtocolVersion(PhoneWatchRoute.RequestSnapshot, "1800000000000".encodeToByteArray()))
        assertEquals(1, declaredWatchProtocolVersion(PhoneWatchRoute.RequestSnapshot, ByteArray(0)))
        assertEquals(2, declaredWatchProtocolVersion(PhoneWatchRoute.Command, """{"type":"Refresh","commandId":"c","protocolVersion":2}""".encodeToByteArray()))
        assertEquals(1, declaredWatchProtocolVersion(PhoneWatchRoute.Command, """{"type":"Refresh","commandId":"c"}""".encodeToByteArray()))
        assertEquals(1, declaredWatchProtocolVersion(PhoneWatchRoute.Command, "garbage".encodeToByteArray()))
    }

    /** Audit 1: dismissing a second watch must not bring back the first one's notice. */
    @Test
    fun everyDismissedWatchStaysDismissed() {
        val afterA = withDismissedWatchNode(dismissedWatchNodes(null, null, legacyNodeId = null), "a")
        val afterB = withDismissedWatchNode(afterA, "b")
        assertFalse(shouldShowOutdatedWatchNotice("a", afterB))
        assertFalse(shouldShowOutdatedWatchNotice("b", afterB))
        // The single node an earlier build stored is kept.
        assertEquals(listOf("old", "a"), dismissedWatchNodes(null, setOf("a"), legacyNodeId = "old"))
        assertEquals(16, (1..40).fold(emptyList<String>()) { list, n -> withDismissedWatchNode(list, "n$n") }.size)
    }

    /** Audit 2: the bound evicts the oldest dismissal, not an arbitrary one. */
    @Test
    fun theOldestDismissalIsDroppedFirst() {
        val all = (1..40).fold(emptyList<String>()) { list, n -> withDismissedWatchNode(list, "n$n") }
        assertEquals((25..40).map { "n$it" }, all)
        // Stored as a string and read back in the same order; earlier builds' nodes count as older.
        assertEquals(listOf("old", "s", "x", "y"), dismissedWatchNodes("x\ny", setOf("s", "x"), "old"))
        // Dismissing a node again makes it the newest.
        assertEquals(listOf("y", "x"), withDismissedWatchNode(listOf("x", "y"), "x"))
    }

    @Test
    fun everyPendingOutdatedWatchIsKeptInOrder() {
        val one = withPendingWatchNode(emptyList(), "a")
        val two = withPendingWatchNode(one, "b")
        assertEquals(listOf("a", "b"), two)
        assertEquals(listOf("a", "b"), withPendingWatchNode(two, "a"))
        assertEquals(listOf("a", "b"), withPendingWatchNode(two, ""))
        assertEquals(listOf("b", "c", "d", "e"), listOf("a", "b", "c", "d").let { withPendingWatchNode(it, "e") })
    }

    /** Audit 4: a second tap, after the next watch took the banner, does not dismiss that unseen watch. */
    @Test fun aDismissActsOnlyOnTheWatchStillShown() {
        assertTrue(outdatedWatchDismissApplies("a", "a"))
        assertFalse(outdatedWatchDismissApplies("b", "a"))
        assertFalse(outdatedWatchDismissApplies(null, "a"))
    }
}
