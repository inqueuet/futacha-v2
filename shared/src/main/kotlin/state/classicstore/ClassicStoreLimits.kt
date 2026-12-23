package com.valoser.futacha.shared.state.classicstore

// Limits and SQL pieces of the classic store (they were its private companion object).

internal const val METADATA_BOARD_BOOTSTRAP_VERSION = "board_bootstrap_version"
internal const val BOARD_BOOTSTRAP_VERSION = 1
internal const val HISTORY_LIMIT_TRIGGER = 200
internal const val HISTORY_LIMIT_AFTER_TRIM = 190
internal const val MAX_HISTORY_TOMBSTONES = 1_000
internal const val MAX_COMPAT_BOARDS = com.valoser.futacha.shared.model.MAX_REGISTERED_BOARDS
internal const val MAX_COMPAT_PREFERENCES = 4_096
internal const val MAX_COMPAT_TRANSIENT_PREFERENCES = 2_048
internal const val TRANSIENT_PREFERENCE_TRIM_TO = 1_536L
internal const val TRANSIENT_PREFERENCE_SQL =
    "(key GLOB 'compat.ownpost.*' OR key GLOB 'compat.catalog.lastFetchThreadCount.*')"
internal const val MAX_COMPAT_TAB_READ_ROWS = com.valoser.futacha.shared.classic.CLASSIC_TAB_ROWS_MAX

/** The rows the trim reads: more than are ever kept, so rows an older version left past the read are trimmed too. */
internal const val MAX_COMPAT_TAB_TRIM_READ_ROWS = 20_000
internal const val MAX_COMPAT_CATALOG_SNAPSHOT_ITEMS = 3_000
internal const val MAX_COMPAT_CATALOG_SNAPSHOT_GENERATIONS = 6
/** About 30 board/sort combinations at six generations each; a few MB for typical catalogs. */
internal const val MAX_COMPAT_CATALOG_SNAPSHOT_TOTAL_GENERATIONS = 180
internal const val MAX_COMPAT_CATALOG_DROPPED_ITEMS = 200
internal const val MAX_COMPAT_CATALOG_ITEM_JSON_CHARS = 64 * 1024
internal const val MAX_COMPAT_POST_JSON_CHARS = 2 * 1024 * 1024
internal const val MAX_COMPAT_CLOSED_BATCH_JSON_CHARS = 4 * 1024 * 1024
/** One piece of a record of closed tabs: at most 1 MB as UTF-8, half of the cursor window. */
internal const val CLOSED_BATCH_PIECE_CHARS = 256 * 1024
internal const val UNDO_WINDOW_MILLIS = 7_000L
internal const val CLOSED_BATCH_DEADLINE_RECHECK_MILLIS = 1_000L
internal const val THREAD_SNAPSHOT_ACCESS_PREFIX = "thread_snapshot_access:"
internal const val IMAGE_PHASH_METADATA_PREFIX = "image_phash:"
internal const val IMAGE_PHASH_CACHE_MAX_ENTRIES = 8_192L
internal const val IMAGE_PHASH_CACHE_TRIM_TO = 6_144L
/** Hits within this many of the newest rowids survive the next trims untouched. */
internal const val IMAGE_PHASH_TOUCH_WINDOW_ROWS = 2_048L
internal const val SQLITE_BIND_CHUNK = 900
internal val TAB_COLUMNS = arrayOf(
    "tab_key", "canonical_url", "original_url", "board_key", "board_name", "thread_no", "title", "thumbnail_url",
    "reply_count", "checked_reply_count", "is_dead", "is_isolated", "is_exploded", "is_old", "favorite", "inserted_at",
    "content_updated_at", "scroll_anchor_json", "snapshot_revision", "is_deleted", "refresh_on_activation"
)
