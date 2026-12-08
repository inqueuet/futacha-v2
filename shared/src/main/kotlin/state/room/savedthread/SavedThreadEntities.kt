package com.valoser.futacha.shared.state.room.savedthread

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * 12-S2 (design part 2, 4-2): the auto-save index (the app's own `autosaved_threads`) in tables of the user's database.
 *
 * The file is never made by Room (design 1-2): CompatSchema15 creates these tables in the 14 -> 15 transaction with
 * the SQL Room expects ([SavedThreadTables.createStatements]; FutachaDatabaseSchemaTest compares it with 15.json and
 * opens the result with Room's schema check).
 *
 * Every field of SavedThread is a column (SavedThreadEntitySchemaTest fails when a field is added without one).
 * Nullability follows the model: a non-null field is NOT NULL.
 */

@Entity(
    tableName = SavedThreadTables.THREAD,
    indices = [
        Index(value = ["saved_at"], name = "saved_thread_saved_at_idx", orders = [Index.Order.DESC]),
        Index(value = ["storage_id"], name = "saved_thread_storage_idx"),
        Index(value = ["purge_identity"], name = "saved_thread_identity_idx"),
    ],
)
data class SavedThreadEntity(
    /** The key today's reader drops duplicates by: the resolved storage id (never null). */
    @PrimaryKey @ColumnInfo(name = "resolved_storage_id") val resolvedStorageId: String,
    /** The index's order (today: newest savedAt first after an add, the order read otherwise). */
    @ColumnInfo(name = "sort_key") val sortKey: Long,
    @ColumnInfo(name = "thread_id") val threadId: String,
    @ColumnInfo(name = "board_id") val boardId: String,
    @ColumnInfo(name = "board_name") val boardName: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "storage_id") val storageId: String?,
    @ColumnInfo(name = "thumbnail_path") val thumbnailPath: String?,
    @ColumnInfo(name = "saved_at") val savedAt: Long,
    @ColumnInfo(name = "post_count") val postCount: Int,
    @ColumnInfo(name = "image_count") val imageCount: Int,
    @ColumnInfo(name = "video_count") val videoCount: Int,
    @ColumnInfo(name = "total_size") val totalSize: Long,
    /** SaveStatus by name. */
    @ColumnInfo(name = "status") val status: String,
    @ColumnInfo(name = "incomplete_media_count") val incompleteMediaCount: Int,
    @ColumnInfo(name = "html_missing") val htmlMissing: Int,
    @ColumnInfo(name = "continuation_stalled_at") val continuationStalledAt: Long,
    @ColumnInfo(name = "media_size") val mediaSize: Long?,
    @ColumnInfo(name = "media_evicted") val mediaEvicted: Int,
    /** Today's identity for deletions (autoSaveRetentionKey: both trimmed, the board lower-cased, joined by \0). */
    @ColumnInfo(name = "purge_identity") val purgeIdentity: String,
)

/** Small values of the index: last_updated and total_size (the index's own copies), import_failures. */
@Entity(tableName = SavedThreadTables.META)
data class SavedThreadMetaEntity(
    @PrimaryKey @ColumnInfo(name = "key") val key: String,
    @ColumnInfo(name = "value") val value: String,
)

/**
 * Design 4-5 (0-2 5): what the orphan scan read from a thread folder's metadata.json - its deletion identity - kept
 * across starts; read again only when the file's modification time changed.
 */
@Entity(tableName = SavedThreadTables.FOLDER_IDENTITY)
data class SavedThreadFolderIdentityEntity(
    @PrimaryKey @ColumnInfo(name = "storage_id") val storageId: String,
    @ColumnInfo(name = "purge_identity") val purgeIdentity: String,
    @ColumnInfo(name = "metadata_mtime") val metadataMtime: Long,
)

/** What the import could not keep, as it was instead of being dropped (design 4-4; the shape of history_skipped). */
@Entity(tableName = SavedThreadTables.SKIPPED, primaryKeys = ["source", "name"])
data class SavedThreadSkippedEntity(
    @ColumnInfo(name = "source") val source: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "reason") val reason: String,
    @ColumnInfo(name = "raw", typeAffinity = ColumnInfo.BLOB) val raw: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is SavedThreadSkippedEntity && source == other.source && name == other.name && reason == other.reason && raw.contentEquals(other.raw)

    override fun hashCode(): Int = ((source.hashCode() * 31 + name.hashCode()) * 31 + reason.hashCode()) * 31 + raw.contentHashCode()
}

object SavedThreadTables {
    const val THREAD = "saved_thread"
    const val META = "saved_thread_meta"
    const val FOLDER_IDENTITY = "saved_thread_folder_identity"
    const val SKIPPED = "saved_thread_skipped"
    const val META_LAST_UPDATED = "last_updated"
    const val META_TOTAL_SIZE = "total_size"
    const val META_IMPORT_FAILURES = "import_failures"
    /** room_import's source name, saved_thread_skipped's source and the folder under `pre-room/<number>/` (design 1-3). */
    const val SOURCE = "autosave_index"

    /** Run by CompatSchema15 in the 14 -> 15 transaction: the SQL Room's schema check expects for the entities above. */
    val createStatements = listOf(
        "CREATE TABLE IF NOT EXISTS `saved_thread` (`resolved_storage_id` TEXT NOT NULL, `sort_key` INTEGER NOT NULL, " +
            "`thread_id` TEXT NOT NULL, `board_id` TEXT NOT NULL, `board_name` TEXT NOT NULL, `title` TEXT NOT NULL, " +
            "`storage_id` TEXT, `thumbnail_path` TEXT, `saved_at` INTEGER NOT NULL, `post_count` INTEGER NOT NULL, " +
            "`image_count` INTEGER NOT NULL, `video_count` INTEGER NOT NULL, `total_size` INTEGER NOT NULL, `status` TEXT NOT NULL, " +
            "`incomplete_media_count` INTEGER NOT NULL, `html_missing` INTEGER NOT NULL, `continuation_stalled_at` INTEGER NOT NULL, " +
            "`media_size` INTEGER, `media_evicted` INTEGER NOT NULL, `purge_identity` TEXT NOT NULL, PRIMARY KEY(`resolved_storage_id`))",
        "CREATE INDEX IF NOT EXISTS `saved_thread_saved_at_idx` ON `saved_thread` (`saved_at` DESC)",
        "CREATE INDEX IF NOT EXISTS `saved_thread_storage_idx` ON `saved_thread` (`storage_id`)",
        "CREATE INDEX IF NOT EXISTS `saved_thread_identity_idx` ON `saved_thread` (`purge_identity`)",
        "CREATE TABLE IF NOT EXISTS `saved_thread_meta` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))",
        "CREATE TABLE IF NOT EXISTS `saved_thread_folder_identity` (`storage_id` TEXT NOT NULL, `purge_identity` TEXT NOT NULL, " +
            "`metadata_mtime` INTEGER NOT NULL, PRIMARY KEY(`storage_id`))",
        "CREATE TABLE IF NOT EXISTS `saved_thread_skipped` (`source` TEXT NOT NULL, `name` TEXT NOT NULL, `reason` TEXT NOT NULL, " +
            "`raw` BLOB NOT NULL, PRIMARY KEY(`source`, `name`))",
    )
}
