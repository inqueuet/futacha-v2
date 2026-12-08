package com.valoser.futacha.shared.state.room.rowset

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * 12-S4 (design part 2, 1-1 and 5): the row-set tables' operations. Blocking calls, made on a worker thread inside a
 * transaction of the tables' access. No Flow, no InvalidationTracker (design 1-7). watch_result is written by the
 * compatibility store on its own connection (its preference rows' place), not through here.
 */
@Dao
interface RowSetDao {
    @Query("SELECT * FROM own_post ORDER BY inserted_seq")
    fun ownPosts(): List<OwnPostEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertOwnPosts(rows: List<OwnPostEntity>)

    @Query("DELETE FROM own_post WHERE thread_key = :threadKey AND post_no = :postNo")
    fun deleteOwnPost(threadKey: String, postNo: String): Int

    @Query("DELETE FROM own_post")
    fun deleteAllOwnPosts(): Int

    @Query("SELECT * FROM watch_result ORDER BY slot")
    fun watchResults(): List<WatchResultEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertWatchResults(rows: List<WatchResultEntity>)

    @Query("DELETE FROM watch_result")
    fun deleteAllWatchResults(): Int

    /** The order today's ledger keeps: by time, a tie in the order the entries were added. */
    @Query("SELECT * FROM watch_alert_ledger ORDER BY notified_at, rowid")
    fun ledger(): List<WatchAlertLedgerEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertLedger(rows: List<WatchAlertLedgerEntity>)

    @Query("DELETE FROM watch_alert_ledger WHERE identity_key = :identityKey")
    fun deleteLedger(identityKey: String): Int

    @Query("DELETE FROM watch_alert_ledger")
    fun deleteAllLedger(): Int

    @Query("SELECT import_failures FROM row_set_meta WHERE source = :source")
    fun importFailures(source: String): Int?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun setImportFailures(meta: RowSetMetaEntity)

    @Query("DELETE FROM row_set_meta WHERE source = :source")
    fun deleteImportFailures(source: String): Int
}

/** 12-S4: the row-set tables without knowing which file they are in (design 1-1). */
interface RowSetTablesAccess {
    val dao: RowSetDao

    /** Runs [block] in one transaction; it commits when [block] returns and rolls back when it throws. */
    fun <T> inTransaction(block: () -> T): T

    /** room_import's mark for [source], or null (design 1-3; not an entity). */
    fun importMark(source: String): Long?

    /** Writes room_import's mark for [source]; only inside [inTransaction], with the rows it marks. */
    fun writeImportMark(source: String, nowMillis: Long, rows: Int)

    /** The database's creation number (room_migration_state), for `pre-room/<number>/`. */
    fun creationNumber(): String?
}
