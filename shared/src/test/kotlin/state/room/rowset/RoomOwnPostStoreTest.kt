package com.valoser.futacha.shared.state.room.rowset

import com.valoser.futacha.shared.state.room.compat.FutachaDatabaseRowSetTables
import com.valoser.futacha.shared.state.room.history.HistoryTestDatabase
import com.valoser.futacha.shared.state.room.history.HistoryTestDatabase.Companion.offMain
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S4 (design part 2, 5-1): own_post behind the DataStore value's interface - what is written is what the flow gives,
 * a restart gives the same map, and a write changes only the rows that differ.
 */
@RunWith(RobolectricTestRunner::class)
class RoomOwnPostStoreTest {
    private val database = HistoryTestDatabase("own-post-store-test.db")
    private val tables get() = FutachaDatabaseRowSetTables(database.opened.database)

    @AfterTest fun close() = database.close()

    private fun encode(vararg pairs: Pair<String, List<String>>) = RoomOwnPostStore.encode(linkedMapOf(*pairs))

    @Test fun whatIsWrittenIsWhatTheFlowGivesAndARestartGivesTheSameMap() = runBlocking {
        val store = RoomOwnPostStore(tables)
        assertNull(store.json.first())
        val value = encode("b:2" to listOf("20", "21"), "a:1" to listOf("10"))
        store.write(value)
        assertEquals(value, store.json.first())
        database.reopen()
        assertEquals(value, RoomOwnPostStore(tables).json.first())
    }

    @Test fun appendingAPostAddsOneRowAndKeepsTheOthers() = runBlocking {
        val store = RoomOwnPostStore(tables)
        store.write(encode("a" to listOf("1"), "b" to listOf("2")))
        val before = offMain { tables.dao.ownPosts() }
        store.write(encode("a" to listOf("1", "3"), "b" to listOf("2")))
        val after = offMain { tables.dao.ownPosts() }
        assertEquals(before + OwnPostEntity("a", "3", 3L), after)
    }

    /**
     * R-1: a write cancelled while its transaction waits and then commits must not leave the kept rows behind the table.
     * Before the fix the next write inserted the committed row again and failed on the primary key, and every write
     * after it did too.
     */
    @Test fun aWriteCancelledWhileItsTransactionRunsLeavesTheStoreWritable() = runBlocking {
        val store = RoomOwnPostStore(tables)
        store.write(encode("a" to listOf("1")))
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Another writer holds the database, so the store's transaction waits on the database thread.
        val holder = thread { tables.inTransaction { inside.countDown(); release.await() } }
        inside.await()
        val job = launch(Dispatchers.Default) { store.write(encode("a" to listOf("1", "2"))) }
        delay(500)
        job.cancel()
        release.countDown()
        holder.join()
        job.join()
        assertEquals(listOf("1", "2"), offMain { tables.dao.ownPosts() }.map { it.postNo }, "the cancelled write committed")
        store.write(encode("a" to listOf("1", "2", "3")))
        assertEquals(listOf("1", "2", "3"), offMain { tables.dao.ownPosts() }.map { it.postNo })
        assertEquals(encode("a" to listOf("1", "2", "3")), store.json.first())
    }

    @Test fun whatRowsCannotHoldIsGivenBackAsTheyRead() = runBlocking {
        val store = RoomOwnPostStore(tables)
        store.write(encode("a" to listOf("1", "1"), "b" to emptyList()))
        assertEquals(encode("a" to listOf("1")), store.json.first())
        store.write(encode())
        assertEquals(encode(), store.json.first())
        assertEquals(emptyList(), offMain { tables.dao.ownPosts() })
    }
}
