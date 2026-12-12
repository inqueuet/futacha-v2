package com.valoser.futacha.shared.state.room.history

import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.room.history.HistoryTestDatabase.Companion.offMain
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S7 step 3 (docs/archive/v2-phase13-design-12-S7.md 3-1): futacha's store writes only its own columns. A row that also
 * holds としあき(仮)'s values (put there by SQL here, as the import of step 5 will) keeps them through every write of
 * futacha's side, and stays without futacha's values when futacha's side leaves it.
 */
@RunWith(RobolectricTestRunner::class)
class RoomHistoryStoreCompatRowsTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val database = HistoryTestDatabase("history-store-compat-rows-test.db")

    @AfterTest fun close() = database.close()

    private fun entry(no: Int) = ThreadHistoryEntry(
        no.toString(), "b", "題$no", "https://may.2chan.net/t$no.jpg", "may", "https://may.2chan.net/b/res/$no.htm",
        lastVisitedEpochMillis = 1_000L + no, replyCount = 3, lastReadItemIndex = 4, lastReadPostId = "p$no", hasSelfPost = true,
    )

    private fun store() = RoomHistoryStore(database.tables, null, json, "test")
    private fun sql(statement: String) = offMain { database.opened.database.openHelper.writableDatabase.execSQL(statement) }

    /** としあき(仮)'s values on [identity] (a row of futacha's, or a row of its own when [inApp] is 0). */
    private fun putCompat(identity: String, no: Int, inApp: Int? = null) = sql(
        "UPDATE history_entry SET in_compat = 1, compat_url = 'https://may.2chan.net/b/res/$no.htm', " +
            "compat_original_url = 'https://may.2chan.net/b/res/$no.htm', compat_board_key = 'may/b', compat_board_name = '虹裏', " +
            "compat_thread_no = '$no', compat_title = '互換$no', compat_thumbnail_url = '', compat_reply_count = 8, " +
            "compat_content_updated_at = 5, compat_last_visited_at = 6${inApp?.let { ", in_app = $it" } ?: ""} WHERE identity = '$identity'"
    )

    /** Every row with its two sides, as text (in_app, in_compat, title, board_url, compat_title, compat_url). */
    private fun allRows(): List<String> = offMain {
        database.opened.database.openHelper.writableDatabase.query(
            "SELECT identity, in_app, in_compat, title, board_url, last_read_post_id, has_self_post, canonical_thread_url, " +
                "compat_title, compat_url, compat_reply_count FROM history_entry ORDER BY identity"
        ).use { c ->
            buildList {
                while (c.moveToNext()) add((0 until c.columnCount).joinToString("|") { if (c.isNull(it)) "null" else c.getString(it) })
            }
        }
    }

    private val compat2 = "互換2|https://may.2chan.net/b/res/2.htm|8"

    @Test fun anUpdateAndAMoveToTheFrontLeaveTheCompatValues() = runBlocking {
        store().persistHistorySnapshot(listOf(entry(1), entry(2), entry(3)))
        putCompat("b::2", 2)
        database.reopen()
        val store = store()
        assertEquals(listOf(entry(1), entry(2), entry(3)), store.readHistorySnapshot(null) { null })
        store.persistHistorySnapshot(listOf(entry(2).copy(title = "新しい題", replyCount = 9), entry(1), entry(3)))
        val row = allRows().single { it.startsWith("b::2|") }
        assertEquals("b::2|1|1|新しい題|https://may.2chan.net/b/res/2.htm|p2|1|https://may.2chan.net/b/res/2.htm|$compat2", row)
        database.reopen()
        assertEquals(listOf(entry(2).copy(title = "新しい題", replyCount = 9), entry(1), entry(3)), store().readHistorySnapshot(null) { null })
    }

    @Test fun removingAnEntryKeepsARowTheCompatListHoldsWithoutFutachasValues() = runBlocking {
        val store = store()
        store.persistHistorySnapshot(listOf(entry(1), entry(2), entry(3)))
        putCompat("b::2", 2)
        store.persistHistorySnapshot(listOf(entry(1)))
        assertEquals(listOf("b::1|1|0|題1|https://may.2chan.net/b/res/1.htm|p1|1|https://may.2chan.net/b/res/1.htm|null|null|null", "b::2|0|1|||null|0|null|$compat2"), allRows())
        val left = offMain {
            database.opened.database.openHelper.writableDatabase.query(
                "SELECT thread_id, board_id, title_image_url, board_name, last_visited_at, reply_count, last_read_item_index, viewed_at, thread_status FROM history_entry WHERE identity = 'b::2'"
            ).use { c -> c.moveToFirst(); (0 until c.columnCount).map { if (c.isNull(it)) "null" else c.getString(it) } }
        }
        assertEquals(listOf("2", "b", "", "", "0", "0", "0", "null", "null"), left, "design 2-1 (3)'s defaults; thread_id and board_id stay")
        assertEquals(listOf(entry(1)), offMain { database.tables.dao.entries() }.map { it.toThreadHistoryEntry(json) })
        assertEquals(1, offMain { database.tables.dao.entryCount() })
        database.reopen()
        assertEquals(listOf(entry(1)), store().readHistorySnapshot(null) { null })
    }

    @Test fun anEmptyListKeepsOnlyTheRowsTheCompatListHolds() = runBlocking {
        val store = store()
        store.persistHistorySnapshot(listOf(entry(1), entry(2), entry(3)))
        putCompat("b::3", 3)
        sql("INSERT INTO history_skipped(source, name, reason, raw) VALUES('${HistoryTables.SOURCE}', 'x', 'r', x'00')")
        store.persistHistorySnapshot(emptyList())
        assertEquals(listOf("b::3|0|1|||null|0|null|互換3|https://may.2chan.net/b/res/3.htm|8"), allRows())
        assertEquals(emptyList(), offMain { database.tables.dao.skipped(HistoryTables.SOURCE) })
        assertEquals(emptyList(), store.readHistorySnapshot(null) { null })
    }

    @Test fun addingAnIdentityOnlyTheCompatListHeldTakesTheRowOverAndKeepsTheCompatValues() = runBlocking {
        val store = store()
        store.persistHistorySnapshot(listOf(entry(1), entry(2)))
        putCompat("b::2", 2)
        store.persistHistorySnapshot(listOf(entry(1)))
        store.persistHistorySnapshot(listOf(entry(2).copy(replyCount = 11), entry(1)))
        assertEquals("b::2|1|1|題2|https://may.2chan.net/b/res/2.htm|p2|1|https://may.2chan.net/b/res/2.htm|$compat2", allRows().single { it.startsWith("b::2|") })
        database.reopen()
        assertEquals(listOf(entry(2).copy(replyCount = 11), entry(1)), store().readHistorySnapshot(null) { null })
    }

    @Test fun aRowOfTheCompatListAloneIsNotInFutachasList() = runBlocking {
        store().persistHistorySnapshot(listOf(entry(1)))
        sql(
            "INSERT INTO history_entry(identity, sort_key, thread_id, board_id, board_url, board_name, title, title_image_url, " +
                "last_visited_at, reply_count, last_read_item_index, last_read_item_offset, has_auto_save, auto_refresh_disabled, " +
                "has_self_post, in_app, in_compat) VALUES('compat::https://may.2chan.net/b/res/9.htm', 0, '9', 'may/b', '', '', '', '', 0, 0, 0, 0, 0, 0, 0, 0, 0)"
        )
        putCompat("compat::https://may.2chan.net/b/res/9.htm", 9)
        database.reopen()
        val store = store()
        assertEquals(listOf(entry(1)), store.readHistorySnapshot(null) { null })
        store.persistHistorySnapshot(listOf(entry(1).copy(replyCount = 5)))
        assertEquals("compat::https://may.2chan.net/b/res/9.htm|0|1|||null|0|null|互換9|https://may.2chan.net/b/res/9.htm|8", allRows().single { it.startsWith("compat::") })
        assertNull(offMain { database.tables.dao.entries() }.firstOrNull { it.identity.startsWith("compat::") })
    }
}
