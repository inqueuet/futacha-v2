package com.valoser.futacha.shared.state.room

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseStoppedException
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The registry on slow storage (each look at a file takes [SLOW] ms): what the screens ask never waits for it, and a
 * background wait comes back by its deadline. The looks ran holding the registry's lock, which the screens' calls took
 * too, and the wait's deadline left out the start, so both waited for the storage.
 */
@RunWith(RobolectricTestRunner::class)
class CompatDatabaseLockTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @AfterTest fun restore() {
        CompatDatabases.identityDelayMillisForTest = 0
        CompatDatabases.openerForTest = null
    }

    private fun millis(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1_000_000
    }

    /** Waits until a look at the file has begun (and is now sleeping), up to 5 s. */
    private fun whileALookRuns(before: Int) {
        val until = System.currentTimeMillis() + 5_000
        while (CompatDatabases.identityReadsForTest == before && System.currentTimeMillis() < until) Thread.sleep(5)
        Thread.sleep(50)
    }

    @Test
    fun theScreensCallsDoNotWaitForALookAtTheFile() = runBlocking {
        val name = "lock-screens.db"
        context.deleteDatabase(name)
        assertTrue(CompatDatabases.awaitOpen(context, name, timeoutMillis = 30_000))
        CompatDatabases.identityDelayMillisForTest = SLOW
        val before = CompatDatabases.identityReadsForTest
        // A store's first read on another thread: it looks at the file to tell a replaced one.
        val store = Thread { runBlocking { CompatDatabases.gate(context, name) } }.apply { start() }
        whileALookRuns(before)
        val took = millis {
            CompatDatabases.status(context, name).value
            CompatDatabases.migrationProgress(context, name).value
        }
        store.join()
        assertTrue(took < SLOW / 3, "the screen's calls waited $took ms for the look at the file")
    }

    @Test
    fun aWaitForAnOpenDatabaseComesBackByItsDeadline() = runBlocking {
        val name = "lock-open-wait.db"
        context.deleteDatabase(name)
        assertTrue(CompatDatabases.awaitOpen(context, name, timeoutMillis = 30_000))
        CompatDatabases.identityDelayMillisForTest = SLOW
        var open = false
        val took = millis { open = runBlocking { CompatDatabases.awaitOpen(context, name, timeoutMillis = DEADLINE) } }
        assertTrue(open, "the database is open")
        assertTrue(took < DEADLINE + SLOW / 3, "the wait took $took ms for a deadline of $DEADLINE ms")
    }

    @Test
    fun aWaitForAStoppedDatabaseComesBackByItsDeadline() = runBlocking {
        val name = "lock-stopped-wait.db"
        context.deleteDatabase(name)
        CompatDatabases.openerForTest = { _, _, _, _ -> throw CompatDatabaseStoppedException("stopped for the test", null) }
        assertFalse(CompatDatabases.awaitOpen(context, name, timeoutMillis = 30_000))
        CompatDatabases.identityDelayMillisForTest = SLOW
        var open = true
        val took = millis { open = runBlocking { CompatDatabases.awaitOpen(context, name, timeoutMillis = DEADLINE) } }
        assertFalse(open, "the database is stopped")
        assertTrue(took < DEADLINE + SLOW / 3, "the wait took $took ms for a deadline of $DEADLINE ms")
    }

    private companion object {
        const val SLOW = 900L
        const val DEADLINE = 100L
    }
}
