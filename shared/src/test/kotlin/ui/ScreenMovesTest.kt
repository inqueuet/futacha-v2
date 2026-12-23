package com.valoser.futacha.shared.ui

import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A move made after an open was asked for wins, whatever the order the loads end in, and however the open ends (a page,
 * a failure, a cancel). Each step of an open (before its load starts, while it loads, after it loaded and before its
 * show) is raced against a later move.
 */
class ScreenMovesTest {
    private class Screen(moves: ScreenMoves) {
        val shown = mutableStateOf<String?>(null).movedBy(moves)
        val failures = mutableListOf<String>()
    }

    @Test fun aLaterOpenWinsWhicheverLoadEndsFirst() = runTest {
        for (earlierEndsFirst in listOf(true, false)) {
            val moves = ScreenMoves()
            val screen = Screen(moves)
            val first = CompletableDeferred<String>()
            val second = CompletableDeferred<String>()
            moves.open(this, { first.await() }, { screen.failures += it.message.orEmpty() }) { screen.shown.value = it }
            moves.open(this, { second.await() }, { screen.failures += it.message.orEmpty() }) { screen.shown.value = it }
            testScheduler.runCurrent()
            if (earlierEndsFirst) { first.complete("a"); testScheduler.runCurrent(); second.complete("b") }
            else { second.complete("b"); testScheduler.runCurrent(); first.complete("a") }
            testScheduler.advanceUntilIdle()
            assertEquals("b", screen.shown.value, "earlier first: $earlierEndsFirst")
            assertTrue(screen.failures.isEmpty())
        }
    }

    @Test fun aMoveAtEveryStepOfAnOpenKeepsTheMove() = runTest {
        // The steps: before the load starts, while it loads, after the load ended but before the show ran.
        for (step in listOf("beforeStart", "whileLoading", "afterLoad")) {
            for (fails in listOf(false, true)) {
                val moves = ScreenMoves()
                val screen = Screen(moves)
                val loaded = CompletableDeferred<String>()
                moves.open(this, {
                    val page = loaded.await()
                    if (fails) error("unreadable") else page
                }, { screen.failures += it.message.orEmpty() }) { screen.shown.value = it }
                when (step) {
                    "beforeStart" -> screen.shown.value = "board"
                    "whileLoading" -> { testScheduler.runCurrent(); screen.shown.value = "board" }
                    // The load's answer is in, but the job has not run on to its check: a move then still wins.
                    "afterLoad" -> { testScheduler.runCurrent(); loaded.complete("saved"); screen.shown.value = "board" }
                }
                loaded.complete("saved")
                testScheduler.advanceUntilIdle()
                assertEquals("board", screen.shown.value, "$step, fails: $fails")
                assertTrue(screen.failures.isEmpty(), "$step, fails: $fails: a failure after a move is moot")
            }
        }
    }

    @Test fun anOpenWithNoLaterMoveShowsItsPageOrItsFailure() = runTest {
        for (fails in listOf(false, true)) {
            val moves = ScreenMoves()
            val screen = Screen(moves)
            val job = moves.open(this, { if (fails) error("unreadable") else "saved" }, { screen.failures += it.message.orEmpty() }) {
                screen.shown.value = it
            }
            testScheduler.advanceUntilIdle()
            // The show's own write is a move: it did not stop the job that made it.
            assertFalse(job.isCancelled)
            if (fails) assertEquals(listOf("unreadable"), screen.failures) else assertEquals("saved", screen.shown.value)
        }
    }

    @Test fun writingTheValueAStateAlreadyHasIsNoMove() = runTest {
        val moves = ScreenMoves()
        val screen = Screen(moves)
        val loaded = CompletableDeferred<String>()
        moves.open(this, { loaded.await() }, {}) { screen.shown.value = it }
        testScheduler.runCurrent()
        screen.shown.value = null
        loaded.complete("saved")
        testScheduler.advanceUntilIdle()
        assertEquals("saved", screen.shown.value)
    }

    @Test fun anOpenWhoseScopeEndsHandsNothingOnAndCleansUp() = runTest {
        val moves = ScreenMoves()
        val screen = Screen(moves)
        var cleaned = 0
        val screenScope = kotlinx.coroutines.CoroutineScope(coroutineContext + kotlinx.coroutines.Job())
        val loaded = CompletableDeferred<String>()
        moves.open(screenScope, { try { loaded.await() } finally { cleaned++ } }, { screen.failures += "failed" }) { screen.shown.value = it }
        testScheduler.runCurrent()
        screenScope.cancel()
        loaded.complete("saved")
        testScheduler.advanceUntilIdle()
        assertEquals(null, screen.shown.value)
        assertTrue(screen.failures.isEmpty())
        assertEquals(1, cleaned)
    }

    @Test fun aTicketsWorkRunsOnAndOnlyItsMoveIsDroppedAfterALaterMove() = runTest {
        for (laterMove in listOf(false, true)) {
            val moves = ScreenMoves()
            val screen = Screen(moves)
            val written = CompletableDeferred<Unit>()
            var stored = false
            val move = moves.ask()
            val work = launch {
                written.await()
                stored = true
                moves.showIfLatest(move) { screen.shown.value = "thread" }
            }
            testScheduler.runCurrent()
            if (laterMove) screen.shown.value = "catalog"
            written.complete(Unit)
            testScheduler.advanceUntilIdle()
            assertTrue(stored, "the work ran to its end")
            assertFalse(work.isCancelled)
            assertEquals(if (laterMove) "catalog" else "thread", screen.shown.value)
        }
    }

    @Test fun askingStopsAnOpenAndAnAppTicketStopsNothing() = runTest {
        val moves = ScreenMoves()
        val screen = Screen(moves)
        val job = moves.open(this, { CompletableDeferred<String>().await() }, {}) { screen.shown.value = it }
        testScheduler.runCurrent()
        val appTicket = moves.sinceNow()
        assertFalse(job.isCancelled, "the app's own ticket makes nothing stale")
        val asked = moves.ask()
        testScheduler.runCurrent()
        assertTrue(job.isCancelled, "the person's tap is a move")
        assertFalse(moves.showIfLatest(appTicket) { screen.shown.value = "notice" })
        assertTrue(moves.showIfLatest(asked) { screen.shown.value = "thread" })
        // Another holder's ticket, or one already used and moved past, changes nothing.
        assertFalse(ScreenMoves().showIfLatest(asked) { screen.shown.value = "other" })
        assertFalse(moves.showIfLatest(asked) { screen.shown.value = "again" })
        assertEquals("thread", screen.shown.value)
    }

    @Test fun aLaterMoveStopsTheLoadUnderWay() = runTest {
        val moves = ScreenMoves()
        val screen = Screen(moves)
        var cleaned = 0
        val job = moves.open(this, { try { CompletableDeferred<String>().await() } finally { cleaned++ } }, {}) { screen.shown.value = it }
        testScheduler.runCurrent()
        launch { screen.shown.value = "thread" }
        testScheduler.advanceUntilIdle()
        assertTrue(job.isCancelled)
        assertEquals(1, cleaned)
        assertEquals("thread", screen.shown.value)
    }
}
