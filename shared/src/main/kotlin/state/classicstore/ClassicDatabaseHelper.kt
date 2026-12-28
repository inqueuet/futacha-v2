package com.valoser.futacha.shared.state.classicstore

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import com.valoser.futacha.shared.classic.ClassicNgRule

// The SQLite helper of classic_tabs_compat.db and its schema steps. Split out of AndroidCompatibilityStore.kt.

/**
 * Today's helper, kept for two jobs only (design part 2, 1-2): taking a file below 14 up to 14 (and making a new
 * file at 14), and opening a file that stays at 14 (no space, or the 14 -> 15 change failed). [errorHandler] sets a
 * corrupt file aside instead of deleting it.
 *
 * A file newer than 14 is refused (12-S1, design 1-2 and 2-4): versions 15 to 17 are Room's, and 18 and up belong to a later
 * build. Before 12-S1 onDowngrade accepted an additive newer schema as 14 (acceptCompatibilityDatabaseDowngrade) and
 * an incompatible one was set aside and replaced by an empty database; neither runs in the product any more
 * (CompatibilityDatabaseOpenSourceTest), and the opening sequence stops and tells instead.
 */
internal class ClassicDatabaseHelper(
    appContext: Context,
    databaseName: String,
    errorHandler: android.database.DatabaseErrorHandler?
) : SQLiteOpenHelper(
    appContext,
    databaseName,
    null,
    ClassicDatabaseSchema.version,
    errorHandler
) {
    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        throw IncompatibleNewerCompatibilityDatabaseException(oldVersion, listOf("newer than version $newVersion: refused"))
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        // DELETE must also overwrite the freed cell payload. VACUUM is too
        // disruptive for a drawer action; secure_delete removes recoverable
        // title/thumbnail/history bytes while keeping tabs and caches intact.
        db.rawQuery("PRAGMA secure_delete=ON", null).use { cursor ->
            cursor.moveToFirst()
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        ClassicDatabaseSchema.createStatements.forEach(db::execSQL)
        db.execSQL(ClassicDatabaseSchema.initialWorkspaceStatement)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion == newVersion) return
        // After a downgrade the newer migrations are already applied (see onDowngrade).
        var version = maxOf(oldVersion, (db.classicAppliedSchemaVersion() ?: 0).coerceAtMost(newVersion))
        if (version == 1 && newVersion >= 2) {
            ClassicDatabaseSchema.migration1To2.forEach(db::execSQL)
            version = 2
        }
        if (version == 2 && newVersion >= 3) {
            ClassicDatabaseSchema.migration2To3.forEach(db::execSQL)
            version = 3
        }
        if (version == 3 && newVersion >= 4) {
            ClassicDatabaseSchema.migration3To4.forEach(db::execSQL)
            version = 4
        }
        if (version == 4 && newVersion >= 5) {
            ClassicDatabaseSchema.migration4To5.forEach(db::execSQL)
            version = 5
        }
        if (version == 5 && newVersion >= 6) {
            ClassicDatabaseSchema.migration5To6.forEach(db::execSQL)
            version = 6
        }
        if (version == 6 && newVersion >= 7) {
            ClassicDatabaseSchema.migration6To7.forEach(db::execSQL)
            version = 7
        }
        if (version == 7 && newVersion >= 8) {
            ClassicDatabaseSchema.migration7To8.forEach(db::execSQL)
            version = 8
        }
        if (version == 8 && newVersion >= 9) {
            ClassicDatabaseSchema.migration8To9.forEach(db::execSQL)
            version = 9
        }
        if (version == 9 && newVersion >= 10) {
            ClassicDatabaseSchema.migration9To10.forEach(db::execSQL)
            version = 10
        }
        if (version == 10 && newVersion >= 11) {
            ClassicDatabaseSchema.migration10To11.forEach(db::execSQL)
            version = 11
        }
        if (version == 11 && newVersion >= 12) {
            ClassicDatabaseSchema.migration11To12.forEach(db::execSQL)
            version = 12
        }
        if (version == 12 && newVersion >= 13) {
            ClassicDatabaseSchema.migration12To13.forEach(db::execSQL)
            version = 13
        }
        if (version == 13 && newVersion >= 14) {
            ClassicDatabaseSchema.migration13To14.forEach(db::execSQL)
            version = 14
        }
        check(version == newVersion) {
            "Unsupported compatibility DB migration $oldVersion -> $newVersion (stopped at $version)"
        }
        db.clearCompatAppliedSchemaVersionUpTo(newVersion)
    }

}

internal fun ClassicNgRule.classicPayloadJson(): String = JSONObject().apply {
    imageUrl?.takeIf(String::isNotBlank)?.let { put("imageUrl", it) }
    memo.takeIf(String::isNotBlank)?.let { put("memo", it) }
    if (isRegex) put("regex", true)
    if (trimmedHashes.isNotEmpty()) put("trimmed", trimmedHashes.joinToString(""))
}.toString()

object ClassicDatabaseSchema {
    const val version = 14
    /**
     * D-B3: two tables the shared data of the four modes will use (not read or written yet).
     * [compat_tab_view] keeps one mode's mark and order on a shared tab; [compat_draft] is the
     * draft of every mode, keyed "reply:<tab key>" or "build:<board key>" with no foreign key.
     */
    val migration13To14 = listOf(
        "CREATE TABLE compat_tab_view(tab_key TEXT NOT NULL, profile TEXT NOT NULL, ordinal INTEGER NOT NULL, added_at INTEGER NOT NULL, PRIMARY KEY(tab_key, profile), FOREIGN KEY(tab_key) REFERENCES compat_tab(tab_key) ON DELETE CASCADE)",
        "CREATE TABLE compat_draft(draft_key TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, email TEXT NOT NULL, subject TEXT NOT NULL, comment TEXT NOT NULL, attachment_uri TEXT, attachment_handwriting INTEGER NOT NULL DEFAULT 0, attachment_owner TEXT, delete_key TEXT NOT NULL DEFAULT '', writer_profile TEXT NOT NULL DEFAULT '', updated_at INTEGER NOT NULL)"
    )
    val migration12To13 = listOf(
        "ALTER TABLE compat_reply_draft ADD COLUMN attachment_handwriting INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE compat_build_draft ADD COLUMN attachment_handwriting INTEGER NOT NULL DEFAULT 0"
    )
    const val initialWorkspaceStatement =
        "INSERT INTO compat_workspace(singleton_id, selector_presentation, generation) VALUES(1, 'ABOVE', 0)"
    val migration1To2 = listOf(
        "CREATE TABLE IF NOT EXISTS compat_closed_batch(batch_id TEXT PRIMARY KEY NOT NULL, expires_at INTEGER NOT NULL, batch_json TEXT NOT NULL)",
        "CREATE INDEX IF NOT EXISTS compat_closed_batch_expires_idx ON compat_closed_batch(expires_at DESC)"
    )
    val migration2To3 = listOf(
        "CREATE TABLE IF NOT EXISTS compat_build_draft(board_key TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, email TEXT NOT NULL, subject TEXT NOT NULL, comment TEXT NOT NULL, attachment_uri TEXT, delete_key TEXT NOT NULL, updated_at INTEGER NOT NULL, FOREIGN KEY(board_key) REFERENCES compat_board(board_key) ON DELETE CASCADE)"
    )
    val migration3To4 = listOf(
        "CREATE TABLE IF NOT EXISTS archive_report_outbox(thread_id TEXT PRIMARY KEY NOT NULL, thread_url TEXT NOT NULL, state TEXT NOT NULL DEFAULT 'pending', first_seen_at INTEGER NOT NULL, next_attempt_at INTEGER NOT NULL, attempt_count INTEGER NOT NULL DEFAULT 0, batch_request_id TEXT, batch_payload_hash TEXT, sending_started_at INTEGER, accepted_at INTEGER, expires_at INTEGER, last_error TEXT)",
        "CREATE INDEX IF NOT EXISTS idx_archive_report_outbox_due ON archive_report_outbox(state, next_attempt_at)",
        "CREATE INDEX IF NOT EXISTS idx_archive_report_outbox_batch ON archive_report_outbox(batch_request_id, state)",
        "CREATE INDEX IF NOT EXISTS idx_archive_report_outbox_expiry ON archive_report_outbox(state, expires_at)"
    )
    val migration4To5 = listOf(
        "CREATE TABLE IF NOT EXISTS compat_catalog_dropped(board_key TEXT NOT NULL, thread_id TEXT NOT NULL, item_json TEXT NOT NULL, dropped_at INTEGER NOT NULL, PRIMARY KEY(board_key, thread_id), FOREIGN KEY(board_key) REFERENCES compat_board(board_key) ON DELETE CASCADE)",
        "CREATE INDEX IF NOT EXISTS compat_catalog_dropped_recent_idx ON compat_catalog_dropped(board_key, dropped_at DESC, thread_id DESC)"
    )
    val migration5To6 = listOf(
        "ALTER TABLE compat_catalog_dropped ADD COLUMN last_seen_at INTEGER NOT NULL DEFAULT 0",
        "CREATE INDEX IF NOT EXISTS compat_catalog_dropped_class_idx ON compat_catalog_dropped(board_key, last_seen_at DESC)",
        "ALTER TABLE compat_catalog_dropped ADD COLUMN drop_class TEXT NOT NULL DEFAULT 'DIE'",
        "ALTER TABLE compat_catalog_dropped ADD COLUMN inserted_at INTEGER NOT NULL DEFAULT 0",
        "UPDATE compat_catalog_dropped SET last_seen_at=dropped_at, inserted_at=dropped_at WHERE last_seen_at=0 AND inserted_at=0"
    )
    val migration6To7 = listOf(
        "CREATE TABLE compat_thread_snapshot_v7(tab_key TEXT PRIMARY KEY NOT NULL, revision INTEGER NOT NULL, fetched_at INTEGER NOT NULL, board_title TEXT, expires_label TEXT, deleted_notice TEXT)",
        "INSERT INTO compat_thread_snapshot_v7(tab_key,revision,fetched_at,board_title,expires_label,deleted_notice) SELECT tab_key,revision,fetched_at,board_title,expires_label,deleted_notice FROM compat_thread_snapshot",
        "DROP TABLE compat_thread_snapshot",
        "ALTER TABLE compat_thread_snapshot_v7 RENAME TO compat_thread_snapshot",
        "CREATE TABLE compat_post_v7(tab_key TEXT NOT NULL, revision INTEGER NOT NULL, position INTEGER NOT NULL, post_json TEXT NOT NULL, PRIMARY KEY(tab_key, revision, position))",
        "INSERT INTO compat_post_v7(tab_key,revision,position,post_json) SELECT tab_key,revision,position,post_json FROM compat_post",
        "DROP TABLE compat_post",
        "ALTER TABLE compat_post_v7 RENAME TO compat_post"
    )
    val migration7To8 = listOf(
        "CREATE TABLE IF NOT EXISTS compat_history_tombstone(canonical_url TEXT PRIMARY KEY NOT NULL, deleted_at INTEGER NOT NULL)"
    )
    val migration9To10 = listOf(
        "ALTER TABLE compat_history ADD COLUMN last_visited_at INTEGER NOT NULL DEFAULT 0",
        "UPDATE compat_history SET last_visited_at = content_updated_at",
        "CREATE INDEX compat_history_visited_idx ON compat_history(last_visited_at DESC)"
    )
    /**
     * Older builds dropped these tab flags on every write, so the
     * "reload when opened" request and the deleted badge vanished after the
     * next tab update. Existing rows start as false, which is what those
     * builds effectively stored.
     */
    val migration10To11 = listOf(
        "ALTER TABLE compat_tab ADD COLUMN is_deleted INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE compat_tab ADD COLUMN refresh_on_activation INTEGER NOT NULL DEFAULT 0"
    )
    /**
     * The cache quota summed every cached post body on each snapshot save.
     * Store each snapshot's size with it (same formula) so the check reads
     * one row per thread.
     */
    val migration11To12 = listOf(
        "ALTER TABLE compat_thread_snapshot ADD COLUMN byte_count INTEGER NOT NULL DEFAULT 0",
        "UPDATE compat_thread_snapshot SET byte_count=(SELECT COALESCE(SUM(length(CAST(p.post_json AS BLOB))),0) FROM compat_post p WHERE p.tab_key=compat_thread_snapshot.tab_key AND p.revision=compat_thread_snapshot.revision) + length(CAST(tab_key AS BLOB)) + COALESCE(length(CAST(board_title AS BLOB)),0) + COALESCE(length(CAST(expires_label AS BLOB)),0) + COALESCE(length(CAST(deleted_notice AS BLOB)),0) + 32"
    )
    /** Every table with a board_key column except compat_board itself. */
    val boardKeyTables = listOf(
        "compat_tab",
        "compat_history",
        "compat_build_draft",
        "compat_catalog_preference",
        "compat_catalog_item",
        "compat_catalog_snapshot",
        "compat_catalog_dropped",
        "compat_watch_rule"
    )
    val migration8To9 = listOf(
        "ALTER TABLE compat_catalog_preference ADD COLUMN show_non_priority INTEGER NOT NULL DEFAULT 1"
    )
    val createStatements = listOf(
        "CREATE TABLE compat_metadata(key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)",
        "CREATE TABLE compat_board(board_key TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, canonical_url TEXT UNIQUE NOT NULL, original_url TEXT NOT NULL, sort_order INTEGER NOT NULL)",
        "CREATE TABLE compat_workspace(singleton_id INTEGER PRIMARY KEY CHECK(singleton_id=1), active_tab_key TEXT, catalog_host_board_key TEXT, main_selector_open INTEGER NOT NULL DEFAULT 0, catalog_selector_open INTEGER NOT NULL DEFAULT 0, thread_selector_open INTEGER NOT NULL DEFAULT 0, selector_presentation TEXT NOT NULL, generation INTEGER NOT NULL DEFAULT 0)",
        "CREATE TABLE compat_tab(tab_key TEXT PRIMARY KEY NOT NULL, canonical_url TEXT UNIQUE NOT NULL, original_url TEXT NOT NULL, board_key TEXT NOT NULL, board_name TEXT NOT NULL, thread_no TEXT NOT NULL, title TEXT NOT NULL, thumbnail_url TEXT, reply_count INTEGER NOT NULL, checked_reply_count INTEGER NOT NULL, is_dead INTEGER NOT NULL, is_isolated INTEGER NOT NULL, is_exploded INTEGER NOT NULL, is_old INTEGER NOT NULL, favorite INTEGER NOT NULL, inserted_at INTEGER NOT NULL, content_updated_at INTEGER NOT NULL, scroll_anchor_json TEXT NOT NULL, snapshot_revision INTEGER NOT NULL, FOREIGN KEY(board_key) REFERENCES compat_board(board_key) ON DELETE CASCADE)",
        "CREATE INDEX compat_tab_inserted_idx ON compat_tab(inserted_at DESC)",
        "CREATE TABLE compat_reply_draft(tab_key TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, email TEXT NOT NULL, subject TEXT NOT NULL, comment TEXT NOT NULL, attachment_uri TEXT, attachment_handwriting INTEGER NOT NULL DEFAULT 0, delete_key TEXT NOT NULL, updated_at INTEGER NOT NULL, FOREIGN KEY(tab_key) REFERENCES compat_tab(tab_key) ON DELETE CASCADE)",
        "CREATE TABLE compat_build_draft(board_key TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, email TEXT NOT NULL, subject TEXT NOT NULL, comment TEXT NOT NULL, attachment_uri TEXT, attachment_handwriting INTEGER NOT NULL DEFAULT 0, delete_key TEXT NOT NULL, updated_at INTEGER NOT NULL, FOREIGN KEY(board_key) REFERENCES compat_board(board_key) ON DELETE CASCADE)",
        "CREATE TABLE compat_history(canonical_url TEXT PRIMARY KEY NOT NULL, original_url TEXT NOT NULL, board_key TEXT NOT NULL, board_name TEXT NOT NULL, thread_no TEXT NOT NULL, title TEXT NOT NULL, thumbnail_url TEXT, reply_count INTEGER NOT NULL, content_updated_at INTEGER NOT NULL, last_visited_at INTEGER NOT NULL, scroll_anchor_json TEXT NOT NULL, FOREIGN KEY(board_key) REFERENCES compat_board(board_key) ON DELETE CASCADE)",
        "CREATE INDEX compat_history_updated_idx ON compat_history(content_updated_at DESC)",
        "CREATE INDEX compat_history_visited_idx ON compat_history(last_visited_at DESC)",
        "CREATE TABLE compat_thread_snapshot(tab_key TEXT PRIMARY KEY NOT NULL, revision INTEGER NOT NULL, fetched_at INTEGER NOT NULL, board_title TEXT, expires_label TEXT, deleted_notice TEXT)",
        "CREATE TABLE compat_post(tab_key TEXT NOT NULL, revision INTEGER NOT NULL, position INTEGER NOT NULL, post_json TEXT NOT NULL, PRIMARY KEY(tab_key, revision, position))",
        "CREATE TABLE compat_catalog_preference(board_key TEXT PRIMARY KEY NOT NULL, sort_mode TEXT NOT NULL, layout_mode TEXT NOT NULL, reply_priority_enabled INTEGER NOT NULL, show_non_priority INTEGER NOT NULL, few_replies_delay INTEGER NOT NULL, FOREIGN KEY(board_key) REFERENCES compat_board(board_key) ON DELETE CASCADE)",
        "CREATE TABLE compat_catalog_snapshot(board_key TEXT NOT NULL, mode TEXT NOT NULL, revision INTEGER NOT NULL, fetched_at INTEGER NOT NULL, PRIMARY KEY(board_key, mode, revision), FOREIGN KEY(board_key) REFERENCES compat_board(board_key) ON DELETE CASCADE)",
        "CREATE TABLE compat_catalog_item(board_key TEXT NOT NULL, mode TEXT NOT NULL, revision INTEGER NOT NULL, position INTEGER NOT NULL, item_json TEXT NOT NULL, PRIMARY KEY(board_key, mode, revision, position), FOREIGN KEY(board_key, mode, revision) REFERENCES compat_catalog_snapshot(board_key, mode, revision) ON DELETE CASCADE)",
        "CREATE TABLE compat_preference(key TEXT PRIMARY KEY NOT NULL, value_json TEXT NOT NULL)",
        "CREATE TABLE compat_toolbar(surface TEXT NOT NULL, command_key TEXT NOT NULL, position INTEGER NOT NULL, active INTEGER NOT NULL, PRIMARY KEY(surface, command_key))",
        "CREATE TABLE compat_ng_rule(rule_id TEXT PRIMARY KEY NOT NULL, kind TEXT NOT NULL, scope_key TEXT, normalized_value TEXT NOT NULL, payload_json TEXT NOT NULL, created_at INTEGER NOT NULL)",
        "CREATE TABLE compat_watch_rule(rule_id TEXT PRIMARY KEY NOT NULL, board_key TEXT, normalized_value TEXT NOT NULL, display_value TEXT NOT NULL, created_at INTEGER NOT NULL)"
    ) + migration1To2 + migration3To4 + migration4To5 + migration5To6 + migration7To8 + migration10To11 +
        migration11To12 + migration13To14
}
