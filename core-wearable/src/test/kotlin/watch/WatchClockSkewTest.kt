package com.valoser.futacha.shared.watch

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A watch clock minutes off the phone's must not reject or age out the phone's data for good. */
class WatchClockSkewTest {
    private val phoneNow = 1_800_000_000_000L
    private val tenMinutes = 10 * 60_000L

    @Test
    fun snapshotFromAPhoneTenMinutesAheadIsAcceptedWhenTheWatchClockIsNotCalibrated() {
        val watchNow = phoneNow - tenMinutes
        // Strict mode (a trusted clock) keeps rejecting a snapshot dated far in the future.
        assertFalse(shouldAcceptWatchSnapshot(null, phoneNow, watchNow))
        assertTrue(shouldAcceptWatchSnapshot(null, phoneNow, watchNow, tolerateIncomingClockSkew = true))
        // Ordering still applies against the stored snapshot (here also from the phone's clock).
        assertTrue(shouldAcceptWatchSnapshot(phoneNow, phoneNow + 1_000L, watchNow, tolerateIncomingClockSkew = true))
        assertTrue(shouldAcceptWatchSnapshot(phoneNow, phoneNow, watchNow, tolerateIncomingClockSkew = true))
    }

    @Test
    fun uncalibratedWatchStillRecoversFromAPoisonedStoredSnapshot() {
        val watchNow = phoneNow
        val poisoned = Long.MAX_VALUE
        assertTrue(shouldAcceptWatchSnapshot(poisoned, phoneNow, watchNow, tolerateIncomingClockSkew = true))
        // An older snapshot is refused while the stored one is plausible.
        assertFalse(shouldAcceptWatchSnapshot(phoneNow, phoneNow - 1L, watchNow, tolerateIncomingClockSkew = true))
        assertFalse(shouldAcceptWatchSnapshot(null, 0L, watchNow, tolerateIncomingClockSkew = true))
    }

    // Audit 04: a watch more than five minutes behind found the stored snapshot "from the future" every time and
    // took an older one that arrived late from the same phone.
    @Test
    fun anUncalibratedWatchMinutesBehindStillRefusesAnOlderSnapshot() {
        val watchNow = phoneNow - tenMinutes
        assertFalse(shouldAcceptWatchSnapshot(phoneNow, phoneNow - 1L, watchNow, tolerateIncomingClockSkew = true))
        assertTrue(shouldAcceptWatchSnapshot(phoneNow, phoneNow + 1L, watchNow, tolerateIncomingClockSkew = true))
        // A stored date more than a day ahead is still taken as broken and replaced.
        val broken = watchNow + WATCH_SNAPSHOT_UNCALIBRATED_MAX_SKEW_MILLIS + 1L
        assertTrue(shouldAcceptWatchSnapshot(broken, phoneNow, watchNow, tolerateIncomingClockSkew = true))
    }

    @Test
    fun clockOffsetIsEstimatedFromTheRoundTrip() {
        val watchSent = phoneNow - tenMinutes
        // 2 s round trip: the phone read its clock after 1 s.
        val offset = estimateWatchClockOffsetMillis(
            watchSentAtMillis = watchSent,
            watchReceivedAtMillis = watchSent + 2_000L,
            phoneNowMillis = phoneNow
        )
        assertEquals(tenMinutes - 1_000L, offset)

        // Watch ahead of the phone gives a negative offset.
        assertEquals(
            -tenMinutes,
            estimateWatchClockOffsetMillis(
                watchSentAtMillis = phoneNow + tenMinutes,
                watchReceivedAtMillis = phoneNow + tenMinutes,
                phoneNowMillis = phoneNow
            )
        )
    }

    @Test
    fun slowOrUnechoedRoundTripsAreNotTrusted() {
        val watchSent = phoneNow
        // A request that sat in a queue for minutes would teach a wildly wrong offset.
        assertNull(estimateWatchClockOffsetMillis(watchSent, watchSent + WATCH_CLOCK_MAX_ROUND_TRIP_MILLIS + 1L, phoneNow))
        assertNull(estimateWatchClockOffsetMillis(watchSent, watchSent - 1L, phoneNow))
        assertNull(estimateWatchClockOffsetMillis(0L, watchSent, phoneNow))
        assertNull(estimateWatchClockOffsetMillis(watchSent, watchSent, 0L))
        assertEquals(0L, estimateWatchClockOffsetMillis(watchSent, watchSent, phoneNow))
    }

    private val learned = WatchClockReading(wallMillis = 1_700_000_000_000L, elapsedMillis = 50_000_000L, bootCount = 7)

    /** The clocks [elapsed] after [learned], the wall clock moved by [jump] on top, on boot [boot]. */
    private fun later(elapsed: Long, jump: Long = 0L, boot: Int? = 7) =
        WatchClockReading(learned.wallMillis + elapsed + jump, learned.elapsedMillis + elapsed, boot)

    @Test
    fun learnedOffsetExpiresByTheTimeSinceBoot() {
        assertEquals(60_000L, resolveWatchClockOffsetMillis(60_000L, learned, later(1_000L)))
        assertEquals(60_000L, resolveWatchClockOffsetMillis(60_000L, learned, later(WATCH_CLOCK_OFFSET_MAX_AGE_MILLIS)))
        assertNull(resolveWatchClockOffsetMillis(60_000L, learned, later(WATCH_CLOCK_OFFSET_MAX_AGE_MILLIS + 1L)))
        assertNull(resolveWatchClockOffsetMillis(null, learned, later(0L)))
        assertNull(resolveWatchClockOffsetMillis(60_000L, learned.copy(wallMillis = 0L), later(0L)))
    }

    @Test
    fun aClockSetRightOrWrongInEitherDirectionMakesTheOffsetRelearned() {
        val fiveMinutes = 5 * 60_000L
        // The watch was 5 minutes slow and learned +5 minutes; then its own clock was set right (+5 minutes).
        assertNull(resolveWatchClockOffsetMillis(fiveMinutes, learned, later(60_000L, jump = fiveMinutes)))
        assertNull(resolveWatchClockOffsetMillis(fiveMinutes, learned, later(60_000L, jump = -fiveMinutes)))
        // Small corrections (a network time sync) keep it, up to the tolerance both ways.
        assertEquals(fiveMinutes, resolveWatchClockOffsetMillis(fiveMinutes, learned, later(60_000L, jump = WATCH_CLOCK_JUMP_TOLERANCE_MILLIS)))
        assertEquals(fiveMinutes, resolveWatchClockOffsetMillis(fiveMinutes, learned, later(60_000L, jump = -WATCH_CLOCK_JUMP_TOLERANCE_MILLIS)))
        assertNull(resolveWatchClockOffsetMillis(fiveMinutes, learned, later(60_000L, jump = WATCH_CLOCK_JUMP_TOLERANCE_MILLIS + 1L)))
        // The wall clock set back before the sample: the time since boot still moved on.
        assertNull(resolveWatchClockOffsetMillis(fiveMinutes, learned, later(1_000L, jump = -2_000L - WATCH_CLOCK_JUMP_TOLERANCE_MILLIS)))
    }

    @Test
    fun aTimeZoneChangeKeepsTheOffsetBecauseTheWallClockIsUtc() {
        // A time zone change moves no UTC millisecond: the reading after it is an ordinary later reading.
        assertEquals(30_000L, resolveWatchClockOffsetMillis(30_000L, learned, later(3 * 60 * 60_000L)))
    }

    @Test
    fun aRebootOrARecordWithoutTheTimeSinceBootIsNotTrusted() {
        assertNull(resolveWatchClockOffsetMillis(30_000L, learned, later(60_000L, boot = 8)))
        // After a reboot the time since boot starts again: behind the sample's even when the boot count is unknown.
        assertNull(resolveWatchClockOffsetMillis(30_000L, learned, WatchClockReading(learned.wallMillis + 60_000L, 1_000L, null)))
        // An unknown boot count alone is no reason to distrust: the two clocks still say it is the same boot.
        assertEquals(30_000L, resolveWatchClockOffsetMillis(30_000L, learned.copy(bootCount = null), later(60_000L, boot = 7)))
        // A record from before this check has no time since boot.
        assertNull(resolveWatchClockOffsetMillis(30_000L, null, later(60_000L)))
    }

    @Test
    fun snapshotFreshnessToleratesSmallSkewAndNamesALargeOne() {
        val now = phoneNow
        assertEquals(WatchSnapshotFreshness.Fresh, classifyWatchSnapshotFreshness(now - 1_000L, now))
        // The watch clock a few seconds behind: it used to read "同期古い".
        assertEquals(WatchSnapshotFreshness.Fresh, classifyWatchSnapshotFreshness(now + 5_000L, now))
        assertEquals(
            WatchSnapshotFreshness.Fresh,
            classifyWatchSnapshotFreshness(now + WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS, now)
        )
        assertEquals(
            WatchSnapshotFreshness.ClockSkew,
            classifyWatchSnapshotFreshness(now + WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS + 1L, now)
        )
        assertEquals(
            WatchSnapshotFreshness.Fresh,
            classifyWatchSnapshotFreshness(now - WATCH_SNAPSHOT_STALE_AGE_MILLIS, now)
        )
        assertEquals(
            WatchSnapshotFreshness.Stale,
            classifyWatchSnapshotFreshness(now - WATCH_SNAPSHOT_STALE_AGE_MILLIS - 1L, now)
        )
        assertEquals(WatchSnapshotFreshness.Stale, classifyWatchSnapshotFreshness(0L, now))
    }

    @Test
    fun readAloudStatusFreshnessToleratesSmallSkew() {
        val now = phoneNow
        assertTrue(isWatchReadAloudStatusFreshOnWatch(now - 1_000L, now))
        assertTrue(isWatchReadAloudStatusFreshOnWatch(now + 10_000L, now))
        assertFalse(isWatchReadAloudStatusFreshOnWatch(now + WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS + 1L, now))
        assertTrue(isWatchReadAloudStatusFreshOnWatch(now - WATCH_READ_ALOUD_STATUS_MAX_AGE_MILLIS, now))
        assertFalse(isWatchReadAloudStatusFreshOnWatch(now - WATCH_READ_ALOUD_STATUS_MAX_AGE_MILLIS - 1L, now))
        assertFalse(isWatchReadAloudStatusFreshOnWatch(0L, now))
    }

    @Test
    fun clockRequestPayloadRoundTripsAndOlderBuildsSendNothing() {
        assertEquals(phoneNow, decodeWatchClockRequestPayload(encodeWatchClockRequestPayload(phoneNow)))
        assertEquals(0L, decodeWatchClockRequestPayload(ByteArray(0)))
        assertEquals(0L, decodeWatchClockRequestPayload("abc".encodeToByteArray()))
        assertEquals(0L, decodeWatchClockRequestPayload("-5".encodeToByteArray()))
        assertEquals(0L, decodeWatchClockRequestPayload(ByteArray(64) { '1'.code.toByte() }))
        assertContentEquals("1800000000000;2".encodeToByteArray(), encodeWatchClockRequestPayload(phoneNow))
        // An older watch sends only the clock (or nothing): version 1.
        assertEquals(phoneNow, decodeWatchClockRequestPayload("1800000000000".encodeToByteArray()))
        assertEquals(1, decodeWatchClockRequestProtocolVersion("1800000000000".encodeToByteArray()))
        assertEquals(1, decodeWatchClockRequestProtocolVersion(ByteArray(0)))
        assertEquals(2, decodeWatchClockRequestProtocolVersion(encodeWatchClockRequestPayload(phoneNow)))
    }

    @Test
    fun phoneStatusDecodesWithoutTheOptionalFields() {
        val json = Json { ignoreUnknownKeys = true }
        val minimal = json.decodeFromString(WatchPhoneStatus.serializer(), """{"phoneNowMillis":5}""")
        assertEquals(5L, minimal.phoneNowMillis)
        assertEquals(0L, minimal.watchSentAtMillis)
        assertTrue(minimal.isSupported)
        val full = json.decodeFromString(
            WatchPhoneStatus.serializer(),
            """{"phoneNowMillis":5,"watchSentAtMillis":4,"isSupported":false,"future":1}"""
        )
        assertFalse(full.isSupported)
        assertEquals(4L, full.watchSentAtMillis)
    }
}
