package com.valoser.futacha.shared.state.room

import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/** 12-S0 (design 8-4): a store's first open waits for the migration, once, and a stopped migration keeps it shut. */
class StoreOpenGateTest {
    @Test fun theFirstOpenWaitsForTheGateAndRunsOnceForConcurrentCallers() = runTest {
        val gate = StoreOpenGate()
        val opens = AtomicInteger()
        val store = GatedOpen(gate) { opens.incrementAndGet(); "store" }
        val callers = List(5) { async { store.get() } }
        runCurrent()
        assertEquals(0, opens.get(), "opened before the migration finished")
        assertFalse(gate.isOpen)
        assertTrue(gate.open())
        assertEquals(List(5) { "store" }, callers.awaitAll())
        assertEquals(1, opens.get())
        assertEquals("store", store.get())
        assertEquals(1, opens.get())
    }

    @Test fun aStoppedMigrationKeepsTheStoreShutAndNeverOpensIt() = runTest {
        val gate = StoreOpenGate()
        val opens = AtomicInteger()
        val store = GatedOpen(gate) { opens.incrementAndGet(); "store" }
        val caller = async { runCatching { store.get() } }
        runCurrent()
        gate.fail("creation numbers differ")
        val error = caller.await().exceptionOrNull()
        assertTrue(error is MigrationStoppedException && error.message == "creation numbers differ", "got $error")
        assertFailsWith<MigrationStoppedException> { store.get() }
        assertEquals(0, opens.get())
        assertFalse(gate.open(), "a stopped gate must not open later")
    }

    @Test fun aFailedOpenIsTriedAgainNextTime() = runTest {
        val gate = StoreOpenGate().apply { open() }
        val attempts = AtomicInteger()
        val store = GatedOpen(gate) { if (attempts.incrementAndGet() == 1) error("disk busy") else "store" }
        assertFailsWith<IllegalStateException> { store.get() }
        assertEquals("store", store.get())
        assertEquals(2, attempts.get())
    }
}
