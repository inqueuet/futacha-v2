package com.valoser.futacha.shared.watch

import com.valoser.futacha.shared.watch.v10.hasValidTransportShape as phase10ShapeIsValid
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.watch.v10.WatchAlert as Phase10Alert
import com.valoser.futacha.shared.watch.v10.WatchAlertMatch as Phase10AlertMatch
import com.valoser.futacha.shared.watch.v10.WatchBoard as Phase10Board
import com.valoser.futacha.shared.watch.v10.WatchCommand as Phase10Command
import com.valoser.futacha.shared.watch.v10.WatchCommandType as Phase10CommandType
import com.valoser.futacha.shared.watch.v10.WatchPostPreview as Phase10Preview
import com.valoser.futacha.shared.watch.v10.WatchReadAloudPlaybackState as Phase10PlaybackState
import com.valoser.futacha.shared.watch.v10.WatchReadAloudStatus as Phase10Status
import com.valoser.futacha.shared.watch.v10.WatchReadAloudStatusUpdate as Phase10StatusUpdate
import com.valoser.futacha.shared.watch.v10.WatchSnapshot as Phase10Snapshot
import com.valoser.futacha.shared.watch.v10.WatchThreadSummary as Phase10Thread

/**
 * Audit D11: a released phone and watch are updated separately. The emulators cannot pair (no Play services, and a
 * companion app needs an interactive Google sign-in), so the pairs are checked on what crosses the Data Layer: what
 * this phone sends, as the Phase 10 watch (9aab95a, frozen in [com.valoser.futacha.shared.watch.v10]) decodes and
 * shape-checks it, and what a Phase 10 phone sends, as this watch decodes it. The paths and keys are frozen, so the
 * payloads are the only thing that can differ.
 */
class WatchCrossVersionTest {
    /** Every sender and receiver in both versions uses this configuration. */
    private val json = Json { ignoreUnknownKeys = true }

    private fun status(updatedAt: Long) = WatchReadAloudStatus(
        boardId = "may-b", boardUrl = "https://may.2chan.net/b/", threadId = "1",
        state = WatchReadAloudPlaybackState.Speaking, postId = "5", currentIndex = 3, totalPosts = 9,
        updatedAtMillis = updatedAt
    )

    private fun thread(i: Int, newReplies: Int, match: Boolean) = WatchThreadSummary(
        threadId = "$i", boardId = "may-b", boardName = "may/b", boardUrl = "https://may.2chan.net/b/",
        title = "スレ$i 😀", thumbnailUrl = "https://may.2chan.net/b/thumb/${i}s.jpg",
        replyCount = 100 + i, previousReplyCount = 100 + i - newReplies, newReplyCount = newReplies,
        lastVisitedEpochMillis = 1_700_000_000_000L, isWatchWordMatch = match,
        previewPosts = List(5) { WatchPostPreview("${i}0$it", "本文".repeat(400), "12:00") },
        readAloudStatus = if (i == 0) status(1_700_000_000_500L) else null
    )

    /** What this phone sends: the snapshot without the fields no watch shows, then fitted into the payload. */
    private fun sentByThisPhone(): Pair<WatchSnapshot, String> {
        val threads = List(20) { thread(it, newReplies = it, match = it % 3 == 0) }
        val built = WatchSnapshot(
            generatedAtMillis = 1_700_000_001_000L,
            boards = List(80) { WatchBoard("b$it", "板$it", "二次元", "https://may.2chan.net/b$it/", it < 3) },
            threads = threads,
            watchWords = List(50) { "ワード$it" },
            unreadTotal = watchUnreadTotal(threads),
            watchMatchTotal = threads.count { it.isWatchWordMatch }
        )
        val fitted = fitWatchSnapshotWithinPayload(built.withoutFieldsTheWatchDoesNotShow(), 95 * 1024) {
            json.encodeToString(WatchSnapshot.serializer(), it)
        }!!
        return fitted.snapshot to fitted.encoded
    }

    @Test
    fun aPhase10WatchTakesTheSnapshotThisPhoneSends() {
        val (sent, encoded) = sentByThisPhone()
        assertTrue(encoded.encodeToByteArray().size <= 95 * 1024)

        val received = json.decodeFromString(Phase10Snapshot.serializer(), encoded)

        assertTrue(received.phase10ShapeIsValid(), "the Phase 10 watch would drop it")
        assertEquals(sent.generatedAtMillis, received.generatedAtMillis)
        assertEquals(sent.threads.map { it.threadId }, received.threads.map { it.threadId })
        assertEquals(sent.unreadTotal, received.unreadTotal)
        assertEquals(sent.watchMatchTotal, received.watchMatchTotal)
        assertEquals(emptyList(), received.watchWords)
        assertTrue(received.threads.all { it.thumbnailUrl == null })
        assertEquals(sent.threads.first().readAloudStatus?.postId, received.threads.first().readAloudStatus?.postId)
    }

    /** 12-7 (a), old watch × new phone: the send order is two keys the Phase 10 watch skips; nothing else changes. */
    @Test
    fun aPhase10WatchTakesASnapshotThatCarriesTheSendOrder() {
        val (sent, _) = sentByThisPhone()
        val marked = sent.copy(sessionId = 0x7fff_0000_1234L, sequence = 41L)
        val encoded = json.encodeToString(WatchSnapshot.serializer(), marked)
        assertTrue(encoded.contains("\"sessionId\":") && encoded.contains("\"sequence\":41"))

        val received = json.decodeFromString(Phase10Snapshot.serializer(), encoded)

        assertTrue(received.phase10ShapeIsValid(), "the Phase 10 watch would drop it")
        assertEquals(json.decodeFromString(Phase10Snapshot.serializer(), json.encodeToString(WatchSnapshot.serializer(), sent)), received)
        assertEquals(marked.generatedAtMillis, received.generatedAtMillis)
    }

    /**
     * 12-7 (a), new watch × old phone: a Phase 10 phone sends no send order, so this watch orders its snapshots by
     * generatedAtMillis as before, also against a stored snapshot that has the mark (the phone app was downgraded).
     */
    @Test
    fun thisWatchOrdersAPhase10PhonesSnapshotsByTimeAsBefore() {
        fun fromPhase10Phone(generatedAt: Long): WatchSnapshot = json.decodeFromString(
            WatchSnapshot.serializer(),
            json.encodeToString(Phase10Snapshot.serializer(), Phase10Snapshot(generatedAt, emptyList(), emptyList(), emptyList(), 0, 0))
        )
        val phoneNow = 1_800_000_000_000L
        val stored = fromPhase10Phone(phoneNow)
        assertEquals(0L, stored.sessionId)
        assertEquals(0L, stored.sequence)
        assertTrue(stored.hasValidTransportShape())
        for (tolerate in listOf(false, true)) {
            assertFalse(shouldAcceptWatchSnapshot(stored, fromPhase10Phone(phoneNow - 1L), phoneNow, tolerateIncomingClockSkew = tolerate))
            assertTrue(shouldAcceptWatchSnapshot(stored, fromPhase10Phone(phoneNow + 1L), phoneNow, tolerateIncomingClockSkew = tolerate))
            val markedStored = stored.copy(sessionId = 7L, sequence = 99L)
            assertFalse(shouldAcceptWatchSnapshot(markedStored, fromPhase10Phone(phoneNow - 1L), phoneNow, tolerateIncomingClockSkew = tolerate))
            assertTrue(shouldAcceptWatchSnapshot(markedStored, fromPhase10Phone(phoneNow + 1L), phoneNow, tolerateIncomingClockSkew = tolerate))
        }
        // Audit 04 with an older phone: an uncalibrated watch ten minutes behind still refuses an older late snapshot.
        val watchNow = phoneNow - 10 * 60_000L
        assertFalse(shouldAcceptWatchSnapshot(stored, fromPhase10Phone(phoneNow - 1L), watchNow, tolerateIncomingClockSkew = true))
        assertTrue(shouldAcceptWatchSnapshot(stored, fromPhase10Phone(phoneNow + 1L), watchNow, tolerateIncomingClockSkew = true))
    }

    @Test
    fun aPhase10WatchTakesTheAlertThisPhoneSendsAndIgnoresTheTotal() {
        val detected = WatchAlert(
            detectedAtMillis = 1_700_000_002_000L,
            matches = List(60) { WatchAlertMatch("$it", "may-b", "may/b".repeat(10), "https://may.2chan.net/b/", "スレ".repeat(80), it) }
        )
        val fitted = fitWatchAlertWithinPayload(detected, 8 * 1024) {
            json.encodeToString(WatchAlert.serializer(), it).encodeToByteArray().size
        }!!.copy(totalMatches = detected.matches.size, madeOrder = WatchReadAloudOrder(7_000L, 41L, 9L))

        val received = json.decodeFromString(Phase10Alert.serializer(), json.encodeToString(WatchAlert.serializer(), fitted))

        assertEquals(fitted.detectedAtMillis, received.detectedAtMillis)
        assertEquals(fitted.matches.map { it.threadId }, received.matches.map { it.threadId })
        assertEquals(fitted.matches.map { it.title }, received.matches.map { it.title })
    }

    @Test
    fun thisWatchTakesWhatAPhase10PhoneSends() {
        val threads = listOf(
            Phase10Thread(
                "1", "may-b", "may/b", "https://may.2chan.net/b/", "スレ", "https://may.2chan.net/b/thumb/1s.jpg",
                42, 40, 2, 1_699_999_999_000L, true, listOf(Phase10Preview("2", "本文", null)),
                Phase10Status("may-b", "https://may.2chan.net/b/", "1", Phase10PlaybackState.Paused, "2", 1, 42, 5L)
            )
        )
        val oldSnapshot = Phase10Snapshot(
            1_700_000_000_000L, listOf(Phase10Board("may-b", "may/b", "二次元", "https://may.2chan.net/b/", true)),
            threads, listOf("ワード"), unreadTotal = 2, watchMatchTotal = 1
        )

        val snapshot = json.decodeFromString(WatchSnapshot.serializer(), json.encodeToString(Phase10Snapshot.serializer(), oldSnapshot))
        assertTrue(snapshot.hasValidTransportShape())
        assertTrue(shouldAcceptWatchSnapshot(null, snapshot.generatedAtMillis, nowMillis = 1_700_000_000_500L))
        assertEquals(listOf("ワード"), snapshot.watchWords)
        assertEquals(WatchReadAloudPlaybackState.Paused, snapshot.threads.single().readAloudStatus?.state)
        // An older phone tells no read count apart: the watch counts as it did with it.
        assertNull(snapshot.threads.single().phoneReadCount)

        val alert = json.decodeFromString(
            WatchAlert.serializer(),
            json.encodeToString(Phase10Alert.serializer(), Phase10Alert(9L, listOf(Phase10AlertMatch("1", "may-b", "may/b", "u", "t", 3))))
        )
        assertNull(alert.totalMatches)
        // An older phone places no alert among its snapshots: the watch goes by the clock as before.
        assertNull(alert.madeOrder)
        assertEquals(listOf("1"), alert.matches.map { it.threadId })

        val update = json.decodeFromString(
            WatchReadAloudStatusUpdate.serializer(),
            json.encodeToString(Phase10StatusUpdate.serializer(), Phase10StatusUpdate(null, 7L, sessionId = 3L, sequence = 4L))
        )
        assertEquals(WatchReadAloudStatusUpdate(null, 7L, 3L, 4L), update)
    }

    /**
     * The phone's read count crosses both ways: a watch of 269 and of Phase 10 skips it and reads the counts it knew,
     * unchanged; this watch reads it back.
     */
    @Test
    fun thePhonesReadCountCrossesBothWays() {
        val (sent, _) = sentByThisPhone()
        val withRead = sent.copy(threads = sent.threads.map { it.copy(phoneReadCount = it.replyCount - it.newReplyCount - 1) })
        val encoded = json.encodeToString(WatchSnapshot.serializer(), withRead)
        val byPhase10 = json.decodeFromString(Phase10Snapshot.serializer(), encoded)
        assertTrue(byPhase10.phase10ShapeIsValid())
        assertEquals(withRead.threads.map { it.previousReplyCount }, byPhase10.threads.map { it.previousReplyCount })
        assertEquals(withRead.threads.map { it.newReplyCount }, byPhase10.threads.map { it.newReplyCount })
        val by269 = json.decodeFromString(com.valoser.futacha.shared.watch.v269.WatchSnapshot.serializer(), encoded)
        assertEquals(withRead.threads.map { it.threadId }, by269.threads.map { it.threadId })
        val back = json.decodeFromString(WatchSnapshot.serializer(), encoded)
        assertTrue(back.hasValidTransportShape())
        assertEquals(withRead.threads.map { it.phoneReadCount }, back.threads.map { it.phoneReadCount })
        assertFalse(back.copy(threads = back.threads.map { it.copy(phoneReadCount = -1) }).hasValidTransportShape())
    }

    /**
     * The read-aloud order (the process's place, and the order a snapshot's statuses are as new as) crosses both ways:
     * a watch of 269 reads this phone's update and snapshot (it skips the new fields), and this watch reads a 269 phone's
     * update with no place, so it orders it as before (no order to compare without a clock).
     */
    @Test
    fun theReadAloudOrderCrossesBothWays() {
        val sent = WatchReadAloudStatusUpdate(null, 7L, sessionId = 3L, sequence = 4L, sessionOrder = 9L)
        val byOldWatch = json.decodeFromString(
            com.valoser.futacha.shared.watch.v269.WatchReadAloudStatusUpdate.serializer(),
            json.encodeToString(WatchReadAloudStatusUpdate.serializer(), sent)
        )
        assertEquals(com.valoser.futacha.shared.watch.v269.WatchReadAloudStatusUpdate(null, 7L, 3L, 4L), byOldWatch)
        val (snapshot, _) = sentByThisPhone()
        val stamped = snapshot.copy(readAloudOrder = WatchReadAloudOrder(9L, 3L, 4L))
        val oldWatchSnapshot = json.decodeFromString(
            com.valoser.futacha.shared.watch.v269.WatchSnapshot.serializer(),
            json.encodeToString(WatchSnapshot.serializer(), stamped)
        )
        assertEquals(stamped.generatedAtMillis, oldWatchSnapshot.generatedAtMillis)

        val fromOldPhone = json.decodeFromString(
            WatchReadAloudStatusUpdate.serializer(),
            json.encodeToString(
                com.valoser.futacha.shared.watch.v269.WatchReadAloudStatusUpdate.serializer(),
                com.valoser.futacha.shared.watch.v269.WatchReadAloudStatusUpdate(null, 7L, 3L, 4L)
            )
        )
        assertEquals(0L, fromOldPhone.sessionOrder)
        assertNull(fromOldPhone.order)
        assertNull(json.decodeFromString(WatchSnapshot.serializer(), json.encodeToString(WatchSnapshot.serializer(), snapshot)).readAloudOrder)
        // Without a place on either side, two orders are not compared (the clock decides, as before).
        assertNull(WatchReadAloudOrder(0L, 3L, 4L).compareWithoutClock(WatchReadAloudOrder(9L, 3L, 1L)))
        assertNull(WatchReadAloudOrder(9L, 3L, 4L).compareWithoutClock(WatchReadAloudOrder(9L, 5L, 1L)))
        assertTrue(WatchReadAloudOrder(10L, 3L, 1L).compareWithoutClock(WatchReadAloudOrder(9L, 5L, 99L))!! > 0)
    }

    @Test
    fun commandsCrossInBothDirections() {
        for (type in WatchCommandType.entries.filter { it.readByEveryPhone }) {
            val sent = WatchCommand(type, "may-b", "https://may.2chan.net/b/", "1", "c-$type", WATCH_PROTOCOL_VERSION)
            val old = json.decodeFromString(Phase10Command.serializer(), json.encodeToString(WatchCommand.serializer(), sent))
            assertEquals(type.name, old.type.name)
            assertEquals(sent.commandId, old.commandId)

            val back = json.decodeFromString(WatchCommand.serializer(), json.encodeToString(Phase10Command.serializer(), old))
            assertEquals(sent, back)
        }
        assertEquals(WatchCommandType.entries.filter { it.readByEveryPhone }.map { it.name }, Phase10CommandType.entries.map { it.name })
    }
}
