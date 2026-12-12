package com.valoser.futacha.shared.state.room.compat

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.RoomWarnings

/*
 * 12-S1 (design part 2, 2-1): the 21 compatibility tables in use, as Room entities, column for column as the version-14
 * schema writes them (AndroidCompatibilityStore's createStatements; app-android/src/androidTest/assets/
 * compatibility-schema/14.sql). Not read or written through Room yet.
 *
 * - TEXT and INTEGER stay TEXT and INTEGER (flags stay Int, JSON stays String); a column without NOT NULL is nullable.
 * - A DEFAULT is written with the SQL's own text. compat_history.last_visited_at and
 *   compat_catalog_preference.show_non_priority have one only in files upgraded across 9->10 / 8->9 (DEFAULT 0 / 1)
 *   and none in a new file, so the entity has none (Room does not compare a default the entity does not declare).
 * - Composite primary keys are in the table's order; Room does not check that order (12-S0 (8)), so
 *   FutachaDatabaseSchemaTest compares PRAGMA table_info's pk ordinals with 14.sql.
 * - The column UNIQUE of compat_board/compat_tab.canonical_url is not part of Room's schema; the named unique indexes
 *   from 14->15 (CompatSchema15) are.
 * - No entity for compat_draft (unused; Room does not look at tables without an entity).
 * - Indexes Room would suggest on foreign key children are not added: the file does not have them.
 */

@Entity(tableName = "compat_metadata", primaryKeys = ["key"])
internal data class CompatMetadataEntity(
    @ColumnInfo(name = "key") val key: String,
    @ColumnInfo(name = "value") val value: String,
)

@Entity(
    tableName = "compat_board",
    primaryKeys = ["board_key"],
    indices = [
        Index(value = ["canonical_url"], name = "compat_board_canonical_url_idx", unique = true),
        Index(value = ["compat_listed", "sort_order"], name = "compat_board_listed_idx"),
        Index(value = ["app_position"], name = "compat_board_app_position_idx"),
    ],
)
internal data class CompatBoardEntity(
    @ColumnInfo(name = "board_key") val boardKey: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "canonical_url") val canonicalUrl: String,
    @ColumnInfo(name = "original_url") val originalUrl: String,
    @ColumnInfo(name = "sort_order") val sortOrder: Int,
    // 12-S6 (docs/archive/v2-phase13-design-12-S6.md §2): the AppState board list in the same rows. compat_listed = 0 is a
    // row only the AppState list has (never in としあき(仮)'s list, never a parent); app_position NULL is a row the
    // AppState list does not have.
    @ColumnInfo(name = "compat_listed", defaultValue = "1") val compatListed: Int = 1,
    @ColumnInfo(name = "app_position") val appPosition: Int? = null,
    @ColumnInfo(name = "app_id") val appId: String? = null,
    @ColumnInfo(name = "app_name") val appName: String? = null,
    @ColumnInfo(name = "app_url") val appUrl: String? = null,
    @ColumnInfo(name = "app_category", defaultValue = "''") val appCategory: String = "",
    @ColumnInfo(name = "app_description", defaultValue = "''") val appDescription: String = "",
    @ColumnInfo(name = "app_pinned", defaultValue = "0") val appPinned: Int = 0,
)

/** singleton_id: INTEGER PRIMARY KEY CHECK(singleton_id=1) without NOT NULL; the CHECK stays in the file only. */
@Entity(tableName = "compat_workspace")
internal data class CompatWorkspaceEntity(
    @PrimaryKey @ColumnInfo(name = "singleton_id") val singletonId: Long?,
    @ColumnInfo(name = "active_tab_key") val activeTabKey: String?,
    @ColumnInfo(name = "catalog_host_board_key") val catalogHostBoardKey: String?,
    @ColumnInfo(name = "main_selector_open", defaultValue = "0") val mainSelectorOpen: Int,
    @ColumnInfo(name = "catalog_selector_open", defaultValue = "0") val catalogSelectorOpen: Int,
    @ColumnInfo(name = "thread_selector_open", defaultValue = "0") val threadSelectorOpen: Int,
    @ColumnInfo(name = "selector_presentation") val selectorPresentation: String,
    @ColumnInfo(name = "generation", defaultValue = "0") val generation: Long,
)

@Suppress(RoomWarnings.MISSING_INDEX_ON_FOREIGN_KEY_CHILD)
@Entity(
    tableName = "compat_tab",
    primaryKeys = ["tab_key"],
    foreignKeys = [
        ForeignKey(entity = CompatBoardEntity::class, parentColumns = ["board_key"], childColumns = ["board_key"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [
        Index(value = ["inserted_at"], name = "compat_tab_inserted_idx", orders = [Index.Order.DESC]),
        Index(value = ["canonical_url"], name = "compat_tab_canonical_url_idx", unique = true),
    ],
)
internal data class CompatTabEntity(
    @ColumnInfo(name = "tab_key") val tabKey: String,
    @ColumnInfo(name = "canonical_url") val canonicalUrl: String,
    @ColumnInfo(name = "original_url") val originalUrl: String,
    @ColumnInfo(name = "board_key") val boardKey: String,
    @ColumnInfo(name = "board_name") val boardName: String,
    @ColumnInfo(name = "thread_no") val threadNo: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "thumbnail_url") val thumbnailUrl: String?,
    @ColumnInfo(name = "reply_count") val replyCount: Int,
    @ColumnInfo(name = "checked_reply_count") val checkedReplyCount: Int,
    @ColumnInfo(name = "is_dead") val isDead: Int,
    @ColumnInfo(name = "is_isolated") val isIsolated: Int,
    @ColumnInfo(name = "is_exploded") val isExploded: Int,
    @ColumnInfo(name = "is_old") val isOld: Int,
    @ColumnInfo(name = "favorite") val favorite: Int,
    @ColumnInfo(name = "inserted_at") val insertedAt: Long,
    @ColumnInfo(name = "content_updated_at") val contentUpdatedAt: Long,
    @ColumnInfo(name = "scroll_anchor_json") val scrollAnchorJson: String,
    @ColumnInfo(name = "snapshot_revision") val snapshotRevision: Long,
    @ColumnInfo(name = "is_deleted", defaultValue = "0") val isDeleted: Int,
    @ColumnInfo(name = "refresh_on_activation", defaultValue = "0") val refreshOnActivation: Int,
)

@Entity(
    tableName = "compat_reply_draft",
    primaryKeys = ["tab_key"],
    foreignKeys = [
        ForeignKey(entity = CompatTabEntity::class, parentColumns = ["tab_key"], childColumns = ["tab_key"], onDelete = ForeignKey.CASCADE),
    ],
)
internal data class CompatReplyDraftEntity(
    @ColumnInfo(name = "tab_key") val tabKey: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "email") val email: String,
    @ColumnInfo(name = "subject") val subject: String,
    @ColumnInfo(name = "comment") val comment: String,
    @ColumnInfo(name = "attachment_uri") val attachmentUri: String?,
    @ColumnInfo(name = "attachment_handwriting", defaultValue = "0") val attachmentHandwriting: Int,
    @ColumnInfo(name = "delete_key") val deleteKey: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

@Entity(
    tableName = "compat_build_draft",
    primaryKeys = ["board_key"],
    foreignKeys = [
        ForeignKey(entity = CompatBoardEntity::class, parentColumns = ["board_key"], childColumns = ["board_key"], onDelete = ForeignKey.CASCADE),
    ],
)
internal data class CompatBuildDraftEntity(
    @ColumnInfo(name = "board_key") val boardKey: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "email") val email: String,
    @ColumnInfo(name = "subject") val subject: String,
    @ColumnInfo(name = "comment") val comment: String,
    @ColumnInfo(name = "attachment_uri") val attachmentUri: String?,
    @ColumnInfo(name = "attachment_handwriting", defaultValue = "0") val attachmentHandwriting: Int,
    @ColumnInfo(name = "delete_key") val deleteKey: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/** last_visited_at: no default here (see the file's note). */
@Suppress(RoomWarnings.MISSING_INDEX_ON_FOREIGN_KEY_CHILD)
@Entity(
    tableName = "compat_history",
    primaryKeys = ["canonical_url"],
    foreignKeys = [
        ForeignKey(entity = CompatBoardEntity::class, parentColumns = ["board_key"], childColumns = ["board_key"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [
        Index(value = ["content_updated_at"], name = "compat_history_updated_idx", orders = [Index.Order.DESC]),
        Index(value = ["last_visited_at"], name = "compat_history_visited_idx", orders = [Index.Order.DESC]),
    ],
)
internal data class CompatHistoryEntity(
    @ColumnInfo(name = "canonical_url") val canonicalUrl: String,
    @ColumnInfo(name = "original_url") val originalUrl: String,
    @ColumnInfo(name = "board_key") val boardKey: String,
    @ColumnInfo(name = "board_name") val boardName: String,
    @ColumnInfo(name = "thread_no") val threadNo: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "thumbnail_url") val thumbnailUrl: String?,
    @ColumnInfo(name = "reply_count") val replyCount: Int,
    @ColumnInfo(name = "content_updated_at") val contentUpdatedAt: Long,
    @ColumnInfo(name = "last_visited_at") val lastVisitedAt: Long,
    @ColumnInfo(name = "scroll_anchor_json") val scrollAnchorJson: String,
)

@Entity(tableName = "compat_thread_snapshot", primaryKeys = ["tab_key"])
internal data class CompatThreadSnapshotEntity(
    @ColumnInfo(name = "tab_key") val tabKey: String,
    @ColumnInfo(name = "revision") val revision: Long,
    @ColumnInfo(name = "fetched_at") val fetchedAt: Long,
    @ColumnInfo(name = "board_title") val boardTitle: String?,
    @ColumnInfo(name = "expires_label") val expiresLabel: String?,
    @ColumnInfo(name = "deleted_notice") val deletedNotice: String?,
    @ColumnInfo(name = "byte_count", defaultValue = "0") val byteCount: Long,
)

@Entity(tableName = "compat_post", primaryKeys = ["tab_key", "revision", "position"])
internal data class CompatPostEntity(
    @ColumnInfo(name = "tab_key") val tabKey: String,
    @ColumnInfo(name = "revision") val revision: Long,
    @ColumnInfo(name = "position") val position: Int,
    @ColumnInfo(name = "post_json") val postJson: String,
)

/** show_non_priority: no default here (see the file's note). */
@Entity(
    tableName = "compat_catalog_preference",
    primaryKeys = ["board_key"],
    foreignKeys = [
        ForeignKey(entity = CompatBoardEntity::class, parentColumns = ["board_key"], childColumns = ["board_key"], onDelete = ForeignKey.CASCADE),
    ],
)
internal data class CompatCatalogPreferenceEntity(
    @ColumnInfo(name = "board_key") val boardKey: String,
    @ColumnInfo(name = "sort_mode") val sortMode: String,
    @ColumnInfo(name = "layout_mode") val layoutMode: String,
    @ColumnInfo(name = "reply_priority_enabled") val replyPriorityEnabled: Int,
    @ColumnInfo(name = "show_non_priority") val showNonPriority: Int,
    @ColumnInfo(name = "few_replies_delay") val fewRepliesDelay: Int,
)

@Entity(
    tableName = "compat_catalog_snapshot",
    primaryKeys = ["board_key", "mode", "revision"],
    foreignKeys = [
        ForeignKey(entity = CompatBoardEntity::class, parentColumns = ["board_key"], childColumns = ["board_key"], onDelete = ForeignKey.CASCADE),
    ],
)
internal data class CompatCatalogSnapshotEntity(
    @ColumnInfo(name = "board_key") val boardKey: String,
    @ColumnInfo(name = "mode") val mode: String,
    @ColumnInfo(name = "revision") val revision: Long,
    @ColumnInfo(name = "fetched_at") val fetchedAt: Long,
)

@Entity(
    tableName = "compat_catalog_item",
    primaryKeys = ["board_key", "mode", "revision", "position"],
    foreignKeys = [
        ForeignKey(
            entity = CompatCatalogSnapshotEntity::class,
            parentColumns = ["board_key", "mode", "revision"],
            childColumns = ["board_key", "mode", "revision"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
internal data class CompatCatalogItemEntity(
    @ColumnInfo(name = "board_key") val boardKey: String,
    @ColumnInfo(name = "mode") val mode: String,
    @ColumnInfo(name = "revision") val revision: Long,
    @ColumnInfo(name = "position") val position: Int,
    @ColumnInfo(name = "item_json") val itemJson: String,
)

@Entity(tableName = "compat_preference", primaryKeys = ["key"])
internal data class CompatPreferenceEntity(
    @ColumnInfo(name = "key") val key: String,
    @ColumnInfo(name = "value_json") val valueJson: String,
)

@Entity(tableName = "compat_toolbar", primaryKeys = ["surface", "command_key"])
internal data class CompatToolbarEntity(
    @ColumnInfo(name = "surface") val surface: String,
    @ColumnInfo(name = "command_key") val commandKey: String,
    @ColumnInfo(name = "position") val position: Int,
    @ColumnInfo(name = "active") val active: Int,
)

@Entity(tableName = "compat_ng_rule", primaryKeys = ["rule_id"])
internal data class CompatNgRuleEntity(
    @ColumnInfo(name = "rule_id") val ruleId: String,
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "scope_key") val scopeKey: String?,
    @ColumnInfo(name = "normalized_value") val normalizedValue: String,
    @ColumnInfo(name = "payload_json") val payloadJson: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** No foreign key (as the table). */
@Entity(tableName = "compat_watch_rule", primaryKeys = ["rule_id"])
internal data class CompatWatchRuleEntity(
    @ColumnInfo(name = "rule_id") val ruleId: String,
    @ColumnInfo(name = "board_key") val boardKey: String?,
    @ColumnInfo(name = "normalized_value") val normalizedValue: String,
    @ColumnInfo(name = "display_value") val displayValue: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Entity(
    tableName = "compat_closed_batch",
    primaryKeys = ["batch_id"],
    indices = [Index(value = ["expires_at"], name = "compat_closed_batch_expires_idx", orders = [Index.Order.DESC])],
)
internal data class CompatClosedBatchEntity(
    @ColumnInfo(name = "batch_id") val batchId: String,
    @ColumnInfo(name = "expires_at") val expiresAt: Long,
    @ColumnInfo(name = "batch_json") val batchJson: String,
)

@Entity(
    tableName = "archive_report_outbox",
    primaryKeys = ["thread_id"],
    indices = [
        Index(value = ["state", "next_attempt_at"], name = "idx_archive_report_outbox_due"),
        Index(value = ["batch_request_id", "state"], name = "idx_archive_report_outbox_batch"),
        Index(value = ["state", "expires_at"], name = "idx_archive_report_outbox_expiry"),
    ],
)
internal data class ArchiveReportOutboxEntity(
    @ColumnInfo(name = "thread_id") val threadId: String,
    @ColumnInfo(name = "thread_url") val threadUrl: String,
    @ColumnInfo(name = "state", defaultValue = "'pending'") val state: String,
    @ColumnInfo(name = "first_seen_at") val firstSeenAt: Long,
    @ColumnInfo(name = "next_attempt_at") val nextAttemptAt: Long,
    @ColumnInfo(name = "attempt_count", defaultValue = "0") val attemptCount: Int,
    @ColumnInfo(name = "batch_request_id") val batchRequestId: String?,
    @ColumnInfo(name = "batch_payload_hash") val batchPayloadHash: String?,
    @ColumnInfo(name = "sending_started_at") val sendingStartedAt: Long?,
    @ColumnInfo(name = "accepted_at") val acceptedAt: Long?,
    @ColumnInfo(name = "expires_at") val expiresAt: Long?,
    @ColumnInfo(name = "last_error") val lastError: String?,
)

@Entity(
    tableName = "compat_catalog_dropped",
    primaryKeys = ["board_key", "thread_id"],
    foreignKeys = [
        ForeignKey(entity = CompatBoardEntity::class, parentColumns = ["board_key"], childColumns = ["board_key"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [
        Index(
            value = ["board_key", "dropped_at", "thread_id"],
            name = "compat_catalog_dropped_recent_idx",
            orders = [Index.Order.ASC, Index.Order.DESC, Index.Order.DESC],
        ),
        Index(value = ["board_key", "last_seen_at"], name = "compat_catalog_dropped_class_idx", orders = [Index.Order.ASC, Index.Order.DESC]),
    ],
)
internal data class CompatCatalogDroppedEntity(
    @ColumnInfo(name = "board_key") val boardKey: String,
    @ColumnInfo(name = "thread_id") val threadId: String,
    @ColumnInfo(name = "item_json") val itemJson: String,
    @ColumnInfo(name = "dropped_at") val droppedAt: Long,
    @ColumnInfo(name = "last_seen_at", defaultValue = "0") val lastSeenAt: Long,
    @ColumnInfo(name = "drop_class", defaultValue = "'DIE'") val dropClass: String,
    @ColumnInfo(name = "inserted_at", defaultValue = "0") val insertedAt: Long,
)

@Entity(tableName = "compat_history_tombstone", primaryKeys = ["canonical_url"])
internal data class CompatHistoryTombstoneEntity(
    @ColumnInfo(name = "canonical_url") val canonicalUrl: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long,
)

@Entity(
    tableName = "compat_tab_view",
    primaryKeys = ["tab_key", "profile"],
    foreignKeys = [
        ForeignKey(entity = CompatTabEntity::class, parentColumns = ["tab_key"], childColumns = ["tab_key"], onDelete = ForeignKey.CASCADE),
    ],
)
internal data class CompatTabViewEntity(
    @ColumnInfo(name = "tab_key") val tabKey: String,
    @ColumnInfo(name = "profile") val profile: String,
    @ColumnInfo(name = "ordinal") val ordinal: Int,
    @ColumnInfo(name = "added_at") val addedAt: Long,
)
