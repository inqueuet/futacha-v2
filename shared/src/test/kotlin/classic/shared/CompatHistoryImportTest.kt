package com.valoser.futacha.shared.classic.shared

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.classicstore.CLASSIC_HISTORY_IMPORT_MAX_FAILURES
import com.valoser.futacha.shared.state.classicstore.ClassicHistoryImportOutcome
import com.valoser.futacha.shared.state.classicstore.ClassicHistoryRows
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.classic.registerTestBoard
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * 12-S7 step 5 (docs/archive/v2-phase13-design-12-S7.md 5): としあき(仮)'s history moves from compat_history onto
 * history_entry's rows in one transaction, compared before it commits; a failure leaves everything as it was.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CompatHistoryImportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root = Files.createTempDirectory("futacha-s7-import").toFile()
    private val name = "history-import-test.db"
    private var store = open(fresh = true)
    private var now = 1_700_000_000_000L

    private fun open(fresh: Boolean): AndroidCompatibilityStore {
        if (fresh) context.deleteDatabase(name)
        return AndroidCompatibilityStore(context, JvmFileSystem(root), name, currentTimeMillis = { now })
    }

    @AfterTest fun close() {
        runBlocking { store.closeForTest() }
        context.deleteDatabase(name)
        root.deleteRecursively()
    }

    private fun url(no: Int) = "https://may.2chan.net/b/res/$no.htm"
    private fun entry(no: Int, board: String = "b1") = ClassicHistoryEntry(
        url(no), url(no) + "?o", board, "板$no", no.toString(), "題$no", if (no % 2 == 0) null else "https://t/$no.jpg", no, 100L + no,
        ScrollAnchor("p$no", no, 1, 2L), 5_000L - no % 3,
    )

    private suspend fun markFutachaImported() = store.withSqlForTest {
        it.execSQL("INSERT INTO room_import(source, imported_at, rows) VALUES('history', 1, 0)")
    }

    private suspend fun futachaRow(identity: String, canonical: String) = store.withSqlForTest {
        it.execSQL(
            "INSERT INTO history_entry(identity, sort_key, thread_id, board_id, board_url, board_name, title, title_image_url, last_visited_at, " +
                "reply_count, last_read_item_index, last_read_item_offset, has_auto_save, auto_refresh_disabled, has_self_post, canonical_thread_url, in_app, in_compat) " +
                "VALUES(?, 3, '1', 'b', 'https://may.2chan.net/b/', 'may', 'ふ', '', 1, 2, 3, 0, 0, 0, 1, ?, 1, 0)",
            arrayOf<Any?>(identity, canonical),
        )
    }

    private suspend fun table(sql: String): List<String> = store.withSqlForTest { db ->
        db.rawQuery(sql, null).use { c -> buildList { while (c.moveToNext()) add((0 until c.columnCount).joinToString("|") { if (c.isNull(it)) "null" else c.getString(it) }) } }
    }

    /** Today's state: rows on two boards, one row whose board is gone, odd position texts, deletions and the clear mark. */
    private suspend fun seedToday() {
        store.initialize()
        store.registerTestBoard("b1")
        store.registerTestBoard("b2")
        (1..12).forEach { store.upsertHistory(entry(it, if (it % 3 == 0) "b2" else "b1")) }
        store.deleteHistory(url(20))
        now += 10
        store.deleteHistory(url(21))
        store.withSqlForTest { sql ->
            sql.execSQL("UPDATE compat_history SET scroll_anchor_json = '{ \"postNo\" : \"x\" ,\"offsetPx\":3}' WHERE canonical_url = ?", arrayOf<Any?>(url(4)))
            sql.execSQL("UPDATE compat_history SET scroll_anchor_json = '{bad' WHERE canonical_url = ?", arrayOf<Any?>(url(5)))
            sql.execSQL("INSERT INTO compat_history_tombstone(canonical_url, deleted_at) VALUES('compat:history-cleared', 7)")
            sql.execSQL("PRAGMA foreign_keys=OFF")
            sql.execSQL("UPDATE compat_history SET board_key = 'gone' WHERE canonical_url = ?", arrayOf<Any?>(url(7)))
            sql.execSQL("PRAGMA foreign_keys=ON")
        }
        futachaRow("b::2", url(2))
        futachaRow("b::99", url(99))
        store.deleteHistory("https://none/") // a write: the store reads its lists again
        store.forgetHistoryTombstones(listOf("https://none/"))
    }

    @Test fun nothingIsImportedBeforeFutachasHistoryIsOnTheTable() = runBlocking {
        seedToday()
        assertEquals(ClassicHistoryImportOutcome.NotReady, store.importCompatHistory())
        assertEquals(12, table("SELECT canonical_url FROM compat_history").size)
    }

    @Test fun theRowsMoveAndTheListStaysTheSame() = runBlocking {
        seedToday()
        markFutachaImported()
        val listBefore = store.history.first()
        val positionsBefore = table("SELECT canonical_url, scroll_anchor_json FROM compat_history ORDER BY canonical_url")
        val deletionsBefore = table("SELECT canonical_url, deleted_at FROM compat_history_tombstone ORDER BY canonical_url")
        val futachaBefore = table("SELECT ${ClassicHistoryRows.APP_COLUMNS.joinToString()} FROM history_entry ORDER BY identity")

        assertEquals(ClassicHistoryImportOutcome.Imported(rows = 12, orphans = 1), store.importCompatHistory(nowMillis = 42))

        assertTrue(store.historyOnTable)
        assertEquals(listBefore, store.history.first())
        assertEquals(ScrollAnchor(), listBefore.single { it.canonicalUrl == url(5) }.scrollAnchor, "an unreadable position reads as today")
        assertEquals(positionsBefore, table("SELECT h.compat_url, p.payload FROM history_entry h JOIN history_position p ON p.identity = h.identity ORDER BY h.compat_url"))
        assertEquals(deletionsBefore, table("SELECT identity, deleted_at FROM history_tombstone WHERE side = 'compat' ORDER BY identity"))
        assertEquals(futachaBefore, table("SELECT ${ClassicHistoryRows.APP_COLUMNS.joinToString()} FROM history_entry WHERE in_app = 1 ORDER BY identity"))
        assertEquals(emptyList(), table("SELECT canonical_url FROM compat_history") + table("SELECT canonical_url FROM compat_history_tombstone"))
        assertEquals(listOf("compat_history|42|12"), table("SELECT source, imported_at, rows FROM room_import WHERE source = 'compat_history'"))
        assertEquals(listOf("b::2|1|${url(2)}"), table("SELECT identity, in_app, compat_url FROM history_entry WHERE compat_url = '${url(2)}'"), "on futacha's row")
        assertEquals(listOf("compat::${url(7)}|1"), table("SELECT identity, compat_orphan FROM history_entry WHERE compat_orphan IS NOT NULL"))
        HistoryRowsInvariants.check(store, "after the import")

        // Today's rules go on, on the rows: deletions still refuse, the orphan refuses a whole write, a new start keeps the route.
        store.upsertHistory(entry(20))
        assertTrue(store.history.first().none { it.canonicalUrl == url(20) }, "the deletion mark still holds")
        store.closeForTest()
        store = open(fresh = false)
        store.initialize()
        assertEquals(listBefore, store.history.first())
        assertTrue(store.historyOnTable)
        assertEquals(ClassicHistoryImportOutcome.AlreadyImported, store.importCompatHistory())
    }

    @Test fun aFailureLeavesEverythingAsItWasAndIsCounted() = runBlocking {
        seedToday()
        markFutachaImported()
        val all = "SELECT * FROM history_entry ORDER BY identity"
        val before = table(all) + table("SELECT * FROM compat_history ORDER BY canonical_url") + table("SELECT * FROM history_tombstone ORDER BY side, identity")
        val outcome = store.importCompatHistory { throw IllegalStateException("killed inside") }
        assertIs<ClassicHistoryImportOutcome.Failed>(outcome)
        assertEquals(1, outcome.failures)
        assertEquals(before, table(all) + table("SELECT * FROM compat_history ORDER BY canonical_url") + table("SELECT * FROM history_tombstone ORDER BY side, identity"))
        assertEquals(false, store.historyOnTable)
        assertEquals(emptyList(), table("SELECT source FROM room_import WHERE source = 'compat_history'"))
        repeat(CLASSIC_HISTORY_IMPORT_MAX_FAILURES - 1) { store.importCompatHistory { throw IllegalStateException("again") } }
        assertEquals(ClassicHistoryImportOutcome.GaveUp(CLASSIC_HISTORY_IMPORT_MAX_FAILURES), store.importCompatHistory())
        assertTrue(store.resetCompatHistoryImportFailures())
        assertIs<ClassicHistoryImportOutcome.Imported>(store.importCompatHistory())
        assertEquals(emptyList(), table("SELECT source FROM row_set_meta WHERE source = 'compat_history'"))
    }

    @Test fun anEmptyHistoryStillMarksTheSource() = runBlocking {
        store.initialize()
        markFutachaImported()
        assertEquals(ClassicHistoryImportOutcome.Imported(0, 0), store.importCompatHistory(nowMillis = 9))
        assertEquals(listOf("compat_history|9|0"), table("SELECT source, imported_at, rows FROM room_import WHERE source = 'compat_history'"))
    }
}
