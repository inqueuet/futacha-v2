package com.valoser.futacha.shared.state.room.history

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * 12-S3 (design part 2, 3-2): the history tables in their final shape - 12-S7 uses them as they are (the per-side
 * marks in_app / in_compat and the tombstones' side are here from the start, so 12-S7 changes neither a key nor a
 * column of up to 20,000 rows).
 *
 * The file is never made by Room (design 1-2): CompatSchema15 creates these tables in the 14 -> 15 transaction with
 * the SQL Room expects ([HistoryTables.createStatements]; FutachaDatabaseSchemaTest opens the result with Room's
 * schema check). A default declared here is in that SQL too (Room compares a default the entity declares).
 *
 * Every field of ThreadHistoryEntry is a column (HistoryEntitySchemaTest fails when a field is added without one).
 * Nullability follows the model: a non-null field is NOT NULL.
 */

@Entity(
    tableName = HistoryTables.ENTRY,
    indices = [
        Index(value = ["sort_key"], name = "history_entry_sort_idx"),
        Index(value = ["last_visited_at"], name = "history_entry_visited_idx", orders = [Index.Order.DESC]),
        Index(value = ["canonical_thread_url"], name = "history_entry_canonical_idx"),
        // 12-S7 (docs/archive/v2-phase13-design-12-S7.md 2-1), version 17: としあき(仮)'s list on the same rows.
        Index(value = ["compat_url"], name = "history_entry_compat_url_idx", unique = true),
        Index(
            value = ["in_compat", "compat_last_visited_at", "compat_url"], name = "history_entry_compat_visited_idx",
            orders = [Index.Order.ASC, Index.Order.DESC, Index.Order.ASC],
        ),
        Index(value = ["compat_board_key"], name = "history_entry_compat_board_idx"),
    ],
)
data class HistoryEntryEntity(
    /** Today's identity (board|thread, else board URL|thread, else the thread; a fallback for a blank one). */
    @PrimaryKey @ColumnInfo(name = "identity") val identity: String,
    /** The order: moving to the front takes (smallest - 1), adding at the end (largest + 1). */
    @ColumnInfo(name = "sort_key") val sortKey: Long,
    @ColumnInfo(name = "thread_id") val threadId: String,
    @ColumnInfo(name = "board_id") val boardId: String,
    @ColumnInfo(name = "board_url") val boardUrl: String,
    @ColumnInfo(name = "board_name") val boardName: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "title_image_url") val titleImageUrl: String,
    @ColumnInfo(name = "last_visited_at") val lastVisitedAt: Long,
    @ColumnInfo(name = "reply_count") val replyCount: Int,
    @ColumnInfo(name = "last_read_item_index") val lastReadItemIndex: Int,
    @ColumnInfo(name = "last_read_item_offset") val lastReadItemOffset: Int,
    @ColumnInfo(name = "last_read_post_id") val lastReadPostId: String?,
    @ColumnInfo(name = "has_auto_save") val hasAutoSave: Int,
    @ColumnInfo(name = "auto_refresh_disabled") val autoRefreshDisabled: Int,
    @ColumnInfo(name = "last_confirmed_alive_at") val lastConfirmedAliveAt: Long?,
    @ColumnInfo(name = "has_self_post") val hasSelfPost: Int,
    @ColumnInfo(name = "last_self_post_at") val lastSelfPostAt: Long?,
    /** ThreadStatus as its JSON (null: not confirmed yet). */
    @ColumnInfo(name = "thread_status") val threadStatus: String?,
    @ColumnInfo(name = "viewed_post_count") val viewedPostCount: Int?,
    @ColumnInfo(name = "viewed_last_post_id") val viewedLastPostId: String?,
    @ColumnInfo(name = "viewed_at") val viewedAt: Long?,
    /** 12-S7's key to compat_history: today's canonical thread URL (null when the entry has none). */
    @ColumnInfo(name = "canonical_thread_url") val canonicalThreadUrl: String?,
    /** In futacha's list. Always 1 in 12-S3. */
    @ColumnInfo(name = "in_app", defaultValue = "1") val inApp: Int = 1,
    /** In としあき(仮)'s list (12-S7). Always 0 in 12-S3. */
    @ColumnInfo(name = "in_compat", defaultValue = "0") val inCompat: Int = 0,
    // 12-S7 (design 2-1), version 17: としあき(仮)'s values of this URL (today's compat_history columns); all null
    // when in_compat = 0. Kept apart from the AppState columns above: the two lists count and win differently.
    @ColumnInfo(name = "compat_url") val compatUrl: String? = null,
    @ColumnInfo(name = "compat_original_url") val compatOriginalUrl: String? = null,
    @ColumnInfo(name = "compat_board_key") val compatBoardKey: String? = null,
    @ColumnInfo(name = "compat_board_name") val compatBoardName: String? = null,
    @ColumnInfo(name = "compat_thread_no") val compatThreadNo: String? = null,
    @ColumnInfo(name = "compat_title") val compatTitle: String? = null,
    @ColumnInfo(name = "compat_thumbnail_url") val compatThumbnailUrl: String? = null,
    @ColumnInfo(name = "compat_reply_count") val classicReplyCount: Int? = null,
    @ColumnInfo(name = "compat_content_updated_at") val compatContentUpdatedAt: Long? = null,
    @ColumnInfo(name = "compat_last_visited_at") val compatLastVisitedAt: Long? = null,
    /** 1: the row's board was already missing from compat_board at the import (design 2-2); else null. */
    @ColumnInfo(name = "compat_orphan") val compatOrphan: Int? = null,
)

/**
 * 12-S7 (docs/archive/v2-phase13-design-12-S7.md 3-1): the AppState side of a history_entry row - every column but in_compat and
 * the compat_* ones. RoomHistoryStore writes rows only through this type (Room's partial-entity @Upsert / @Update), so
 * としあき(仮)'s values on the same row are never written over. [inApp] is always 1 here.
 */
data class HistoryAppColumns(
    @ColumnInfo(name = "identity") val identity: String,
    @ColumnInfo(name = "sort_key") val sortKey: Long,
    @ColumnInfo(name = "thread_id") val threadId: String,
    @ColumnInfo(name = "board_id") val boardId: String,
    @ColumnInfo(name = "board_url") val boardUrl: String,
    @ColumnInfo(name = "board_name") val boardName: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "title_image_url") val titleImageUrl: String,
    @ColumnInfo(name = "last_visited_at") val lastVisitedAt: Long,
    @ColumnInfo(name = "reply_count") val replyCount: Int,
    @ColumnInfo(name = "last_read_item_index") val lastReadItemIndex: Int,
    @ColumnInfo(name = "last_read_item_offset") val lastReadItemOffset: Int,
    @ColumnInfo(name = "last_read_post_id") val lastReadPostId: String?,
    @ColumnInfo(name = "has_auto_save") val hasAutoSave: Int,
    @ColumnInfo(name = "auto_refresh_disabled") val autoRefreshDisabled: Int,
    @ColumnInfo(name = "last_confirmed_alive_at") val lastConfirmedAliveAt: Long?,
    @ColumnInfo(name = "has_self_post") val hasSelfPost: Int,
    @ColumnInfo(name = "last_self_post_at") val lastSelfPostAt: Long?,
    @ColumnInfo(name = "thread_status") val threadStatus: String?,
    @ColumnInfo(name = "viewed_post_count") val viewedPostCount: Int?,
    @ColumnInfo(name = "viewed_last_post_id") val viewedLastPostId: String?,
    @ColumnInfo(name = "viewed_at") val viewedAt: Long?,
    @ColumnInfo(name = "canonical_thread_url") val canonicalThreadUrl: String?,
    @ColumnInfo(name = "in_app") val inApp: Int = 1,
)

/** The AppState side of this row (12-S7 3-1). */
fun HistoryEntryEntity.appColumns() = HistoryAppColumns(
    identity = identity, sortKey = sortKey, threadId = threadId, boardId = boardId, boardUrl = boardUrl,
    boardName = boardName, title = title, titleImageUrl = titleImageUrl, lastVisitedAt = lastVisitedAt,
    replyCount = replyCount, lastReadItemIndex = lastReadItemIndex, lastReadItemOffset = lastReadItemOffset,
    lastReadPostId = lastReadPostId, hasAutoSave = hasAutoSave, autoRefreshDisabled = autoRefreshDisabled,
    lastConfirmedAliveAt = lastConfirmedAliveAt, hasSelfPost = hasSelfPost, lastSelfPostAt = lastSelfPostAt,
    threadStatus = threadStatus, viewedPostCount = viewedPostCount, viewedLastPostId = viewedLastPostId,
    viewedAt = viewedAt, canonicalThreadUrl = canonicalThreadUrl, inApp = 1,
)

/** This row as futacha's side sees it: in_app 1, no としあき(仮) values (what RoomHistoryStore keeps in memory). */
fun HistoryEntryEntity.withoutCompat() = if (inCompat == 0 && compatUrl == null && compatOrphan == null && inApp == 1) this
else copy(
    inApp = 1, inCompat = 0, compatUrl = null, compatOriginalUrl = null, compatBoardKey = null, compatBoardName = null,
    compatThreadNo = null, compatTitle = null, compatThumbnailUrl = null, classicReplyCount = null,
    compatContentUpdatedAt = null, compatLastVisitedAt = null, compatOrphan = null,
)

/** 12-S7 (design 2-1, 4-3), version 17: a mode's reading position of a row, as that mode keeps it (raw JSON text). */
@Entity(tableName = HistoryTables.POSITION, primaryKeys = ["identity", "mode"])
data class HistoryPositionEntity(
    @ColumnInfo(name = "identity") val identity: String,
    @ColumnInfo(name = "mode") val mode: String,
    @ColumnInfo(name = "payload") val payload: String,
)

/** A deletion kept across restarts, per side ('app' in 12-S3; 12-S7 adds 'compat'). */
@Entity(tableName = HistoryTables.TOMBSTONE, primaryKeys = ["side", "identity"])
data class HistoryTombstoneEntity(
    @ColumnInfo(name = "side", defaultValue = "'app'") val side: String,
    @ColumnInfo(name = "identity") val identity: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long,
    @ColumnInfo(name = "last_visited_at") val lastVisitedAt: Long,
    /** Version 18: the deleted row's thread URL; null in a row from before and for a board that is not a site board. */
    @ColumnInfo(name = "thread_url") val threadUrl: String?,
)

/** Small values of the history: cleared_at (the last full clear), import_failures. */
@Entity(tableName = HistoryTables.META)
data class HistoryMetaEntity(
    @PrimaryKey @ColumnInfo(name = "key") val key: String,
    @ColumnInfo(name = "value") val value: String,
)

/** What the import could not read, kept as it was instead of being dropped (design 3-3). */
@Entity(tableName = HistoryTables.SKIPPED, primaryKeys = ["source", "name"])
data class HistorySkippedEntity(
    @ColumnInfo(name = "source") val source: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "reason") val reason: String,
    @ColumnInfo(name = "raw", typeAffinity = ColumnInfo.BLOB) val raw: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is HistorySkippedEntity && source == other.source && name == other.name && reason == other.reason && raw.contentEquals(other.raw)

    override fun hashCode(): Int = ((source.hashCode() * 31 + name.hashCode()) * 31 + reason.hashCode()) * 31 + raw.contentHashCode()
}

object HistoryTables {
    const val ENTRY = "history_entry"
    const val TOMBSTONE = "history_tombstone"
    const val META = "history_meta"
    const val SKIPPED = "history_skipped"
    /** 12-S7, version 17. */
    const val POSITION = "history_position"
    const val SIDE_APP = "app"
    const val META_CLEARED_AT = "cleared_at"
    /** The floor of the deletions dropped to keep the list short (PersistedHistoryTombstones.droppedBeforeMillis). */
    const val META_DROPPED_BEFORE = "dropped_before"
    /** The opens kept for the other mode (PersistedOtherModeOpens, as JSON), and one that could not be read, kept aside. */
    const val META_OTHER_MODE_OPENS = "other_mode_opens"
    const val META_OTHER_MODE_OPENS_UNREADABLE = "other_mode_opens_unreadable"
    const val META_IMPORT_FAILURES = "import_failures"
    /** room_import's source name, and history_skipped's source, for futacha's history (design 1-3). */
    const val SOURCE = "history"

    /** Run by CompatSchema15 in the 14 -> 15 transaction: the SQL Room's schema check expects for the entities above. */
    val createStatements = listOf(
        "CREATE TABLE IF NOT EXISTS `history_entry` (`identity` TEXT NOT NULL, `sort_key` INTEGER NOT NULL, " +
            "`thread_id` TEXT NOT NULL, `board_id` TEXT NOT NULL, `board_url` TEXT NOT NULL, `board_name` TEXT NOT NULL, " +
            "`title` TEXT NOT NULL, `title_image_url` TEXT NOT NULL, `last_visited_at` INTEGER NOT NULL, " +
            "`reply_count` INTEGER NOT NULL, `last_read_item_index` INTEGER NOT NULL, `last_read_item_offset` INTEGER NOT NULL, " +
            "`last_read_post_id` TEXT, `has_auto_save` INTEGER NOT NULL, `auto_refresh_disabled` INTEGER NOT NULL, " +
            "`last_confirmed_alive_at` INTEGER, `has_self_post` INTEGER NOT NULL, `last_self_post_at` INTEGER, " +
            "`thread_status` TEXT, `viewed_post_count` INTEGER, `viewed_last_post_id` TEXT, `viewed_at` INTEGER, " +
            "`canonical_thread_url` TEXT, `in_app` INTEGER NOT NULL DEFAULT 1, `in_compat` INTEGER NOT NULL DEFAULT 0, " +
            "PRIMARY KEY(`identity`))",
        "CREATE INDEX IF NOT EXISTS `history_entry_sort_idx` ON `history_entry` (`sort_key`)",
        "CREATE INDEX IF NOT EXISTS `history_entry_visited_idx` ON `history_entry` (`last_visited_at` DESC)",
        "CREATE INDEX IF NOT EXISTS `history_entry_canonical_idx` ON `history_entry` (`canonical_thread_url`)",
        "CREATE TABLE IF NOT EXISTS `history_tombstone` (`side` TEXT NOT NULL DEFAULT 'app', `identity` TEXT NOT NULL, " +
            "`deleted_at` INTEGER NOT NULL, `last_visited_at` INTEGER NOT NULL, PRIMARY KEY(`side`, `identity`))",
        "CREATE TABLE IF NOT EXISTS `history_meta` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))",
        "CREATE TABLE IF NOT EXISTS `history_skipped` (`source` TEXT NOT NULL, `name` TEXT NOT NULL, `reason` TEXT NOT NULL, " +
            "`raw` BLOB NOT NULL, PRIMARY KEY(`source`, `name`))",
    )

    /**
     * 12-S7 (design 2-1, 7), version 17: としあき(仮)'s columns on history_entry and the position table, empty. Run by
     * CompatSchema15.migration16To17. createStatements above stays version 15's shape (frozen).
     */
    val version17Statements = listOf(
        "ALTER TABLE `history_entry` ADD COLUMN `compat_url` TEXT",
        "ALTER TABLE `history_entry` ADD COLUMN `compat_original_url` TEXT",
        "ALTER TABLE `history_entry` ADD COLUMN `compat_board_key` TEXT",
        "ALTER TABLE `history_entry` ADD COLUMN `compat_board_name` TEXT",
        "ALTER TABLE `history_entry` ADD COLUMN `compat_thread_no` TEXT",
        "ALTER TABLE `history_entry` ADD COLUMN `compat_title` TEXT",
        "ALTER TABLE `history_entry` ADD COLUMN `compat_thumbnail_url` TEXT",
        "ALTER TABLE `history_entry` ADD COLUMN `compat_reply_count` INTEGER",
        "ALTER TABLE `history_entry` ADD COLUMN `compat_content_updated_at` INTEGER",
        "ALTER TABLE `history_entry` ADD COLUMN `compat_last_visited_at` INTEGER",
        "ALTER TABLE `history_entry` ADD COLUMN `compat_orphan` INTEGER",
        "CREATE UNIQUE INDEX IF NOT EXISTS `history_entry_compat_url_idx` ON `history_entry` (`compat_url`)",
        "CREATE INDEX IF NOT EXISTS `history_entry_compat_visited_idx` ON `history_entry` " +
            "(`in_compat` ASC, `compat_last_visited_at` DESC, `compat_url` ASC)",
        "CREATE INDEX IF NOT EXISTS `history_entry_compat_board_idx` ON `history_entry` (`compat_board_key`)",
        "CREATE TABLE IF NOT EXISTS `history_position` (`identity` TEXT NOT NULL, `mode` TEXT NOT NULL, " +
            "`payload` TEXT NOT NULL, PRIMARY KEY(`identity`, `mode`))",
    )

    /**
     * Version 18: a deletion keeps its thread URL beside its key, so a copy of the thread under another board id is
     * stopped too. Rows from before have none and match by their key alone. Run by CompatSchema15.migration17To18.
     */
    val version18Statements = listOf(
        "ALTER TABLE `history_tombstone` ADD COLUMN `thread_url` TEXT",
    )
}
