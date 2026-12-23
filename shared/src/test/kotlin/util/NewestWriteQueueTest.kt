package com.valoser.futacha.shared.util

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NewestWriteQueueTest {
    private val queue = NewestWriteQueue("NewestWriteQueueTest")
    private val ran = java.util.Collections.synchronizedList(ArrayList<String>())

    /** Runs [asked] while the queue is stuck in a write, then lets it go on; answers what ran, in order. */
    private fun whileStuck(asked: suspend () -> Unit): List<String> = runBlocking {
        withTimeout(10_000) {
            val began = CompletableDeferred<Unit>()
            val held = CompletableDeferred<Unit>()
            queue.write("a") { began.complete(Unit); held.await(); ran += "stuck" }
            began.await()
            asked()
            held.complete(Unit)
            queue.answer { ran.toList() }
        }
    }

    private fun write(of: String, name: String) = queue.write(of) { ran += name }
    private fun remove(of: String, name: String) = queue.remove(of) { ran += name }

    @Test fun onlyTheNewestWaitingWriteOfAThingRunsAndTheRunningOneIsNotStopped() =
        assertEquals(listOf("stuck", "a99"), whileStuck { repeat(100) { write("a", "a$it") } })

    @Test fun whatWasAskedAfterAWriteStaysAfterIt() = assertEquals(
        listOf("stuck", "a1", "mark", "a3", "b1"),
        whileStuck { write("a", "a1"); queue.enqueue { ran += "mark" }; write("a", "a2"); write("a", "a3"); write("b", "b1") },
    )

    @Test fun aRemovalTakesThePlaceOfWritesAndAWriteLeavesTheRemovalBeforeIt() = assertEquals(
        listOf("stuck", "r2", "a3"),
        whileStuck { write("a", "a1"); remove("a", "r1"); write("a", "a2"); remove("a", "r2"); write("a", "a3") },
    )

    @Test fun aFailedOrCancelledTaskDoesNotEndTheQueue() = assertEquals(
        listOf("stuck", "after"),
        whileStuck {
            queue.enqueue { error("failed") }
            queue.enqueue { throw kotlinx.coroutines.CancellationException("cancelled") }
            queue.enqueue { ran += "after" }
        },
    )

    @Test fun anAnswerThatDoesNotComeInTimeIsGivenUpAndDoesNotRunLater() {
        val order = whileStuck { assertNull(queue.answerWithin(50) { ran += "read"; 1 }) }
        assertEquals(listOf("stuck"), order)
    }
}
