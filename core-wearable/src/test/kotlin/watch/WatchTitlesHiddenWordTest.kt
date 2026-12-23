package com.valoser.futacha.shared.watch

import com.valoser.futacha.shared.watch.v10.hasValidTransportShape as phase10ShapeIsValid
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.watch.v10.WatchSnapshot as Phase10Snapshot

/**
 * The phone's lock word in both forms, and the snapshot's place among the phone's snapshots, as each version reads them:
 * the decimal form is all an older watch reads; the ordered form goes only to a watch that declares it reads it; a form
 * that is neither is dropped; an order that cannot be compared counts as none (the watch then goes by the clock).
 */
class WatchTitlesHiddenWordTest {
    private val order = WatchReadAloudOrder(sessionOrder = 5L shl 40, sessionId = -3L, sequence = 0L)

    @Test fun bothFormsComeBackAsSent() {
        assertEquals(WatchTitlesHiddenWord(1_700_000_000_000L, null), decodeWatchTitlesHiddenPayload("1700000000000".encodeToByteArray()))
        val ordered = encodeWatchTitlesHiddenPayload(1_700_000_000_000L, order)
        assertEquals(WatchTitlesHiddenWord(1_700_000_000_000L, order), decodeWatchTitlesHiddenPayload(ordered))
        // The decimal form is what an older watch reads: a number within its limit.
        val decimal = encodeWatchTitlesHiddenPayload(1_700_000_000_000L, null)
        assertEquals(1_700_000_000_000L, decimal.decodeToString().toLongOrNull())
        assertTrue(decimal.size <= WATCH_TITLES_HIDDEN_MAX_BYTES)
    }

    @Test fun aFormThatIsNeitherIsDroppedAndAnOrderThatCannotBeComparedIsNone() {
        for (bad in listOf("", "abc", "1;2", "1;2;3", "1;2;3;4;5", "1;x;3;4", "1" + "0".repeat(WATCH_TITLES_HIDDEN_ORDERED_MAX_BYTES))) {
            assertNull(decodeWatchTitlesHiddenPayload(bad.encodeToByteArray()), bad)
        }
        // No place for the process, no session, or no sequence: the word stands, with no order.
        for (noOrder in listOf("10;0;3;4", "10;5;0;4", "10;5;3;-1")) {
            assertEquals(WatchTitlesHiddenWord(10L, null), decodeWatchTitlesHiddenPayload(noOrder.encodeToByteArray()), noOrder)
        }
    }

    @Test fun aSnapshotsPlaceNeedsAllThreePartsAndAnOlderWatchSkipsIt() {
        val base = WatchSnapshot(1_000L, emptyList(), emptyList(), emptyList(), 0, 0)
        assertNull(base.madeOrder)
        assertNull(base.copy(sessionId = 3L, sequence = 1L).madeOrder)
        assertNull(base.copy(sessionOrder = 9L, sequence = 1L).madeOrder)
        assertEquals(WatchReadAloudOrder(9L, 3L, 1L), base.copy(sessionId = 3L, sequence = 1L, sessionOrder = 9L).madeOrder)
        val json = Json { ignoreUnknownKeys = true }
        val encoded = json.encodeToString(WatchSnapshot.serializer(), base.copy(sessionId = 3L, sequence = 1L, sessionOrder = 9L))
        val received = json.decodeFromString(Phase10Snapshot.serializer(), encoded)
        assertTrue(received.phase10ShapeIsValid(), "the Phase 10 watch would drop it")
    }
}
