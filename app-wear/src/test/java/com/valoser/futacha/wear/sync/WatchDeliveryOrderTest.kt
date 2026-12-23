package com.valoser.futacha.wear.sync

import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the watch takes from the phone, and in which order: the phone mode across a phone clock set back, the phone's
 * protocol version only with a snapshot the store took, an ACK that cannot stop the listener, and the boot count read
 * again after a failure.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchDeliveryOrderTest {
    /**
     * Snapshot at phone time 10,000, then the phone's clock goes back: its "not served" answers a later request at phone
     * time 5,000, and the next snapshot, at 5,100, says it serves again. Before, the decision kept 10,000 and refused it.
     */
    @Test fun aPhoneClockSetBackDoesNotKeepNotServedAfterTheNextSnapshot() {
        val order = PhoneModeOrder()
        assertTrue(order.snapshot(10_000, watchNowMillis = 100))
        assertTrue(order.status(supported = false, phoneNowMillis = 5_000, answersRequestSentAtWatchMillis = 150, watchNowMillis = 200))
        assertTrue(order.unsupported)
        assertTrue(order.snapshot(5_100, watchNowMillis = 300))
        assertFalse(order.unsupported)
        // A snapshot made before that answer (on the new clock) still does not undo it.
        assertTrue(order.status(supported = false, phoneNowMillis = 5_200, answersRequestSentAtWatchMillis = 0, watchNowMillis = 400))
        assertFalse(order.snapshot(5_150, watchNowMillis = 500))
        assertTrue(order.unsupported)
    }

    @Test fun theVersionIsRecordedOnlyWithASnapshotTheStoreTookAndOnlyAfterIt() = runBlocking {
        val recorded = mutableListOf<Triple<Int, String?, Set<String>?>>()
        val events = mutableListOf<String>()
        val record: (Int, String?, Set<String>?) -> Unit = { v, s, c -> events += "record"; recorded += Triple(v, s, c) }

        val refused = takeSnapshotItem(3, "phone", save = { events += "save"; false }, connectedNodes = { setOf("phone") }, record = record)
        assertFalse(refused)
        assertEquals(emptyList<Triple<Int, String?, Set<String>?>>(), recorded)

        events.clear()
        val taken = takeSnapshotItem(3, "phone", save = { events += "save"; true }, connectedNodes = { setOf("phone") }, record = record)
        assertTrue(taken)
        assertEquals(listOf("save", "record"), events)
        assertEquals(listOf(Triple(3, "phone", setOf("phone"))), recorded)
    }

    /** With the real record: a taken snapshot from a phone replaced since (not connected) never counts as fresh. */
    @Test fun aTakenSnapshotFromAPhoneNotConnectedIsNotAFreshVersion() = runBlocking {
        WatchPhoneModeStore.recordPhoneProtocolVersion(2, receivedElapsedMillis = 1_000L)
        val _ = takeSnapshotItem(5, "old-phone", save = { true }, connectedNodes = { setOf("new-phone") },
            record = WatchPhoneModeStore::recordReadBackPhoneProtocolVersion)
        assertEquals(2, WatchPhoneModeStore.observePhoneProtocolVersion().value?.version)
        val _ = takeSnapshotItem(5, "new-phone", save = { true }, connectedNodes = { null },
            record = WatchPhoneModeStore::recordReadBackPhoneProtocolVersion)
        assertEquals("the connected phones unknown: not fresh", 2, WatchPhoneModeStore.observePhoneProtocolVersion().value?.version)
        val _ = takeSnapshotItem(5, "new-phone", save = { true }, connectedNodes = { setOf("new-phone") },
            record = WatchPhoneModeStore::recordReadBackPhoneProtocolVersion)
        assertEquals(5, WatchPhoneModeStore.observePhoneProtocolVersion().value?.version)
    }

    /** The listener takes a snapshot item and hands its ACK over only through the two steps tested here. */
    @Test fun theListenerUsesTheseStepsAndTheConnectedPhoneRule() {
        val listener = java.io.File("src/main/java/com/valoser/futacha/wear/sync/WatchDataLayerListenerService.kt").readText()
        assertTrue("takeSnapshotItem(" in listener)
        assertTrue("record = WatchPhoneModeStore::recordReadBackPhoneProtocolVersion" in listener)
        assertFalse("a version recorded outside the step", "recordPhoneProtocolVersion(" in listener)
        assertTrue("handOverAck(" in listener)
        assertFalse("a put outside the hand-over", Regex("""putDataItem\(request\)\s*\n""").containsMatchIn(listener.substringBefore("handOverAck(")))
    }

    /**
     * The phone's version is recorded only through [takeSnapshotItem], after the store took the snapshot. The start-up
     * read-back recorded the newest Data Layer item's version before its save, which could then refuse it; the earlier
     * check looked at the listener only.
     */
    @Test fun noWatchCodeRecordsThePhonesVersionOutsideTheStep() {
        val found = directRecords(
            java.io.File("src/main/java").walkTopDown().filter { it.extension == "kt" && it.name != "WatchPhoneStatusStore.kt" }
                .associate { it.name to it.readText() }
        )
        assertEquals(emptyList<String>(), found)
        val earlier = """
            latestVersion?.let { version ->
                WatchPhoneModeStore.recordReadBackPhoneProtocolVersion(version, latestSourceNodeId, connected)
            }
        """
        assertEquals(listOf("WatchSnapshotStore.kt"), directRecords(mapOf("WatchSnapshotStore.kt" to earlier)))
        assertEquals(emptyList<String>(), directRecords(mapOf("X.kt" to "record = WatchPhoneModeStore::recordReadBackPhoneProtocolVersion,")))
    }

    private fun directRecords(sources: Map<String, String>): List<String> =
        sources.filter { (_, text) -> Regex("""\brecord(ReadBack)?PhoneProtocolVersion\s*\(""").containsMatchIn(text) }.keys.sorted()

    @Test fun everyWayAnAckEndsIsAnAnswerAndTheNextOneIsStillHandled() = runBlocking {
        val failures = mutableListOf<Exception>()
        val failed: (Exception) -> Unit = { failures += it }
        fun done(): Task<Unit> = TaskCompletionSource<Unit>().apply { setResult(Unit) }.task

        assertEquals(AckHandOver.Failed, handOverAck(1_000L, put = { throw IllegalStateException("not connected") }, failed = failed))
        assertEquals(AckHandOver.Failed, handOverAck(1_000L, put = {
            TaskCompletionSource<Unit>().apply { setException(IllegalStateException("refused")) }.task
        }, failed = failed))
        assertEquals(AckHandOver.Failed, handOverAck(1_000L, put = { com.google.android.gms.tasks.Tasks.forCanceled<Unit>() }, failed = failed))
        assertEquals(AckHandOver.Late, handOverAck(50L, put = { TaskCompletionSource<Unit>().task }, failed = failed))
        assertEquals(3, failures.size)
        // And the next one goes through.
        assertEquals(AckHandOver.Taken, handOverAck(1_000L, put = ::done, failed = failed))
    }

    @Test fun theCallersOwnCancelGoesOn() = runBlocking {
        val waiting = async { handOverAck(10_000L, put = { TaskCompletionSource<Unit>().task }, failed = {}) }
        yield()
        waiting.cancel()
        val thrown = runCatching { waiting.await() }.exceptionOrNull()
        assertTrue("$thrown", thrown is CancellationException)
    }

    @Test fun aFailedBootCountReadIsTriedAgainAfterAPause() {
        var now = 0L
        val boot = BootCountRead { now }
        var reads = 0
        var answer: () -> Int? = { throw SecurityException("not allowed") }
        val read = { reads++; answer() }

        boot.readIfNeeded(read)
        assertEquals(null, boot.get())
        now = BootCountRead.RETRY_MILLIS - 1
        boot.readIfNeeded(read)
        assertEquals("tried again too soon", 1, reads)

        // A value the setting does not have (-1) is no answer either.
        answer = { -1 }
        now = BootCountRead.RETRY_MILLIS
        boot.readIfNeeded(read)
        assertEquals(2, reads)
        assertEquals(null, boot.get())

        answer = { 7 }
        now = 2 * BootCountRead.RETRY_MILLIS
        boot.readIfNeeded(read)
        assertEquals(7, boot.get())
        now = 10 * BootCountRead.RETRY_MILLIS
        boot.readIfNeeded(read)
        assertEquals("read once it was known", 3, reads)
    }
}
