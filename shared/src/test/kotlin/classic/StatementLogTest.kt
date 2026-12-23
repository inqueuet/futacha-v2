package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.classic.CompatSqlLogForTest.StatementLog
import com.valoser.futacha.shared.state.classicstore.RecordingCompatSql.Statement
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** What the statement log keeps the order and the number of, and what it does not ([StatementLog]). */
class StatementLogTest {
    private val begin = Statement("beginTransaction", "")
    private val end = Statement("endTransaction", "")
    private val write = Statement("delete", "compat_tab")
    private val read = Statement("query", "compat_metadata")

    private fun log(vararg statements: Statement) = StatementLog().apply { statements.forEach(::add) }.lines()

    @Test fun aReadOutsideATransactionHasNoPlaceAndNoNumber() {
        assertEquals(log(read, begin, write, end), log(begin, write, end, read, read, read))
    }

    @Test fun aReadAddedLostOrMadeForEachRowShows() {
        val ofARow = { row: Int -> read.copy(args = listOf("$row")) }
        assertNotEquals(log(begin, write, end), log(begin, write, end, read))
        assertNotEquals(log(ofARow(1)), log(ofARow(1), ofARow(2)))
        assertEquals(log(ofARow(1), ofARow(2)), log(ofARow(2), ofARow(1)))
    }

    @Test fun insideATransactionAndForWritesTheOrderAndTheNumberCount() {
        assertNotEquals(log(begin, read, write, end), log(begin, write, read, end))
        assertNotEquals(log(begin, read, end), log(begin, read, read, end))
        assertNotEquals(log(write), log(write, write))
        // A nested transaction's end leaves the outer one open.
        assertNotEquals(log(begin, begin, end, read, write, end), log(begin, begin, end, write, read, end))
    }

    /** A transaction belongs to its thread: another thread's read during it has no place in it. */
    @Test fun anotherThreadsReadDuringATransactionIsOutsideIt() {
        val during = StatementLog()
        listOf(begin, write).forEach(during::add)
        thread { during.add(read) }.join()
        during.add(end)
        assertEquals(log(begin, write, end, read), during.lines())
    }
}
