package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WatchReadAloudOrder
import com.valoser.futacha.shared.watch.WatchReadAloudPlaybackState
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchReadAloudStatusUpdate
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.shared.watch.shouldAcceptWatchSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the phone did last is what the watch shows, in every order the deliveries arrive in: each update comes twice (a
 * Data Layer item and a message), a full snapshot is sent again, the phone's clock is set back, a new phone process
 * starts, and an older phone app's update arrives late. The watch showed the reading again after a stop when a copy of a
 * snapshot from before the stop was dated after the stop by a clock set back, when a late update came from a process it
 * never heard from, and when an older phone app's update arrived after a numbered stop.
 */
class ReadAloudDeliverySweepTest {
    private val now = 1_000_000_000L

    private sealed interface Delivery
    private data class Update(val update: WatchReadAloudStatusUpdate) : Delivery
    private data class Full(val snapshot: WatchSnapshot) : Delivery

    private class Case(val name: String, val deliveries: List<Delivery>, val shown: WatchReadAloudPlaybackState?)

    private fun status(state: WatchReadAloudPlaybackState, at: Long) = WatchReadAloudStatus(
        boardId = "b", boardUrl = "https://may.2chan.net/b/", threadId = "1", state = state, postId = "1",
        currentIndex = 0, totalPosts = 3, updatedAtMillis = at,
    )

    private fun snapshot(at: Long, status: WatchReadAloudStatus?, order: WatchReadAloudOrder?, sequence: Long) = WatchSnapshot(
        generatedAtMillis = at, boards = emptyList(),
        threads = listOf(WatchThreadSummary("1", "b", "b", "https://may.2chan.net/b/", "t", null, 1, null, 0, 0L, false, emptyList(), status)),
        watchWords = emptyList(), unreadTotal = 0, watchMatchTotal = 0, sessionId = 500L, sequence = sequence,
        readAloudOrder = order,
    )

    private val processA = 100L to 11L
    private val processB = 200L to 22L

    private fun update(process: Pair<Long, Long>, sequence: Long, status: WatchReadAloudStatus?, at: Long) =
        WatchReadAloudStatusUpdate(status, at, sessionId = process.second, sequence = sequence, sessionOrder = process.first)

    private val cases = listOf(
        // A snapshot made before the stop, dated after it by a clock set back a second, then sent again.
        run {
            val speaking = update(processA, 1, status(WatchReadAloudPlaybackState.Speaking, now - 1_000), now - 1_000)
            val full = snapshot(now, speaking.status, WatchReadAloudOrder(processA.first, processA.second, 1), 1)
            val stop = update(processA, 2, null, now - 2_000)
            Case("a clock set back after a snapshot", listOf(Update(speaking), Update(speaking), Full(full), Full(full), Update(stop), Update(stop)), null)
        },
        // A new phone process stops; the old process's reading, never heard from, arrives late.
        run {
            val speaking = update(processA, 1, status(WatchReadAloudPlaybackState.Speaking, now - 1_000), now - 1_000)
            val stop = update(processB, 1, null, now - 3_000)
            Case("an unseen older process", listOf(Update(speaking), Update(speaking), Update(stop), Update(stop)), null)
        },
        // An older phone app (no numbers) read aloud; the upgraded app stops; the older update arrives late.
        run {
            val older = WatchReadAloudStatusUpdate(status(WatchReadAloudPlaybackState.Speaking, now - 5_000), now - 5_000)
            val stop = update(processB, 1, null, now - 1_000)
            Case("an older phone app's update", listOf(Update(older), Update(older), Update(stop), Update(stop)), null)
        },
        // Control: the reading goes on after a pause, with a snapshot made after it: it stays shown.
        run {
            val paused = update(processA, 1, status(WatchReadAloudPlaybackState.Paused, now - 2_000), now - 2_000)
            val speaking = update(processA, 2, status(WatchReadAloudPlaybackState.Speaking, now - 1_000), now - 1_000)
            val full = snapshot(now - 5_000, speaking.status, WatchReadAloudOrder(processA.first, processA.second, 2), 1)
            Case("the reading goes on", listOf(Update(paused), Update(paused), Update(speaking), Full(full), Full(full)), WatchReadAloudPlaybackState.Speaking)
        },
    )

    /** The watch's handling of one delivery, as the store does it (the ordering, the snapshot check, then the save). */
    private fun deliverAll(order: List<Delivery>): WatchSnapshot {
        val ordering = ReadAloudStatusUpdateOrdering()
        var stored = snapshot(now - 60_000, null, null, 0)
        for (delivery in order) when (delivery) {
            is Update -> ordering.apply(stored, delivery.update, now)?.let { stored = it }
            is Full -> {
                val incoming = ordering.overFullSnapshot(delivery.snapshot, now)
                if (shouldAcceptWatchSnapshot(stored, incoming, now)) stored = incoming
            }
        }
        return stored
    }

    private fun <T> orders(items: List<T>): Set<List<T>> =
        if (items.size <= 1) setOf(items)
        else items.indices.flatMap { i -> orders(items.filterIndexed { j, _ -> j != i }).map { listOf(items[i]) + it } }.toSet()

    @Test fun whatThePhoneDidLastIsShownInEveryOrder() {
        var tried = 0
        for (case in cases) {
            val all = orders(case.deliveries)
            assertTrue(case.name, all.size > 1)
            for (order in all) {
                // The newest update must have arrived for its state to be shown; a snapshot alone carries the state too.
                val shown = deliverAll(order).threads.single().readAloudStatus?.state
                assertEquals("${case.name}: $order", case.shown, shown)
                tried++
            }
        }
        assertTrue(tried > 100)
    }
}
