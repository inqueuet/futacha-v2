package com.valoser.futacha.shared.classic.shared

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import kotlin.test.assertEquals

/** 12-S7 (docs/archive/v2-phase13-design-12-S7.md 2-3): the rows' invariants, read on the store's connection. */
internal object HistoryRowsInvariants {
    private val CHECKS = listOf(
        "rows in neither list" to "SELECT identity FROM history_entry WHERE in_app = 0 AND in_compat = 0",
        "a compat row without its values" to
            "SELECT identity FROM history_entry WHERE in_compat = 1 AND (compat_url IS NULL OR compat_board_key IS NULL OR compat_thread_no IS NULL " +
            "OR compat_original_url IS NULL OR compat_board_name IS NULL OR compat_title IS NULL OR compat_reply_count IS NULL " +
            "OR compat_content_updated_at IS NULL OR compat_last_visited_at IS NULL)",
        "compat values left on a row out of the list" to
            "SELECT identity FROM history_entry WHERE in_compat = 0 AND (compat_url IS NOT NULL OR compat_original_url IS NOT NULL " +
            "OR compat_board_key IS NOT NULL OR compat_board_name IS NOT NULL OR compat_thread_no IS NOT NULL OR compat_title IS NOT NULL " +
            "OR compat_thumbnail_url IS NOT NULL OR compat_reply_count IS NOT NULL OR compat_content_updated_at IS NOT NULL " +
            "OR compat_last_visited_at IS NOT NULL OR compat_orphan IS NOT NULL)",
        "a position without a compat row" to
            "SELECT p.identity FROM history_position p LEFT JOIN history_entry h ON h.identity = p.identity WHERE h.identity IS NULL OR h.in_compat = 0",
        "a compat row without its position" to
            "SELECT h.identity FROM history_entry h LEFT JOIN history_position p ON p.identity = h.identity AND p.mode = 'toshiaki' " +
            "WHERE h.in_compat = 1 AND p.identity IS NULL",
        "a compat row whose board is gone" to
            "SELECT h.identity FROM history_entry h LEFT JOIN compat_board b ON b.board_key = h.compat_board_key " +
            "WHERE h.in_compat = 1 AND b.board_key IS NULL AND h.compat_orphan IS NOT 1",
        "futacha's values on a row futacha left" to
            "SELECT identity FROM history_entry WHERE in_app = 0 AND (board_url != '' OR board_name != '' OR title != '' OR title_image_url != '' " +
            "OR last_visited_at != 0 OR reply_count != 0 OR last_read_item_index != 0 OR last_read_item_offset != 0 OR last_read_post_id IS NOT NULL " +
            "OR has_auto_save != 0 OR auto_refresh_disabled != 0 OR last_confirmed_alive_at IS NOT NULL OR has_self_post != 0 " +
            "OR last_self_post_at IS NOT NULL OR thread_status IS NOT NULL OR viewed_post_count IS NOT NULL OR viewed_last_post_id IS NOT NULL " +
            "OR viewed_at IS NOT NULL OR canonical_thread_url IS NOT NULL)",
        "a compat tombstone on the old table" to "SELECT canonical_url FROM compat_history_tombstone",
        "a row on the old table" to "SELECT canonical_url FROM compat_history",
    )

    suspend fun check(store: AndroidCompatibilityStore, label: String) {
        val broken = store.withSqlForTest { sql ->
            CHECKS.mapNotNull { (name, query) ->
                val found = sql.rawQuery(query, null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                if (found.isEmpty()) null else "$name: $found"
            }
        }
        assertEquals(emptyList(), broken, label)
    }
}
