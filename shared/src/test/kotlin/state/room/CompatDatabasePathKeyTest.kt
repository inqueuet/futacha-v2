package com.valoser.futacha.shared.state.room

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The remembered database paths are found under the lock by every caller: a restore's first look (which asks before
 * it holds the lock) at the same time as other files' first registrations loses none of them.
 */
@RunWith(RobolectricTestRunner::class)
class CompatDatabasePathKeyTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** The path is found without the disk; it must be the very file getDatabasePath gives, which the opener opens. */
    @Test
    fun thePathFoundWithoutTheDiskIsGetDatabasePaths() {
        for (name in listOf(CompatDatabases.DEFAULT_NAME, "other.db", context.cacheDir.absolutePath + "/abs.db")) {
            assertEquals(context.getDatabasePath(name).absolutePath, CompatDatabases.databaseFile(context, name).absolutePath, name)
        }
    }

    @Test
    fun firstLookUpsFromManyThreadsAtOnceAreAllRemembered() {
        val before = CompatDatabases.databasePathCountForTest()
        val threads = 8
        val perThread = 400
        val pool = Executors.newFixedThreadPool(threads)
        val go = CountDownLatch(1)
        val keys = java.util.concurrent.ConcurrentHashMap<String, String>()
        try {
            repeat(threads) { t ->
                pool.execute {
                    go.await()
                    repeat(perThread) { i ->
                        val name = "path-key-$t-$i.db"
                        keys[name] = CompatDatabases.databaseKeyForTest(context, name)
                        // The restore's own file, asked for by every thread too.
                        CompatDatabases.databaseKeyForTest(context, CompatDatabases.DEFAULT_NAME)
                    }
                }
            }
            go.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertEquals(threads * perThread, keys.size)
        keys.forEach { (name, key) -> assertTrue(key.endsWith("/$name"), "$name -> $key") }
        // Each name once, plus the default file if this run was the first to ask for it.
        val added = CompatDatabases.databasePathCountForTest() - before
        assertTrue(added == threads * perThread || added == threads * perThread + 1, "remembered $added")
    }
}
