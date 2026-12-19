package com.valoser.futacha.shared.util

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A change request and a generation ticket are their holder's, once (2026-12-15). Before, a request of another holder
 * with the same number counted as the newest, one request could start its change twice, and a ticket closed after its
 * key's record was dropped and made again took the new record's generation for its own (and closing it again took
 * the new request's place away).
 */
class RequestHolderTest {
    @Test fun aRequestOfAnotherHolderIsNeverTheNewest() {
        val mine = LatestChanges<String>()
        val other = LatestChanges<String>()
        val theirs = other.ask("font")
        val _ = mine.ask("font") // the same number in this holder
        assertFalse(mine.isLatest(theirs))
        runBlocking { assertNull(mine.start(this, theirs) { }) }
    }

    @Test fun aRequestStartsItsChangeOnce() = runBlocking {
        val changes = LatestChanges<String>()
        val request = changes.ask("wallpaper")
        var runs = 0
        val first = changes.start(this, request) { commit -> val _ = commit.ifLatest { runs++ } }
        first?.join()
        assertNull(changes.start(this, request) { commit -> val _ = commit.ifLatest { runs++ } }, "a second start")
        assertEquals(1, runs)
        // A new request of the same piece starts.
        changes.start(this, changes.ask("wallpaper")) { commit -> val _ = commit.ifLatest { runs++ } }?.join()
        assertEquals(2, runs)
    }

    @Test fun aClosedTicketIsNeverCurrentAgainEvenAfterItsKeyIsOpenedAnew() {
        val work = KeyedGenerations<String>()
        lateinit var closed: () -> Boolean
        work.withTicket("folder") { first -> closed = first::isCurrent; assertTrue(first.isCurrent()) }
        assertEquals(emptySet(), work.keysInUse())
        assertFalse(closed())
        work.withTicket("folder") { second ->
            // The first ticket had the same generation (1) in the record that was dropped.
            assertFalse(closed(), "the closed ticket took the new record for its own")
            assertTrue(second.isCurrent())
        }
        assertEquals(emptySet(), work.keysInUse())
    }

    @Test fun aTicketGivesItsPlaceBackOnceAndOnlyItsOwn() = runBlocking {
        val work = KeyedGenerations<String>()
        val job = launch(start = CoroutineStart.LAZY) { yield() }
        work.track("folder", job)
        lateinit var outer: KeyedGenerations<String>.Ticket
        work.withTicket("folder") { ticket ->
            outer = ticket
            assertEquals(setOf("folder"), work.keysInUse())
        }
        // Closing the ended ticket again does not give back the job's place.
        outer.close()
        assertEquals(setOf("folder"), work.keysInUse(), "the job's request keeps the record")
        job.start(); job.join()
        assertEquals(emptySet(), work.keysInUse())
    }

    @Test fun closingAnEndedTicketAgainLeavesARequestStillOpenInPlace() {
        val work = KeyedGenerations<String>()
        work.withTicket("folder") { stillOpen ->
            lateinit var ended: KeyedGenerations<String>.Ticket
            work.withTicket("folder") { ended = it }
            ended.close()
            assertEquals(setOf("folder"), work.keysInUse(), "the open request's record was dropped")
            assertFalse(stillOpen.isCurrent()) // a later request was opened
        }
        assertEquals(emptySet(), work.keysInUse())
    }

    @Test fun aTicketIsGivenBackWhenItsBlockFails() {
        val work = KeyedGenerations<String>()
        val failure = runCatching { work.withTicket("folder") { error("failed") } }
        assertTrue(failure.isFailure)
        assertEquals(emptySet(), work.keysInUse())
    }

    @Test fun aJobTrackedAfterItEndedGivesItsPlaceBack() = runBlocking {
        val work = KeyedGenerations<String>()
        val ended: Job = launch { }
        ended.join()
        work.track("folder", ended)
        assertEquals(emptySet(), work.keysInUse())
    }
}
