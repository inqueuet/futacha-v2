package com.valoser.futacha.shared.state.classicstore

import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.util.lowerHex
import android.content.ContentValues
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.boardIdentity
import com.valoser.futacha.shared.state.shareddata.sharedBoardKey
import com.valoser.futacha.shared.model.BoardSummary
import java.security.MessageDigest

/**
 * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §2, §2-1): both board lists in compat_board's rows, version 16.
 *
 * - The compatibility list: the `compat_listed = 1` rows by `sort_order, board_key`, the five columns as before.
 * - The AppState list: the rows whose `app_position` is not NULL, by `app_position` (0, 1, 2... with no gap), each
 *   `BoardSummary(app_id, app_name, app_category, app_url, app_description, app_pinned)`. Nothing is made up from a
 *   compatibility row and nothing is hidden: what the list holds is what the sync computation wrote.
 *
 * [writeAppBoards] ties each AppState board to a row: the `compat_listed = 1` row with its `sharedBoardKey(url, false)`
 * not yet tied, else (the benchmark's overlap) one with the same `original_url` not yet tied, else a
 * `compat_listed = 0` row of its own ([appOnlyKey]). Any pair of lists written and read again comes back the same
 * (CompatAppBoardRowsTest). Runs inside the caller's transaction, on Room only (design §0-5: a file left at 14 has no
 * such columns).
 */
internal object ClassicAppBoardRows {
    const val APP_ONLY_KEY_PREFIX = "app_board_"
    const val APP_ONLY_URL_PREFIX = "app:"

    /**
     * Design §3-1 5: written wherever the AppState list is written to the table (a write, a pass, a restore, the
     * benchmark's receiver): the first screen's `seedIfEmpty` does not seed over it, as today with `boards_json`.
     */
    const val APP_BOARDS_INITIALIZED_KEY = "app.boards.initialized"

    fun markAppBoardsInitialized(sql: ClassicSql) {
        sql.insertWithOnConflict("compat_metadata", null, ContentValues().apply {
            put("key", APP_BOARDS_INITIALIZED_KEY); put("value", "1")
        }, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun appBoardsInitialized(sql: ClassicSql): Boolean =
        sql.longForQuery("SELECT COUNT(*) FROM compat_metadata WHERE key = ?", arrayOf(APP_BOARDS_INITIALIZED_KEY)) > 0

    private val APP_COLUMNS = arrayOf("board_key", "app_position", "app_id", "app_name", "app_url", "app_category", "app_description", "app_pinned")

    /** The compatibility list (what `readBoards` returns once it reads only `compat_listed = 1`, design §2-1). */
    fun readCompatBoards(sql: ClassicSql): List<ClassicBoard> = sql.query(
        "compat_board",
        arrayOf("board_key", "name", "canonical_url", "original_url", "sort_order"),
        "compat_listed = 1", null, null, null, "sort_order ASC, board_key ASC",
    ).use { c ->
        buildList { while (c.moveToNext()) add(ClassicBoard(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getInt(4))) }
    }

    fun readAppBoards(sql: ClassicSql): List<BoardSummary> = sql.query(
        "compat_board",
        arrayOf("app_id", "app_name", "app_category", "app_url", "app_description", "app_pinned"),
        "app_position IS NOT NULL", null, null, null, "app_position ASC",
    ).use { c ->
        buildList {
            while (c.moveToNext()) {
                add(BoardSummary(
                    id = c.getString(0).orEmpty(), name = c.getString(1).orEmpty(), category = c.getString(2).orEmpty(),
                    url = c.getString(3).orEmpty(), description = c.getString(4).orEmpty(), pinned = c.getInt(5) != 0,
                ))
            }
        }
    }

    /**
     * The `compat_listed = 0` row's key for an AppState board at [url]: `app_board_` and the first 32 hex digits of the
     * SHA-256 of its `boardIdentity`. [taken] holds the keys already given in this write: a second board of the same
     * identity gets its [position] after the hash (design §2).
     */
    fun appOnlyKey(url: String, position: Int, taken: Set<String>): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(boardIdentity(url).encodeToByteArray())
        val base = APP_ONLY_KEY_PREFIX + digest.lowerHex().cutText(32)
        return if (base !in taken) base else "${base}_$position"
    }

    private data class AppRow(val position: Int?, val board: BoardSummary?)

    private fun boardHoldsTabs(sql: ClassicSql, key: String): Boolean =
        sql.query("compat_tab", arrayOf("tab_key"), "board_key = ?", arrayOf(key), null, null, null, "1").use { it.moveToFirst() }

    /**
     * Writes [boards] as the AppState list. Only rows whose AppState columns change are written; a `compat_listed = 0`
     * row no board is tied to any more is deleted (design §3-1 4). The compatibility columns of the `compat_listed = 1`
     * rows are never touched. Returns the number of rows written or deleted.
     */
    /** [historyOnTable]: 12-S7 (design 3-3) - an app-only row's history leaves with it, as the cascade took it. */
    fun writeAppBoards(sql: ClassicSql, boards: List<BoardSummary>, historyOnTable: Boolean = false): Int {
        val listed = mutableListOf<Pair<String, String>>() // key, original_url
        val current = mutableMapOf<String, AppRow>()
        val appOnly = mutableSetOf<String>()
        sql.query("compat_board", APP_COLUMNS + arrayOf("compat_listed", "original_url"), null, null, null, null, "sort_order ASC, board_key ASC").use { c ->
            while (c.moveToNext()) {
                val key = c.getString(0)
                val position = if (c.isNull(1)) null else c.getInt(1)
                current[key] = AppRow(position, position?.let {
                    BoardSummary(c.getString(2).orEmpty(), c.getString(3).orEmpty(), c.getString(5).orEmpty(), c.getString(4).orEmpty(), c.getString(6).orEmpty(), c.getInt(7) != 0)
                })
                if (c.getInt(8) == 1) listed += key to c.getString(9) else appOnly += key
            }
        }
        val listedKeys = listed.mapTo(mutableSetOf()) { it.first }
        val tied = mutableSetOf<String>()
        val wanted = LinkedHashMap<String, AppRow>()
        boards.forEachIndexed { position, board ->
            val byKey = sharedBoardKey(board.url, compatHoldsNonOfficial = false)?.takeIf { it in listedKeys && it !in tied }
            val byOriginal = byKey ?: listed.firstOrNull { (key, original) -> key !in tied && original == board.url }?.first
            val key = byOriginal ?: appOnlyKey(board.url, position, tied + listedKeys)
            tied += key
            wanted[key] = AppRow(position, board)
        }
        var written = 0
        for ((key, row) in current) {
            if (key in wanted) continue
            if (key in appOnly) {
                // A board row's removal cascades to its tabs and their unsent drafts: an app-only row goes only while no
                // tab hangs on it (tabs are opened on listed boards only, so this holds; the check keeps it so).
                if (!boardHoldsTabs(sql, key)) {
                    if (historyOnTable) ClassicHistoryRows.releaseBoard(sql, key)
                    written += sql.delete("compat_board", "board_key = ?", arrayOf(key))
                }
            } else if (row.position != null) {
                written += sql.update("compat_board", appValues(null, null), "board_key = ?", arrayOf(key))
            }
        }
        for ((key, row) in wanted) {
            val board = checkNotNull(row.board)
            val before = current[key]
            if (before == null) {
                val values = appValues(row.position, board).apply {
                    put("board_key", key)
                    put("name", board.name)
                    put("canonical_url", APP_ONLY_URL_PREFIX + key.removePrefix(APP_ONLY_KEY_PREFIX))
                    put("original_url", board.url)
                    put("sort_order", 0)
                    put("compat_listed", 0)
                }
                sql.insertOrThrow("compat_board", null, values)
                written++
            } else if (before != row) {
                val values = appValues(row.position, board)
                if (key in appOnly) {
                    values.put("name", board.name)
                    values.put("original_url", board.url)
                }
                written += sql.update("compat_board", values, "board_key = ?", arrayOf(key))
            }
        }
        return written
    }

    /** The AppState board tied to the row of [boardKey] and its position, or null when none is. */
    private fun appBoardOf(sql: ClassicSql, boardKey: String): Pair<Int, BoardSummary>? = sql.query(
        "compat_board", APP_COLUMNS, "board_key = ? AND app_position IS NOT NULL", arrayOf(boardKey), null, null, null,
    ).use { c ->
        if (!c.moveToFirst()) null
        else c.getInt(1) to BoardSummary(c.getString(2).orEmpty(), c.getString(3).orEmpty(), c.getString(5).orEmpty(), c.getString(4).orEmpty(), c.getString(6).orEmpty(), c.getInt(7) != 0)
    }

    private fun allKeys(sql: ClassicSql): Set<String> =
        sql.query("compat_board", arrayOf("board_key"), null, null, null, null, null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    private fun insertAppOnly(sql: ClassicSql, position: Int, board: BoardSummary) {
        val key = appOnlyKey(board.url, position, allKeys(sql))
        sql.insertOrThrow("compat_board", null, appValues(position, board).apply {
            put("board_key", key)
            put("name", board.name)
            put("canonical_url", APP_ONLY_URL_PREFIX + key.removePrefix(APP_ONLY_KEY_PREFIX))
            put("original_url", board.url)
            put("sort_order", 0)
            put("compat_listed", 0)
        })
    }

    /**
     * Design §2 (S6R-C3): before the compatibility row of [boardKey] is deleted, the AppState board tied to it moves to
     * a `compat_listed = 0` row of its own, in the same transaction. Whether the AppState list loses it is the next
     * pass's decision, as today (the benchmark's tutorial on img's key stays when img's row goes).
     */
    fun moveAppBoardOff(sql: ClassicSql, boardKey: String) {
        val (position, board) = appBoardOf(sql, boardKey) ?: return
        sql.update("compat_board", appValues(null, null), "board_key = ?", arrayOf(boardKey))
        insertAppOnly(sql, position, board)
    }

    /**
     * Design §2: repairCanonicalBoards moved the row of [fromKey] to [toKey] (only the five columns); the AppState
     * board tied to it goes along. When [toKey]'s row already has one, it moves to a `compat_listed = 0` row instead.
     */
    fun carryAppBoard(sql: ClassicSql, fromKey: String, toKey: String) {
        val (position, board) = appBoardOf(sql, fromKey) ?: return
        sql.update("compat_board", appValues(null, null), "board_key = ?", arrayOf(fromKey))
        if (appBoardOf(sql, toKey) == null && sql.update("compat_board", appValues(position, board), "board_key = ?", arrayOf(toKey)) == 1) return
        insertAppOnly(sql, position, board)
    }

    private fun appValues(position: Int?, board: BoardSummary?) = ContentValues().apply {
        if (position == null) putNull("app_position") else put("app_position", position)
        if (board == null) {
            putNull("app_id"); putNull("app_name"); putNull("app_url")
            put("app_category", ""); put("app_description", ""); put("app_pinned", 0)
        } else {
            put("app_id", board.id); put("app_name", board.name); put("app_url", board.url)
            put("app_category", board.category); put("app_description", board.description); put("app_pinned", if (board.pinned) 1 else 0)
        }
    }
}
