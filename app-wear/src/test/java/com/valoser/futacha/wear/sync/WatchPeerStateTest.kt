package com.valoser.futacha.wear.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchPeerStateTest {
    private fun state(
        node: Boolean, v2: Boolean, version: Int? = null, since: Long? = null, now: Long = 100_000L,
        received: Long? = since
    ) = resolveWatchPeerState(node, v2, version, since, now, phoneProtocolVersionReceivedElapsedMillis = received)

    @Test
    fun aV2PhoneIsConnectedWhateverElseIsKnown() {
        assertEquals(WatchPeerState.Connected, state(node = true, v2 = true, version = 1, since = 0L))
    }

    @Test
    fun noNodeIsDisconnected() {
        assertEquals(WatchPeerState.Disconnected, state(node = false, v2 = false, version = 1))
    }

    @Test
    fun aSnapshotWithoutAProtocolVersionMeansAnOlderPhone() {
        assertEquals(WatchPeerState.PhoneOutdated, state(node = true, v2 = false, version = 1, since = 100_000L - 30_000L))
        assertEquals(WatchPeerState.Connected, state(node = true, v2 = false, version = 2))
    }

    /** Audit 1: a v1 snapshot DataItem persisted before the phone was updated must not beat the grace. */
    @Test
    fun anOldPersistedSnapshotVersionAlsoWaitsForTheGracePeriod() {
        assertEquals(WatchPeerState.Connected, state(node = true, v2 = false, version = 1))
        assertEquals(WatchPeerState.Connected, state(node = true, v2 = false, version = 1, since = 100_000L - 29_999L))
    }

    /** Audit 2: a version received before the node was first seen without the capability is not trusted. */
    @Test
    fun aVersionFromBeforeTheNodeWasSeenSaysMissingOrOutdated() {
        val since = 100_000L - 30_000L
        assertEquals(WatchPeerState.PhoneMissingOrOutdated, state(node = true, v2 = false, version = 1, since = since, received = since - 1))
        assertEquals(WatchPeerState.PhoneMissingOrOutdated, state(node = true, v2 = false, version = 1, since = since, received = null))
        assertEquals(WatchPeerState.PhoneOutdated, state(node = true, v2 = false, version = 1, since = since, received = since + 5_000L))
    }

    /**
     * Audit 10: a version read back from a kept DataItem was stamped "received now", so an item from a replaced phone
     * marked the current one outdated. Only an item the connected phone wrote is its current version (audit 3).
     */
    @Test
    fun aVersionReadBackCountsAsCurrentOnlyWhenTheConnectedPhoneWroteIt() {
        val since = 100_000L - 30_000L
        // From a node not connected now (a replaced phone): never fresh, and a delivered version is kept.
        WatchPhoneModeStore.recordPhoneProtocolVersion(2, receivedElapsedMillis = 50_000L)
        WatchPhoneModeStore.recordReadBackPhoneProtocolVersion(1, sourceNodeId = "old-phone", connectedNodeIds = setOf("new-phone"), nowElapsedMillis = 99_000L)
        assertEquals(PhoneProtocolVersion(2, 50_000L), WatchPhoneModeStore.observePhoneProtocolVersion().value)
        val stored = PhoneProtocolVersion(1, WatchPhoneModeStore.STORED_VERSION_RECEIVED_ELAPSED_MILLIS)
        assertEquals(WatchPeerState.PhoneMissingOrOutdated, state(node = true, v2 = false, version = stored.version, since = since, received = stored.receivedElapsedMillis))
        // Unknown connected nodes are treated the same way.
        WatchPhoneModeStore.recordReadBackPhoneProtocolVersion(1, sourceNodeId = "new-phone", connectedNodeIds = null, nowElapsedMillis = 99_000L)
        assertEquals(PhoneProtocolVersion(2, 50_000L), WatchPhoneModeStore.observePhoneProtocolVersion().value)
        // Written by the phone connected now: read after the grace period, it is that phone's version.
        WatchPhoneModeStore.recordReadBackPhoneProtocolVersion(1, sourceNodeId = "new-phone", connectedNodeIds = setOf("new-phone"), nowElapsedMillis = 99_000L)
        val current = WatchPhoneModeStore.observePhoneProtocolVersion().value!!
        assertEquals(PhoneProtocolVersion(1, 99_000L), current)
        assertEquals(WatchPeerState.PhoneOutdated, state(node = true, v2 = false, version = current.version, since = since, received = current.receivedElapsedMillis))
    }

    @Test
    fun aMissingCapabilityIsReportedOnlyAfterTheGracePeriod() {
        assertEquals(WatchPeerState.Connected, state(node = true, v2 = false, since = 100_000L - 29_999L))
        assertEquals(WatchPeerState.PhoneMissingOrOutdated, state(node = true, v2 = false, since = 100_000L - 30_000L))
    }

    @Test
    fun onlyAnOutdatedOrMissingPhoneBlocksCommands() {
        assertTrue(WatchPeerState.PhoneOutdated.blocksCommands())
        assertTrue(WatchPeerState.PhoneMissingOrOutdated.blocksCommands())
        assertFalse(WatchPeerState.Connected.blocksCommands())
        assertFalse(WatchPeerState.Disconnected.blocksCommands())
    }
}
