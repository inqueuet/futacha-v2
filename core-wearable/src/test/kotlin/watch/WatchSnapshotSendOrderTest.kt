package com.valoser.futacha.shared.watch

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 12-7 (a): the snapshot carries its send order (sessionId + sequence, the read-aloud update's shape). Within one phone
 * process the watch orders by it and not by either clock; across processes, or without the mark, it compares
 * generatedAtMillis as before.
 */
class WatchSnapshotSendOrderTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val phoneNow = 1_800_000_000_000L
    private val tenMinutes = 10 * 60_000L

    private fun snapshot(generatedAt: Long, sessionId: Long = 0L, sequence: Long = 0L) = WatchSnapshot(
        generatedAtMillis = generatedAt,
        boards = emptyList(),
        threads = emptyList(),
        watchWords = emptyList(),
        unreadTotal = 0,
        watchMatchTotal = 0,
        sessionId = sessionId,
        sequence = sequence
    )

    @Test
    fun withinOneSessionTheSequenceDecidesWhateverThePhoneClockSaid() {
        val stored = snapshot(phoneNow, sessionId = 7L, sequence = 5L)
        for (tolerate in listOf(false, true)) {
            // Sent later, after the phone clock was set back a minute: taken.
            assertTrue(shouldAcceptWatchSnapshot(stored, snapshot(phoneNow - 60_000L, 7L, 6L), phoneNow, tolerateIncomingClockSkew = tolerate))
            // Sent earlier, dated later (the phone clock was ahead then): refused.
            assertFalse(shouldAcceptWatchSnapshot(stored, snapshot(phoneNow + 60_000L, 7L, 4L), phoneNow, tolerateIncomingClockSkew = tolerate))
            // The same snapshot delivered again is still taken (it is then acknowledged as already current).
            assertTrue(shouldAcceptWatchSnapshot(stored, stored, phoneNow, tolerateIncomingClockSkew = tolerate))
        }
    }

    /** Audit 04: an uncalibrated watch minutes behind must not take an older snapshot that arrives late. */
    @Test
    fun anUncalibratedWatchMinutesBehindRefusesAnOlderSnapshotOfTheSameSession() {
        val watchNow = phoneNow - tenMinutes
        val stored = snapshot(phoneNow, sessionId = 7L, sequence = 5L)
        assertFalse(shouldAcceptWatchSnapshot(stored, snapshot(phoneNow - 1L, 7L, 4L), watchNow, tolerateIncomingClockSkew = true))
        assertTrue(shouldAcceptWatchSnapshot(stored, snapshot(phoneNow + 1L, 7L, 6L), watchNow, tolerateIncomingClockSkew = true))
        // Even when the stored date looks broken (more than a day ahead), an older one of the same session stays out.
        val broken = snapshot(watchNow + WATCH_SNAPSHOT_UNCALIBRATED_MAX_SKEW_MILLIS + 1L, 7L, 5L)
        assertFalse(shouldAcceptWatchSnapshot(broken, snapshot(phoneNow, 7L, 4L), watchNow, tolerateIncomingClockSkew = true))
        assertTrue(shouldAcceptWatchSnapshot(broken, snapshot(phoneNow, 7L, 6L), watchNow, tolerateIncomingClockSkew = true))
    }

    @Test
    fun theIncomingSnapshotIsStillCheckedAgainstTheClockAsBefore() {
        val stored = snapshot(phoneNow, sessionId = 7L, sequence = 5L)
        val farAhead = snapshot(phoneNow + WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS + 1L, 7L, 6L)
        assertFalse(shouldAcceptWatchSnapshot(stored, farAhead, phoneNow))
        assertTrue(shouldAcceptWatchSnapshot(stored, farAhead, phoneNow, tolerateIncomingClockSkew = true))
        assertFalse(shouldAcceptWatchSnapshot(stored, snapshot(0L, 7L, 6L), phoneNow, tolerateIncomingClockSkew = true))
    }

    @Test
    fun aNewSessionOrAMissingMarkFallsBackToTheTimeComparison() {
        val stored = snapshot(phoneNow, sessionId = 7L, sequence = 5L)
        val incomings = listOf(
            snapshot(phoneNow - 1L, sessionId = 8L, sequence = 9L), // the phone process was recreated
            snapshot(phoneNow - 1L), // an older phone
            snapshot(phoneNow - 1L, sessionId = 7L), // a half mark is no mark
            snapshot(phoneNow - 1L, sequence = 9L)
        )
        for (incoming in incomings) {
            for (tolerate in listOf(false, true)) {
                assertFalse(shouldAcceptWatchSnapshot(stored, incoming, phoneNow, tolerateIncomingClockSkew = tolerate), "$incoming")
                assertEquals(
                    shouldAcceptWatchSnapshot(stored.generatedAtMillis, incoming.generatedAtMillis, phoneNow, tolerateIncomingClockSkew = tolerate),
                    shouldAcceptWatchSnapshot(stored, incoming, phoneNow, tolerateIncomingClockSkew = tolerate)
                )
                val newer = incoming.copy(generatedAtMillis = phoneNow + 1L)
                assertTrue(shouldAcceptWatchSnapshot(stored, newer, phoneNow, tolerateIncomingClockSkew = tolerate), "$newer")
            }
        }
        // A stored snapshot without the mark (from an older phone, or saved by an older watch) is compared by time too.
        val unmarked = snapshot(phoneNow)
        assertFalse(shouldAcceptWatchSnapshot(unmarked, snapshot(phoneNow - 1L, 7L, 9L), phoneNow))
        assertTrue(shouldAcceptWatchSnapshot(unmarked, snapshot(phoneNow + 1L, 7L, 1L), phoneNow))
        assertTrue(shouldAcceptWatchSnapshot(null, snapshot(phoneNow, 7L, 1L), phoneNow))
    }

    @Test
    fun aSnapshotWithoutTheMarkKeepsTheReleasedJsonAndAMarkedOneRoundTrips() {
        val encoded = json.encodeToString(WatchSnapshot.serializer(), snapshot(phoneNow))
        assertFalse("sessionId" in encoded)
        assertFalse("sequence" in encoded)
        val marked = json.encodeToString(WatchSnapshot.serializer(), snapshot(phoneNow, 7L, 5L))
        assertTrue("\"sessionId\":7" in marked)
        assertTrue("\"sequence\":5" in marked)
        assertEquals(snapshot(phoneNow, 7L, 5L), decodeWatchSnapshotTolerant(json, marked))
        assertTrue(snapshot(phoneNow, 7L, 5L).hasValidTransportShape())
    }
}
