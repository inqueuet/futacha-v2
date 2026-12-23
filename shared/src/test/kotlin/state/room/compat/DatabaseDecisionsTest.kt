package com.valoser.futacha.shared.state.room.compat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/**
 * Every lease a store choice takes is given back exactly once, after the choice's lock, unless the answer on the tables
 * keeps it; and an answer kept for a database opened again gives its lease back when the new answer takes its place.
 * Each way a choice can end is tried.
 */
class DatabaseDecisionsTest {
    private class Lease(val database: Any) { var released = 0 }

    private class World {
        val decisions: DatabaseDecisions<Lease, String> = DatabaseDecisions(databaseOf = { it.database }, release = { lease ->
            assertFalse(lockedNow(), "given back under the lock")
            lease.released++
        })
        fun lockedNow() = decisions.lockedForTest
        val taken = ArrayList<Lease>()
        var decided = 0
        suspend fun choose(database: Any, answer: (Lease) -> DatabaseDecisions.Answer<String>): String =
            decisions.choose("db", acquire = { Lease(database).also(taken::add) }) { lease -> decided++; answer(lease) }
    }

    private val first = Any()
    private val second = Any()

    @Test fun anAnswerOnTheTablesKeepsItsLeaseAndGivesItBackWhenTheDatabaseOpensAgain() = runBlocking {
        val world = World()
        assertEquals("a", world.choose(first) { DatabaseDecisions.Answer.OnTables("a") })
        assertEquals("a", world.choose(first) { error("chosen again") })
        assertEquals(listOf(0, 1), world.taken.map { it.released }, "the second call's lease goes; the answer's stays")
        assertEquals(1, world.decisions.keptLeasesForTest())
        assertEquals("b", world.choose(second) { DatabaseDecisions.Answer.OnTables("b") })
        assertEquals(listOf(1, 1, 0), world.taken.map { it.released }, "the replaced answer's lease is given back")
        assertEquals("c", world.choose(first) { DatabaseDecisions.Answer.Elsewhere("c") })
        assertEquals(listOf(1, 1, 1, 1), world.taken.map { it.released }, "an answer elsewhere keeps none, and takes the place")
        assertEquals(0, world.decisions.keptLeasesForTest())
        world.decisions.forgetForTest()
        assertEquals(listOf(1, 1, 1, 1), world.taken.map { it.released })
    }

    @Test fun anAnswerElsewhereIsKeptWithoutItsLease() = runBlocking {
        val world = World()
        assertEquals("x", world.choose(first) { DatabaseDecisions.Answer.Elsewhere("x") })
        assertEquals("x", world.choose(first) { error("chosen again") })
        assertEquals(listOf(1, 1), world.taken.map { it.released })
        assertEquals(1, world.decided)
    }

    @Test fun notDecidedAFailureAndACancelGiveTheLeaseBackAndRecordNothing() = runBlocking {
        val world = World()
        assertEquals("later", world.choose(first) { DatabaseDecisions.Answer.NotDecided("later") })
        assertFailsWith<IllegalStateException> { world.choose(first) { error("the import failed") } }
        assertFailsWith<CancellationException> { world.choose(first) { throw CancellationException("cancelled") } }
        assertEquals("a", world.choose(first) { DatabaseDecisions.Answer.OnTables("a") })
        assertEquals(listOf(1, 1, 1, 0), world.taken.map { it.released })
        assertEquals(4, world.decided)
    }

    @Test fun aFailedAcquireGivesNothingBack() = runBlocking {
        val world = World()
        assertEquals("a", world.choose(first) { DatabaseDecisions.Answer.OnTables("a") })
        assertFailsWith<IllegalStateException> {
            world.decisions.choose("db", acquire = { error("the database did not open") }) { DatabaseDecisions.Answer.OnTables("never") }
        }
        assertEquals(listOf(0), world.taken.map { it.released })
        assertEquals(1, world.decisions.keptLeasesForTest())
    }
}
