package com.valoser.futacha.shared.state.room.compat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.classicstore.CLASSIC_HISTORY_IMPORT_MAX_FAILURES
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.registerTestBoard
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.state.AppStateHistoryFileStore
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.state.room.history.HistoryDao
import com.valoser.futacha.shared.state.room.history.HistoryTablesAccess
import com.valoser.futacha.shared.state.room.history.RoomHistoryStore
import com.valoser.futacha.shared.state.room.history.RoutedHistoryStore
import com.valoser.futacha.shared.state.room.rowset.RowSetImportStatus
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

/**
 * 12-S7 step 6 (docs/archive/v2-phase13-design-12-S7.md 6-1): the history's place is chosen once - the rows only when
 * futacha's history is on the tables and としあき(仮)'s import is done (now or before); today's sync otherwise; no
 * history sync when the choice fails. A store tied to the statement log never imports.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class HistoryRouteChoiceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root = Files.createTempDirectory("futacha-s7-choice").toFile()
    private val name = "s7-choice-${System.nanoTime()}.db"
    private val compat = AndroidCompatibilityStore(context, JvmFileSystem(root), name).also { context.deleteDatabase(name) }
    private val json = Json { ignoreUnknownKeys = true }

    @AfterTest fun close() {
        runBlocking { compat.closeForTest() }
        context.deleteDatabase(name)
        root.deleteRecursively()
        RowSetImportStatus.clearForTest()
    }

    /** Only its type is looked at: futacha's history on the tables. */
    private val unusedTables = object : HistoryTablesAccess {
        override val dao: HistoryDao get() = error("not used")
        override fun <T> inTransaction(block: () -> T): T = error("not used")
        override fun importMark(source: String): Long? = error("not used")
        override fun writeImportMark(source: String, nowMillis: Long, rows: Int) = error("not used")
        override fun creationNumber(): String? = error("not used")
    }
    private val onTables = RoutedHistoryStore(20_000) { RoomHistoryStore(unusedTables, null, json, "test") }
    private val onFiles = AppStateHistoryFileStore(InMemoryFileSystem(), json, "test")

    private suspend fun seed() {
        compat.initialize()
        compat.registerTestBoard("b1")
        compat.upsertHistory(ClassicHistoryEntry("https://may.2chan.net/b/res/1.htm", "https://may.2chan.net/b/res/1.htm", "b1", "板", "1", "題", contentUpdatedAtEpochMillis = 5))
        compat.withSqlForTest { it.execSQL("INSERT INTO room_import(source, imported_at, rows) VALUES('history', 1, 0)") }
    }

    @Test fun futachasHistoryOnTheTablesTakesTheImportAndTheRows() = runBlocking<Unit> {
        seed()
        val before = compat.history.first()
        assertEquals(HistoryRoute.Table, HistoryRouteChoice.choose(compat, onTables))
        assertTrue(compat.historyOnTable)
        assertEquals(before, compat.history.first())
        assertNull(RowSetImportStatus.failure.value)
        assertEquals(HistoryRoute.Table, HistoryRouteChoice.choose(compat, onTables), "chosen again at the next start: the mark")
    }

    @Test fun futachasHistoryOnItsFilesKeepsTodaysSync() = runBlocking<Unit> {
        seed()
        assertEquals(HistoryRoute.Sync, HistoryRouteChoice.choose(compat, onFiles))
        assertEquals(false, compat.historyOnTable)
        assertEquals(1L, compat.withSqlForTest { it.longForQuery("SELECT COUNT(*) FROM compat_history", null) })
    }

    @Test fun anImportThatGaveUpKeepsTodaysSyncAndIsTold() = runBlocking<Unit> {
        seed()
        compat.withSqlForTest { it.execSQL("INSERT INTO row_set_meta(source, import_failures) VALUES('compat_history', $CLASSIC_HISTORY_IMPORT_MAX_FAILURES)") }
        assertEquals(HistoryRoute.Sync, HistoryRouteChoice.choose(compat, onTables))
        assertEquals(RowSetImportStatus.Failure(CLASSIC_HISTORY_IMPORT_MAX_FAILURES, gaveUp = true), RowSetImportStatus.failure.value)
        assertTrue(RowSetImportStatus.retry())
        assertEquals(HistoryRoute.Table, HistoryRouteChoice.choose(compat, onTables))
    }

    @Test fun aStoreTiedToTheLogNeverImports() = runBlocking<Unit> {
        seed()
        compat.historyImportOffForTest = true
        assertEquals(HistoryRoute.Sync, HistoryRouteChoice.choose(compat, onTables))
        assertEquals(false, compat.historyOnTable)
    }

    @Test fun aChoiceThatFailsRunsNoSyncThisStart() = runBlocking<Unit> {
        seed()
        val failing = RoutedHistoryStore(20_000) { throw IllegalStateException("the database stopped") }
        assertIs<HistoryRoute.Unavailable>(HistoryRouteChoice.choose(compat, failing))
    }

    @Test fun aStoreWithoutAChoiceIsOnTodaysSync() = runBlocking<Unit> {
        val state = AppStateStore(FakePlatformStateStorage())
        try {
            assertEquals(HistoryRoute.Sync, state.historyRoute())
        } finally {
            state.close()
        }
    }
}
