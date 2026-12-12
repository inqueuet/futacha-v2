package com.valoser.futacha.shared.classic.shared

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.classicstore.ClassicHistoryRows
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.classic.registerTestBoard
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * 12-S7 step 4 (docs/archive/v2-phase13-design-12-S7.md 2-1, 2-2): which row a URL's values go on, and the rows whose board is
 * gone. futacha's rows are written by SQL as RoomHistoryStore writes them.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CompatHistoryRowsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root = Files.createTempDirectory("futacha-s7-rows").toFile()
    private val store = AndroidCompatibilityStore(context, JvmFileSystem(root), "history-rows-test.db").also {
        context.deleteDatabase("history-rows-test.db")
        it.takeHistoryAsOnTableForTest()
    }

    @AfterTest fun close() {
        runBlocking { store.closeForTest() }
        context.deleteDatabase("history-rows-test.db")
        root.deleteRecursively()
    }

    private fun url(no: Int) = "https://may.2chan.net/b/res/$no.htm"
    private fun entry(no: Int, board: String = "b1", visited: Long = 1_000L + no) = ClassicHistoryEntry(
        url(no), url(no), board, "板", no.toString(), "互換$no", null, 7, 100L, ScrollAnchor("p$no", 1, 2, 3L), visited,
    )

    private suspend fun ready() {
        store.initialize()
        store.registerTestBoard("b1")
    }

    private suspend fun futachaRow(identity: String, canonical: String?) = store.withSqlForTest { sql ->
        sql.execSQL(
            "INSERT INTO history_entry(identity, sort_key, thread_id, board_id, board_url, board_name, title, title_image_url, last_visited_at, " +
                "reply_count, last_read_item_index, last_read_item_offset, has_auto_save, auto_refresh_disabled, has_self_post, canonical_thread_url, in_app, in_compat) " +
                "VALUES(?, 0, '1', 'b', 'https://may.2chan.net/b/', 'may', 'ふ', '', 1, 2, 3, 0, 0, 0, 0, ?, 1, 0)",
            arrayOf<Any?>(identity, canonical),
        )
    }

    /** identity|in_app|compat_url|has a position. */
    private suspend fun rows(): List<String> = store.withSqlForTest { sql ->
        sql.rawQuery(
            "SELECT h.identity, h.in_app, h.compat_url, p.payload IS NOT NULL FROM history_entry h " +
                "LEFT JOIN history_position p ON p.identity = h.identity ORDER BY h.identity", null,
        ).use { c -> buildList { while (c.moveToNext()) add("${c.getString(0)}|${c.getInt(1)}|${c.getString(2)}|${c.getInt(3)}") } }
    }

    @Test fun aUrlGoesOnFutachasRowOfTheSameCanonicalUrl() = runBlocking {
        ready()
        futachaRow("b::5", url(5))
        store.upsertHistory(entry(5))
        assertEquals(listOf("b::5|1|${url(5)}|1"), rows())
        assertEquals(listOf(entry(5)), store.history.first())
        HistoryRowsInvariants.check(store, "on futacha's row")
    }

    @Test fun withoutOneItGetsARowOfItsOwnThatMovesWhenFutachasRowComes() = runBlocking {
        ready()
        store.upsertHistory(entry(6))
        assertEquals(listOf("compat::${url(6)}|0|${url(6)}|1"), rows())
        futachaRow("b::6", url(6))
        store.upsertHistory(entry(6).copy(replyCount = 9))
        assertEquals(listOf("b::6|1|${url(6)}|1"), rows(), "design 2-1 (4): moved with its position, the own row gone")
        assertEquals(listOf(entry(6).copy(replyCount = 9)), store.history.first())
        HistoryRowsInvariants.check(store, "moved")
    }

    @Test fun aFutachaRowHoldingAnotherUrlsValuesIsNotTaken() = runBlocking {
        ready()
        futachaRow("b::7", url(7))
        store.upsertHistory(entry(7))
        // futacha's row changes its URL (a board moved) but keeps its identity.
        store.withSqlForTest { it.execSQL("UPDATE history_entry SET canonical_thread_url = ? WHERE identity = 'b::7'", arrayOf<Any?>(url(8))) }
        store.upsertHistory(entry(8))
        assertEquals(listOf("b::7|1|${url(7)}|1", "compat::${url(8)}|0|${url(8)}|1"), rows())
        assertEquals(setOf(entry(7), entry(8)), store.history.first().toSet())
    }

    @Test fun anOwnRowsIdentityAlreadyUsedIsTakenOrNumbered() = runBlocking {
        ready()
        futachaRow("compat::${url(9)}", null)
        store.upsertHistory(entry(9))
        assertEquals(listOf("compat::${url(9)}|1|${url(9)}|1"), rows(), "futacha's row of that identity, holding no values, takes them")
        futachaRow("compat::${url(11)}", null)
        store.withSqlForTest { sql ->
            sql.execSQL(
                "UPDATE history_entry SET in_compat = 1, compat_url = 'https://other/1', compat_original_url = 'o', compat_board_key = 'b1', " +
                    "compat_board_name = '板', compat_thread_no = '1', compat_title = 't', compat_reply_count = 0, compat_content_updated_at = 0, " +
                    "compat_last_visited_at = 0 WHERE identity = ?", arrayOf<Any?>("compat::${url(11)}"),
            )
            sql.execSQL("INSERT INTO history_position(identity, mode, payload) VALUES(?, 'toshiaki', '{}')", arrayOf<Any?>("compat::${url(11)}"))
        }
        store.upsertHistory(entry(11))
        assertEquals("compat::${url(11)}::1|0|${url(11)}|1", rows().single { it.startsWith("compat::${url(11)}::") })
        HistoryRowsInvariants.check(store, "numbered")
    }

    @Test fun aRowWhoseBoardIsGoneIsShownTakesItsPositionAndDeletionButNoWholeWrite() = runBlocking {
        ready()
        store.upsertHistory(entry(12))
        store.withSqlForTest { sql ->
            sql.execSQL("UPDATE history_entry SET compat_board_key = 'gone', compat_orphan = 1 WHERE compat_url = ?", arrayOf<Any?>(url(12)))
        }
        store.deleteHistory("https://may.2chan.net/b/res/999.htm") // a write: the store reads its lists again
        assertEquals(listOf(entry(12, board = "gone")), store.history.first())
        assertFailsWith<SQLiteConstraintException> { store.upsertHistory(entry(12, board = "gone")) }
        assertFailsWith<SQLiteConstraintException> { store.updateHistoryIfPresent(url(12)) { it.copy(title = "x") } }
        assertEquals(listOf(entry(12, board = "gone")), store.history.first(), "rolled back")
        assertEquals(1, store.withSqlForTest { ClassicHistoryRows.updatePosition(it, url(12), "{\"postNo\":\"q\"}") })
        store.deleteHistory("https://may.2chan.net/b/res/999.htm")
        assertEquals(ScrollAnchor("q"), store.history.first().single().scrollAnchor)
        store.deleteHistory(url(12))
        assertEquals(emptyList(), rows(), "no URL is left behind")
    }

    @Test fun aBoardsDeletionTakesItsRowsOffAndLeavesFutachasValues() = runBlocking {
        ready()
        store.registerTestBoard("b2")
        futachaRow("b::13", url(13))
        store.upsertHistory(entry(13, board = "b2"))
        store.upsertHistory(entry(14, board = "b2"))
        store.upsertHistory(entry(15))
        store.deleteBoard("b2")
        assertEquals(listOf("b::13|1|null|0", "compat::${url(15)}|0|${url(15)}|1"), rows())
        assertEquals(listOf(entry(15)), store.history.first())
        store.registerTestBoard("b2")
        store.upsertHistory(entry(13, board = "b2"))
        assertEquals(listOf(entry(13, board = "b2"), entry(15)).sortedByDescending { it.lastVisitedEpochMillis }, store.history.first(), "no deletion mark")
    }
}
