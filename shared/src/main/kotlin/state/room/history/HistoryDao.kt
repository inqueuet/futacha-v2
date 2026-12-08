package com.valoser.futacha.shared.state.room.history

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert

/**
 * 12-S3 (design part 2, 1-1 and 3-4): the history tables' operations. Blocking calls, made on an I/O thread inside
 * [HistoryTablesAccess.inTransaction]. No Flow, no InvalidationTracker, no upsert of the rows the screens see (design
 * 1-7): the store keeps what it wrote in memory and emits once after each write, as the file store does.
 */
@Dao
interface HistoryDao {
    /** futacha's list (12-S7 3-1: the rows in_app = 1; としあき(仮)'s values on them are the caller's to ignore). */
    @Query("SELECT * FROM history_entry WHERE in_app = 1 ORDER BY sort_key, identity")
    fun entries(): List<HistoryEntryEntity>

    @Query("SELECT COUNT(*) FROM history_entry WHERE in_app = 1")
    fun entryCount(): Int

    /** Rows holding としあき(仮)'s values (12-S7): the 12-S3 import does not run over them. */
    @Query("SELECT COUNT(*) FROM history_entry WHERE in_compat = 1")
    fun compatEntryCount(): Int

    /**
     * Whole rows, compat_* included: only the 12-S3 import writes this way, into an empty table
     * (HistoryDaoWritesTest). Everything else writes [HistoryAppColumns].
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertEntries(entries: List<HistoryEntryEntity>)

    /**
     * 12-S7 (design 3-1): adds futacha's rows, or takes over a row of the same identity that only としあき(仮)'s list
     * holds (its AppState columns and in_app = 1 are written; in_compat and compat_* stay).
     */
    @Upsert(entity = HistoryEntryEntity::class)
    fun upsertAppColumns(rows: List<HistoryAppColumns>)

    /** 12-S7 (design 3-1): futacha's columns only. */
    @Update(entity = HistoryEntryEntity::class, onConflict = OnConflictStrategy.ABORT)
    fun updateAppColumns(rows: List<HistoryAppColumns>): Int

    @Query("UPDATE history_entry SET sort_key = :sortKey WHERE identity = :identity")
    fun setSortKey(identity: String, sortKey: Long): Int

    /**
     * 12-S7 (design 3-1): futacha's side leaves these rows. A row としあき(仮)'s list holds stays, with in_app = 0 and
     * futacha's values set back to the defaults of design 2-1 (3) - nothing futacha removed stays in the file; the
     * other rows are deleted ([deleteRowsWithoutCompat], in the same transaction). At most
     * [HistoryTablesAccess.MAX_VARIABLES] identities a call.
     */
    @Query("UPDATE history_entry SET $LEAVE_APP_SIDE WHERE identity IN (:identities) AND in_compat = 1 AND in_app = 1")
    fun leaveAppSide(identities: List<String>): Int

    @Query("DELETE FROM history_entry WHERE identity IN (:identities) AND in_compat = 0")
    fun deleteRowsWithoutCompat(identities: List<String>): Int

    /** [leaveAppSide] for every row (an empty list), then [deleteAllRowsWithoutCompat]. */
    @Query("UPDATE history_entry SET $LEAVE_APP_SIDE WHERE in_compat = 1 AND in_app = 1")
    fun leaveAppSideAll(): Int

    @Query("DELETE FROM history_entry WHERE in_compat = 0")
    fun deleteAllRowsWithoutCompat(): Int

    /** The 12-S3 import only, after [compatEntryCount] is 0. */
    @Query("DELETE FROM history_entry")
    fun deleteAllEntries(): Int

    @Query("SELECT * FROM history_tombstone WHERE side = :side ORDER BY deleted_at DESC, last_visited_at DESC, identity")
    fun tombstones(side: String): List<HistoryTombstoneEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertTombstones(tombstones: List<HistoryTombstoneEntity>)

    @Query("DELETE FROM history_tombstone WHERE side = :side")
    fun deleteTombstones(side: String): Int

    @Query("SELECT value FROM history_meta WHERE `key` = :key")
    fun meta(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun setMeta(meta: HistoryMetaEntity)

    @Query("DELETE FROM history_meta WHERE `key` = :key")
    fun deleteMeta(key: String): Int

    /**
     * What is kept for [source], without the bytes: a kept entry may be over 2 MiB, more than a cursor window holds
     * (read those with [skippedRawPart]).
     */
    @Query("SELECT name, reason, length(raw) AS size FROM history_skipped WHERE source = :source ORDER BY name")
    fun skipped(source: String): List<HistorySkippedSummary>

    /** [length] bytes of a kept entry from [offset] (0-based); fewer at its end. */
    @Query("SELECT substr(raw, :offset + 1, :length) FROM history_skipped WHERE source = :source AND name = :name")
    fun skippedRawPart(source: String, name: String, offset: Int, length: Int): ByteArray?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertSkipped(skipped: List<HistorySkippedEntity>)

    @Query("DELETE FROM history_skipped WHERE source = :source")
    fun deleteSkipped(source: String): Int
}

/**
 * 12-S7 (design 3-1): futacha's values set back to design 2-1 (3)'s defaults when its side leaves a row としあき(仮)'s
 * list keeps. thread_id, board_id and sort_key stay (design 2-3); no list shows the row and it has no URL of futacha's.
 */
private const val LEAVE_APP_SIDE = "in_app = 0, board_url = '', board_name = '', title = '', title_image_url = '', " +
    "last_visited_at = 0, reply_count = 0, last_read_item_index = 0, last_read_item_offset = 0, last_read_post_id = NULL, " +
    "has_auto_save = 0, auto_refresh_disabled = 0, last_confirmed_alive_at = NULL, has_self_post = 0, " +
    "last_self_post_at = NULL, thread_status = NULL, viewed_post_count = NULL, viewed_last_post_id = NULL, " +
    "viewed_at = NULL, canonical_thread_url = NULL"

/**
 * The history tables as the store sees them: the DAO and a transaction on the connection the tables live on. It does
 * not know which file that is (design 1-1: if the stop condition 2 moves the new tables to a file of their own, only
 * the implementation changes).
 */
/** A row of history_skipped without its bytes. */
data class HistorySkippedSummary(val name: String, val reason: String, val size: Int)

interface HistoryTablesAccess {
    val dao: HistoryDao

    /** Runs [block] in one transaction; it commits when [block] returns and rolls back when it throws. */
    fun <T> inTransaction(block: () -> T): T

    /** room_import's mark for [source], or null (design 1-3; not an entity). */
    fun importMark(source: String): Long?

    /** Writes room_import's mark for [source]; only inside [inTransaction], with the rows it marks. */
    fun writeImportMark(source: String, nowMillis: Long, rows: Int)

    /** The database's creation number (room_migration_state), for `pre-room/<number>/`. */
    fun creationNumber(): String?

    companion object {
        /** Bound variables per statement: SQLite before 3.32 (API < 31) allows 999. */
        const val MAX_VARIABLES = 900
    }
}

/**
 * Where the history tables are read and written: a view of the I/O pool that is not the one the stores' locks run on,
 * so `withContext` always moves to a worker thread (Room refuses the main thread; a lock taken undispatched on the
 * caller's thread would otherwise keep running there).
 */
internal val historyDatabaseDispatcher: kotlinx.coroutines.CoroutineDispatcher =
    com.valoser.futacha.shared.util.AppDispatchers.io.limitedParallelism(4)
