package com.valoser.futacha.wear.sync

import org.junit.Assert.assertEquals
import org.junit.Test

class ReconnectSnapshotRequestPolicyTest {
    @Test
    fun requestsOnlyWhenComingBackAfterBeingUnreachable() {
        val policy = ReconnectSnapshotRequestPolicy()
        assertEquals(false, policy.onReachability(true, 0L))       // first check: app open already asked
        assertEquals(false, policy.onReachability(true, 30_000L))  // still connected
        assertEquals(false, policy.onReachability(false, 60_000L))
        assertEquals(true, policy.onReachability(true, 90_000L))   // reconnected
        assertEquals(false, policy.onReachability(true, 120_000L))
    }

    @Test
    fun atMostOnePerMinuteIncludingTheOpeningRequest() {
        val policy = ReconnectSnapshotRequestPolicy()
        policy.recordRequest(0L)
        policy.onReachability(false, 10_000L)
        assertEquals(false, policy.onReachability(true, 40_000L))  // 40 s after the opening request
        policy.onReachability(false, 50_000L)
        assertEquals(true, policy.onReachability(true, 70_000L))
        policy.onReachability(false, 80_000L)
        assertEquals(false, policy.onReachability(true, 100_000L)) // 30 s after the last
    }

    // Audit 83: opened while not connected, and connected within the minute: the reconnection was throttled and,
    // the phone staying reachable, never fetched.
    @Test
    fun aThrottledReconnectionIsFetchedOnceTheMinuteIsOver() {
        val policy = ReconnectSnapshotRequestPolicy()
        policy.recordRequest(0L)                                     // opening request, phone not there
        policy.onReachability(false, 1_000L)
        assertEquals(false, policy.onReachability(true, 20_000L))   // throttled
        assertEquals(false, policy.takeDueDeferredRequest(30_000L)) // not yet a minute
        assertEquals(true, policy.takeDueDeferredRequest(60_000L))
        assertEquals(false, policy.takeDueDeferredRequest(120_000L)) // once
    }

    @Test
    fun aHeldBackRequestIsDroppedWhenThePhoneGoesOrAnotherRequestIsMade() {
        val policy = ReconnectSnapshotRequestPolicy()
        policy.recordRequest(0L)
        policy.onReachability(false, 1_000L)
        policy.onReachability(true, 20_000L)
        policy.onReachability(false, 30_000L)
        assertEquals(false, policy.takeDueDeferredRequest(70_000L))
        policy.onReachability(true, 80_000L)                         // a minute has passed: asked at once
        policy.onReachability(false, 90_000L)
        policy.onReachability(true, 100_000L)                        // throttled again
        policy.recordRequest(110_000L)                               // a manual sync answers it
        assertEquals(false, policy.takeDueDeferredRequest(200_000L))
    }

    @Test
    fun aFailedCheckCountsAsUnreachable() {
        val policy = ReconnectSnapshotRequestPolicy()
        policy.onReachability(false, 0L)
        assertEquals(true, policy.onReachability(true, 30_000L))
    }
}
