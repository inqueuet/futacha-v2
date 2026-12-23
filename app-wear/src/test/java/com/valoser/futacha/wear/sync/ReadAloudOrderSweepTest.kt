package com.valoser.futacha.wear.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.testing.SplitPreferences
import com.valoser.futacha.shared.watch.WatchBoard
import com.valoser.futacha.shared.watch.WatchReadAloudOrder
import com.valoser.futacha.shared.watch.WatchReadAloudPlaybackState
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchReadAloudStatusUpdate
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The phone reads aloud and stops: an update "speaking" (1), a full snapshot made after it carrying the reading and its
 * order (1), an update "stopped" (2), and a full snapshot made after the stop (2). The watch gets any of them, in every
 * order, and the app is ended between an update's order write and its snapshot write at every update, then started again.
 *
 * What the watch promises, by one order rule: what it shows at the end is the newest by the phone's order among what it
 * got, after a restart too. Before, an update was compared with the last update only (a late "speaking" was taken over the
 * snapshot made after the stop), no order was kept with no snapshot stored (a snapshot of before the stop arriving next
 * brought the reading back), and a load after the kill did not lay the stop over the stored snapshot.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReadAloudOrderSweepTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val boardUrl = "https://may.2chan.net/b/"
    private val now = System.currentTimeMillis() - 30_000L
    private val files = mutableMapOf<String, SplitPreferences>()

    private fun speaking(at: Long) = WatchReadAloudStatus("may-b", boardUrl, "1", WatchReadAloudPlaybackState.Speaking, null, 0, 10, at)
    private fun order(sequence: Long) = WatchReadAloudOrder(SESSION_ORDER, READ_SESSION, sequence)

    private fun snapshot(sendSequence: Long, at: Long, status: WatchReadAloudStatus?, readOrder: Long) = WatchSnapshot(
        at, listOf(WatchBoard("may-b", "may/b", "", boardUrl, false)),
        listOf(WatchThreadSummary("1", "may-b", "may/b", boardUrl, "スレ", null, 10, 10, 0, at, false, emptyList(), readAloudStatus = status)),
        emptyList(), 0, 0, sessionId = SNAPSHOT_SESSION, sequence = sendSequence, readAloudOrder = order(readOrder), sessionOrder = SESSION_ORDER,
    )

    private sealed interface Event { val name: String; val order: Long; val stopped: Boolean }
    private data class Update(override val name: String, val update: WatchReadAloudStatusUpdate, override val order: Long, override val stopped: Boolean) : Event
    private data class Full(override val name: String, val snapshot: WatchSnapshot, override val order: Long, override val stopped: Boolean) : Event

    private val events = listOf(
        Update("U1", WatchReadAloudStatusUpdate(speaking(now + 1_000L), now + 1_000L, READ_SESSION, 1L, SESSION_ORDER), 1, stopped = false),
        Full("S1", snapshot(1L, now + 2_000L, speaking(now + 1_000L), readOrder = 1), 1, stopped = false),
        Update("U2", WatchReadAloudStatusUpdate(null, now + 3_000L, READ_SESSION, 2L, SESSION_ORDER), 2, stopped = true),
        Full("S2", snapshot(2L, now + 4_000L, null, readOrder = 2), 2, stopped = true),
    )

    private fun reset() {
        files.clear()
        WatchPreferences.forTest = { name -> files.getOrPut(name) { SplitPreferences() } }
        WatchSnapshotStore.saveStepHookForTest = null
        WatchSnapshotStoreAccess.forget()
    }

    private fun newProcess() {
        files.values.forEach(SplitPreferences::restart)
        WatchSnapshotStoreAccess.forget()
    }

    @After fun uninstall() {
        WatchSnapshotStore.saveStepHookForTest = null
        WatchPreferences.forTest = null
        WatchSnapshotStoreAccess.forget()
    }

    private fun <T> orders(items: List<T>): List<List<T>> =
        if (items.isEmpty()) listOf(emptyList()) else items.flatMap { first -> orders(items - first).map { listOf(first) + it } }

    private fun <T> subsets(items: List<T>): List<List<T>> =
        (1 until (1 shl items.size)).map { mask -> items.filterIndexed { i, _ -> mask and (1 shl i) != 0 } }

    /** Delivers [sequence], the app ended between the order's write and the snapshot's at the update [killAt] (null: none). */
    private suspend fun deliver(sequence: List<Event>, killAt: Event?): Boolean {
        var killed = false
        for (event in sequence) {
            when (event) {
                is Full -> { val _ = WatchSnapshotStore.save(context, event.snapshot) }
                is Update -> {
                    var orderWritten = false
                    if (event == killAt) {
                        WatchSnapshotStore.saveStepHookForTest = { step, after ->
                            if (step == WatchSnapshotStore.SaveStep.OrderWrite && after) orderWritten = true
                            else if (orderWritten && !after && step != WatchSnapshotStore.SaveStep.Decided) {
                                killed = true
                                throw IllegalStateException("the app ended")
                            }
                            true
                        }
                    }
                    val _ = WatchSnapshotStore.applyReadAloudStatusUpdate(context, event.update)
                    WatchSnapshotStore.saveStepHookForTest = null
                    if (event == killAt && killed) newProcess()
                }
            }
        }
        return killed
    }

    @Test fun whatShowsIsTheNewestByThePhonesOrderInEveryOrderAndAcrossAKill() = runBlocking {
        withTimeout(120_000L) {
            var runs = 0
            var kills = 0
            for (got in subsets(events)) for (sequence in orders(got)) {
                for (killAt in listOf<Event?>(null) + sequence.filterIsInstance<Update>()) {
                    reset()
                    val killed = deliver(sequence, killAt)
                    if (killed) kills++
                    runs++
                    val where = "${sequence.map { it.name }}, ${killAt?.let { "ended at ${it.name}" } ?: "not ended"}"
                    val expectStopped = got.maxByOrNull { it.order }!!.let { newest -> got.any { it.order == newest.order && it.stopped } }
                    for (phase in listOf("at once", "after a restart")) {
                        if (phase == "after a restart") newProcess()
                        WatchSnapshotStore.loadPersisted(context)
                        val shown = WatchSnapshotStore.observe().value
                        if (got.none { it is Full }) {
                            assertEquals("$where, $phase: nothing to show", null, shown)
                            continue
                        }
                        assertTrue("$where, $phase: something is shown", shown != null)
                        val status = shown!!.threads.single().readAloudStatus
                        assertEquals("$where, $phase: stopped", expectStopped, status == null)
                    }
                }
            }
            assertTrue("runs: $runs", runs >= 64)
            assertTrue("the app was ended between the writes: $kills", kills > 0)
        }
    }

    private companion object {
        const val SESSION_ORDER = 9_000L
        const val READ_SESSION = 31L
        const val SNAPSHOT_SESSION = 32L
    }
}
