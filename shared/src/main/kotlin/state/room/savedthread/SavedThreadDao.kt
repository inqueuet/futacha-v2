package com.valoser.futacha.shared.state.room.savedthread

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

/**
 * 12-S2 (design part 2, 1-1 and 4-2): the auto-save index tables' operations. Blocking calls, made on a worker thread
 * inside [SavedThreadTablesAccess.inTransaction]. No Flow, no InvalidationTracker (design 1-7): the repository keeps
 * what it wrote in memory, as it keeps index.json's parsed copy.
 */
@Dao
interface SavedThreadDao {
    @Query("SELECT * FROM saved_thread ORDER BY sort_key, resolved_storage_id")
    fun rows(): List<SavedThreadEntity>

    @Query("SELECT COUNT(*) FROM saved_thread")
    fun rowCount(): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertRows(rows: List<SavedThreadEntity>)

    @Update(onConflict = OnConflictStrategy.ABORT)
    fun updateRows(rows: List<SavedThreadEntity>): Int

    @Query("UPDATE saved_thread SET sort_key = :sortKey WHERE resolved_storage_id = :resolvedStorageId")
    fun setSortKey(resolvedStorageId: String, sortKey: Long): Int

    /** At most [SavedThreadTablesAccess.MAX_VARIABLES] ids a call. */
    @Query("DELETE FROM saved_thread WHERE resolved_storage_id IN (:resolvedStorageIds)")
    fun deleteRows(resolvedStorageIds: List<String>): Int

    @Query("DELETE FROM saved_thread")
    fun deleteAllRows(): Int

    @Query("SELECT value FROM saved_thread_meta WHERE `key` = :key")
    fun meta(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun setMeta(meta: SavedThreadMetaEntity)

    @Query("DELETE FROM saved_thread_meta WHERE `key` = :key")
    fun deleteMeta(key: String): Int

    @Query("SELECT * FROM saved_thread_folder_identity")
    fun folderIdentities(): List<SavedThreadFolderIdentityEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putFolderIdentities(identities: List<SavedThreadFolderIdentityEntity>)

    /** At most [SavedThreadTablesAccess.MAX_VARIABLES] ids a call. */
    @Query("DELETE FROM saved_thread_folder_identity WHERE storage_id IN (:storageIds)")
    fun deleteFolderIdentities(storageIds: List<String>): Int

    /** What is kept for [source], without the bytes (read those with [skippedRawPart]). */
    @Query("SELECT name, reason, length(raw) AS size FROM saved_thread_skipped WHERE source = :source ORDER BY name")
    fun skipped(source: String): List<SavedThreadSkippedSummary>

    /** [length] bytes of a kept entry from [offset] (0-based); fewer at its end. */
    @Query("SELECT substr(raw, :offset + 1, :length) FROM saved_thread_skipped WHERE source = :source AND name = :name")
    fun skippedRawPart(source: String, name: String, offset: Int, length: Int): ByteArray?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertSkipped(skipped: List<SavedThreadSkippedEntity>)

    @Query("DELETE FROM saved_thread_skipped WHERE source = :source")
    fun deleteSkipped(source: String): Int
}

/** A row of saved_thread_skipped without its bytes. */
data class SavedThreadSkippedSummary(val name: String, val reason: String, val size: Int)

/**
 * The auto-save index tables as the repository sees them: the DAO and a transaction on the connection the tables live
 * on, without knowing which file that is (design 1-1).
 */
interface SavedThreadTablesAccess {
    val dao: SavedThreadDao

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
