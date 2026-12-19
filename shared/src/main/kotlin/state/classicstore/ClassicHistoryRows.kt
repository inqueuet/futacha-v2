package com.valoser.futacha.shared.state.classicstore

import android.content.ContentValues
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.state.room.history.HistoryTables

/**
 * 12-S7 (docs/archive/v2-phase13-design-12-S7.md 2-1, 3-2, 3-3, 4): としあき(仮)'s history on history_entry's rows, version 17.
 *
 * - The list: the rows `in_compat = 1` by `compat_last_visited_at DESC, compat_url ASC`, the compat_* columns, and the
 *   reading position from history_position (mode 'toshiaki', the same JSON text as scroll_anchor_json).
 * - A URL's values sit on one row ([rowFor], design 2-1 1-4): the row already holding that URL; else futacha's row of
 *   the same canonical URL holding no compat values; else a row `compat::<URL>` of its own (`in_app = 0`, futacha's
 *   columns at design 2-1 (3)'s defaults; `compat::<URL>::<n>` if that identity already holds another URL's values).
 * - "Taking the values off" ([release]) sets compat_* to NULL, in_compat to 0, drops the position, and deletes the row
 *   when futacha's side does not hold it (`in_app = 0`): a URL taken off leaves nothing behind.
 * - The deletions: history_tombstone, side 'compat', identity = the canonical URL (the full clear's marker too).
 * - A write of a whole entry needs its board in compat_board, as compat_history's foreign key did
 *   ([SQLiteConstraintException], the caller's transaction rolls back); a write of the position alone does not.
 *
 * Runs inside the caller's transaction under the compatibility store's mutex, on Room only. futacha's columns are
 * never written here except on a new row of its own (CompatHistoryRowsSourceTest).
 */
internal object ClassicHistoryRows {
    const val MODE = "toshiaki"
    const val SIDE = "compat"
    const val OWN_ROW_PREFIX = "compat::"
    /** room_import's source of the import (design 5). */
    const val SOURCE = "compat_history"

    private const val ENTRY = HistoryTables.ENTRY
    private const val POSITION = HistoryTables.POSITION
    private const val TOMBSTONE = HistoryTables.TOMBSTONE
    private const val CHUNK = 900

    private val CLEAR_COMPAT = ContentValues().apply {
        put("in_compat", 0)
        listOf(
            "compat_url", "compat_original_url", "compat_board_key", "compat_board_name", "compat_thread_no", "compat_title",
            "compat_thumbnail_url", "compat_reply_count", "compat_content_updated_at", "compat_last_visited_at", "compat_orphan",
        ).forEach { putNull(it) }
    }

    /** The list, as compat_history's `readHistory(limit)` read it. [payload] is the position's text (null: none). */
    fun read(sql: ClassicSql, limit: Int?, entry: (ClassicHistoryEntry, String?) -> ClassicHistoryEntry): List<ClassicHistoryEntry> =
        sql.rawQuery(
            "SELECT h.compat_url, h.compat_original_url, h.compat_board_key, h.compat_board_name, h.compat_thread_no, " +
                "h.compat_title, h.compat_thumbnail_url, h.compat_reply_count, h.compat_content_updated_at, p.payload, " +
                "h.compat_last_visited_at FROM $ENTRY h LEFT JOIN $POSITION p ON p.identity = h.identity AND p.mode = '$MODE' " +
                "WHERE h.in_compat = 1 ORDER BY h.compat_last_visited_at DESC, h.compat_url ASC" +
                (limit?.let { " LIMIT $it" } ?: ""),
            null,
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val row = ClassicHistoryEntry(
                        canonicalUrl = c.getString(0),
                        originalUrl = c.getString(1),
                        boardKey = c.getString(2),
                        boardName = c.getString(3),
                        threadNo = c.getString(4),
                        title = c.getString(5),
                        thumbnailUrl = if (c.isNull(6)) null else c.getString(6),
                        replyCount = c.getInt(7),
                        contentUpdatedAtEpochMillis = c.getLong(8),
                        lastVisitedEpochMillis = c.getLong(10),
                    )
                    add(entry(row, if (c.isNull(9)) null else c.getString(9)))
                }
            }
        }

    fun count(sql: ClassicSql): Long = sql.longForQuery("SELECT COUNT(*) FROM $ENTRY WHERE in_compat = 1", null)

    /** Writes [entry] and its position [payload] (design 2-1); fails as the foreign key did when its board is missing. */
    fun upsert(sql: ClassicSql, entry: ClassicHistoryEntry, payload: String) {
        if (sql.longForQuery("SELECT COUNT(*) FROM compat_board WHERE board_key = ?", arrayOf(entry.boardKey)) == 0L) {
            throw SQLiteConstraintException("FOREIGN KEY constraint failed (history of board ${entry.boardKey})")
        }
        write(sql, entry, payload, orphan = false)
    }

    /**
     * The import's write of one compat_history row (design 5 3): the position's text as it was, and a row whose board
     * was already gone ([orphan]) taken as it is with compat_orphan = 1 (design 2-2), as today's list shows it.
     */
    fun importRow(sql: ClassicSql, entry: ClassicHistoryEntry, payload: String, orphan: Boolean) = write(sql, entry, payload, orphan)

    /** futacha's columns of history_entry (the AppState side): the import compares them before and after (design 5 5). */
    val APP_COLUMNS = listOf(
        "identity", "sort_key", "thread_id", "board_id", "board_url", "board_name", "title", "title_image_url", "last_visited_at",
        "reply_count", "last_read_item_index", "last_read_item_offset", "last_read_post_id", "has_auto_save", "auto_refresh_disabled",
        "last_confirmed_alive_at", "has_self_post", "last_self_post_at", "thread_status", "viewed_post_count", "viewed_last_post_id",
        "viewed_at", "canonical_thread_url", "in_app",
    )

    /** futacha's side as text, row by row (identity order). */
    fun appSide(sql: ClassicSql): List<String> = sql.rawQuery(
        "SELECT ${APP_COLUMNS.joinToString(", ")} FROM $ENTRY WHERE in_app = 1 ORDER BY identity", null,
    ).use { c -> buildList { while (c.moveToNext()) add((0 until c.columnCount).joinToString("\u0000") { if (c.isNull(it)) "\u0001" else c.getString(it) }) } }

    /** (URL, position text) of every row of the list, by URL. */
    fun positions(sql: ClassicSql): List<Pair<String, String?>> = sql.rawQuery(
        "SELECT h.compat_url, p.payload FROM $ENTRY h LEFT JOIN $POSITION p ON p.identity = h.identity AND p.mode = '$MODE' " +
            "WHERE h.in_compat = 1 ORDER BY h.compat_url", null,
    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to (if (c.isNull(1)) null else c.getString(1))) } }

    /** The deletions of side 'compat', as (identity, deleted_at), by identity. */
    fun tombstones(sql: ClassicSql): List<Pair<String, Long>> = sql.rawQuery(
        "SELECT identity, deleted_at FROM $TOMBSTONE WHERE side = '$SIDE' ORDER BY identity", null,
    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getLong(1)) } }

    private fun write(sql: ClassicSql, entry: ClassicHistoryEntry, payload: String, orphan: Boolean) {
        val identity = rowFor(sql, entry)
        sql.update(ENTRY, ContentValues().apply {
            put("in_compat", 1)
            put("compat_url", entry.canonicalUrl)
            put("compat_original_url", entry.originalUrl)
            put("compat_board_key", entry.boardKey)
            put("compat_board_name", entry.boardName)
            put("compat_thread_no", entry.threadNo)
            put("compat_title", entry.title)
            put("compat_thumbnail_url", entry.thumbnailUrl)
            put("compat_reply_count", entry.replyCount)
            put("compat_content_updated_at", entry.contentUpdatedAtEpochMillis)
            put("compat_last_visited_at", entry.lastVisitedEpochMillis)
            if (orphan) put("compat_orphan", 1) else putNull("compat_orphan")
        }, "identity = ?", arrayOf(identity))
        sql.insertWithOnConflict(POSITION, null, ContentValues().apply {
            put("identity", identity); put("mode", MODE); put("payload", payload)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** The position alone, on the row holding [canonicalUrl] if any (today's `UPDATE compat_history SET scroll_anchor_json`). */
    fun updatePosition(sql: ClassicSql, canonicalUrl: String, payload: String): Int = sql.update(
        POSITION,
        ContentValues().apply { put("payload", payload) },
        "mode = '$MODE' AND identity IN (SELECT identity FROM $ENTRY WHERE compat_url = ?)",
        arrayOf(canonicalUrl),
    )

    /** Takes [canonicalUrls]' values off their rows (design 3-2). */
    fun release(sql: ClassicSql, canonicalUrls: Collection<String>): Int {
        var released = 0
        canonicalUrls.distinct().chunked(CHUNK).forEach { urls ->
            val marks = urls.joinToString(",") { "?" }
            val args = urls.toTypedArray()
            sql.delete(POSITION, "mode = '$MODE' AND identity IN (SELECT identity FROM $ENTRY WHERE compat_url IN ($marks))", args)
            released += sql.delete(ENTRY, "in_app = 0 AND compat_url IN ($marks)", args)
            released += sql.update(ENTRY, CLEAR_COMPAT, "compat_url IN ($marks)", args)
        }
        return released
    }

    /** Every row's values off (`delete("compat_history", null)`). */
    fun releaseAll(sql: ClassicSql): Int {
        sql.delete(POSITION, "mode = '$MODE'", null)
        val deleted = sql.delete(ENTRY, "in_app = 0 AND in_compat = 1", null)
        return deleted + sql.update(ENTRY, CLEAR_COMPAT, "in_compat = 1", null)
    }

    /** A board's rows off before its compat_board row goes (today's ON DELETE CASCADE; design 3-3). No deletion marks. */
    fun releaseBoard(sql: ClassicSql, boardKey: String): Int = release(sql, urlsWhere(sql, "compat_board_key = ?", arrayOf(boardKey)))

    /** repairCanonicalBoards: the rows follow the corrected key (today's `UPDATE compat_history SET board_key`). */
    fun moveBoardKey(sql: ClassicSql, fromKey: String, toKey: String) {
        sql.update(ENTRY, ContentValues().apply { put("compat_board_key", toKey) }, "compat_board_key = ?", arrayOf(fromKey))
    }

    /** Design 4-3: over [trigger] rows, the oldest by (compat_last_visited_at, compat_url) off until [after] are left. */
    fun trim(sql: ClassicSql, trigger: Int, after: Int) {
        val count = count(sql)
        if (count <= trigger.toLong()) return
        release(
            sql,
            urlsWhere(
                sql, "in_compat = 1 ORDER BY compat_last_visited_at ASC, compat_url ASC LIMIT ?",
                arrayOf((count - after.toLong()).coerceAtLeast(0L).toString()),
            ),
        )
    }

    // ---- the deletion marks (design 4-1): today's five functions on history_tombstone, side 'compat' ----

    fun hasTombstone(sql: ClassicSql, canonicalUrl: String): Boolean = tombstoneAt(sql, canonicalUrl) != null

    fun tombstoneAt(sql: ClassicSql, canonicalUrl: String): Long? = sql.rawQuery(
        "SELECT deleted_at FROM $TOMBSTONE WHERE side = '$SIDE' AND identity = ? LIMIT 1", arrayOf(canonicalUrl),
    ).use { c -> if (c.moveToFirst()) c.getLong(0) else null }

    fun putTombstone(sql: ClassicSql, canonicalUrl: String, nowMillis: Long) {
        sql.insertWithOnConflict(TOMBSTONE, null, ContentValues().apply {
            put("side", SIDE); put("identity", canonicalUrl); put("deleted_at", nowMillis); put("last_visited_at", 0L)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun trimTombstones(sql: ClassicSql, keep: Int) {
        // The clear's own mark is never trimmed (AndroidCompatibilityStore.upsertHistory reads it).
        sql.execSQL(
            "DELETE FROM $TOMBSTONE WHERE side = '$SIDE' AND identity IN (SELECT identity FROM $TOMBSTONE WHERE side = '$SIDE' " +
                "AND identity != ? ORDER BY deleted_at DESC, identity DESC LIMIT -1 OFFSET ?)",
            arrayOf<Any>(com.valoser.futacha.shared.classic.CLASSIC_HISTORY_CLEARED_MARKER, keep),
        )
    }

    /** Every compat tombstone whose identity starts with [prefix] (compared as text: no LIKE wildcards). */
    fun deleteTombstonesStartingWith(sql: ClassicSql, prefix: String) {
        sql.delete(TOMBSTONE, "side = '$SIDE' AND substr(identity, 1, ?) = ?", arrayOf(prefix.length.toString(), prefix))
    }

    fun deleteTombstone(sql: ClassicSql, canonicalUrl: String) {
        sql.delete(TOMBSTONE, "side = '$SIDE' AND identity = ?", arrayOf(canonicalUrl))
    }

    // ---- which row (design 2-1) ----

    /** The identity of the row [entry]'s values go on, made ready (moved or created) inside the transaction. */
    private fun rowFor(sql: ClassicSql, entry: ClassicHistoryEntry): String {
        val url = entry.canonicalUrl
        val holding = sql.rawQuery("SELECT identity, in_app FROM $ENTRY WHERE compat_url = ?", arrayOf(url))
            .use { c -> if (c.moveToFirst()) c.getString(0) to c.getInt(1) else null }
        if (holding != null && !(holding.first.startsWith(OWN_ROW_PREFIX) && holding.second == 0)) return holding.first
        val appRow = sql.rawQuery(
            "SELECT identity FROM $ENTRY WHERE in_app = 1 AND canonical_thread_url = ? AND compat_url IS NULL ORDER BY sort_key, identity LIMIT 1",
            arrayOf(url),
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null }
        if (holding != null) {
            if (appRow == null) return holding.first
            // Design 2-1 (4): futacha's row of the URL came later; the values move to it with the position (written
            // again by the caller) and the row of its own goes.
            sql.delete(POSITION, "identity = ? AND mode = '$MODE'", arrayOf(holding.first))
            sql.delete(ENTRY, "identity = ?", arrayOf(holding.first))
            return appRow
        }
        return appRow ?: ownRow(sql, entry)
    }

    /** Design 2-1 (3): `compat::<URL>`, created with futacha's columns at their defaults, or taken as it is. */
    private fun ownRow(sql: ClassicSql, entry: ClassicHistoryEntry): String {
        var n = 0
        while (true) {
            val identity = OWN_ROW_PREFIX + entry.canonicalUrl + (if (n == 0) "" else "::$n")
            val existing = sql.rawQuery("SELECT compat_url IS NULL FROM $ENTRY WHERE identity = ?", arrayOf(identity))
                .use { c -> if (c.moveToFirst()) c.getInt(0) == 1 else null }
            when (existing) {
                null -> {
                    sql.insertOrThrow(ENTRY, null, ContentValues().apply {
                        put("identity", identity); put("sort_key", 0L)
                        put("thread_id", entry.threadNo); put("board_id", entry.boardKey)
                        put("board_url", ""); put("board_name", ""); put("title", ""); put("title_image_url", "")
                        put("last_visited_at", 0L); put("reply_count", 0)
                        put("last_read_item_index", 0); put("last_read_item_offset", 0)
                        put("has_auto_save", 0); put("auto_refresh_disabled", 0); put("has_self_post", 0)
                        put("in_app", 0); put("in_compat", 0)
                    })
                    return identity
                }
                true -> return identity
                false -> n++
            }
        }
    }

    private fun urlsWhere(sql: ClassicSql, where: String, args: Array<String>): List<String> =
        sql.rawQuery("SELECT compat_url FROM $ENTRY WHERE compat_url IS NOT NULL AND $where", args)
            .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
}
