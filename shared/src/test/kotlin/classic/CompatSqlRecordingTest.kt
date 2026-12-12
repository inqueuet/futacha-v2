package com.valoser.futacha.shared.classic

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.classicstore.RecordingCompatSql
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S1 (design part 2, 2-3): the store's SQL goes through ClassicSql, and a recorder wrapped around it sees every
 * statement. The same operations on a fresh database record the same statements each time, so the log can be compared
 * between the helper and Room later.
 */
@RunWith(RobolectricTestRunner::class)
class CompatSqlRecordingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun record(name: String): List<RecordingCompatSql.Statement> = runBlocking {
        context.deleteDatabase(name)
        val log = mutableListOf<RecordingCompatSql.Statement>()
        val store = AndroidCompatibilityStore(context, databaseName = name, currentTimeMillis = { 1_700_000_100_000L })
        store.compatSqlWrapperForTest = { sql -> RecordingCompatSql(sql) { statement -> synchronized(log) { log += statement } } }
        try {
            store.initialize()
            val url = "https://may.2chan.net/b/"
            store.upsertBoard(ClassicBoard("b", "二次元裏", url, url, 0))
            store.savePreference("compat.test.key", "value")
            val _ = store.loadPreference("compat.test.key")
            store.deleteBoard("b")
        } finally {
            store.closeForTest()
            context.deleteDatabase(name)
        }
        synchronized(log) { log.toList() }
    }

    @Test fun theSameOperationsRecordTheSameStatements() {
        val first = record("compat-sql-recording-1.db")
        val second = record("compat-sql-recording-2.db")
        assertTrue(first.isNotEmpty(), "The recorder saw the store's statements")
        assertTrue(first.any { it.method == "beginTransaction" } && first.any { it.method == "query" }, "Writes and reads are both recorded: $first")
        assertTrue(first.any { it.method == "insertWithOnConflict" || it.method == "insertOrThrow" }, "The board's insert is recorded: $first")
        assertEquals(first, second)
    }
}
