package com.valoser.futacha.shared.state.classicstore

import com.valoser.futacha.shared.util.cutText
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import com.valoser.futacha.shared.classic.isValidCompatImagePhash
import com.valoser.futacha.shared.classic.ClassicCatalogLayout
import com.valoser.futacha.shared.classic.ClassicCatalogPreference
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.MAX_COMPAT_PREFERENCE_KEY_CHARS
import com.valoser.futacha.shared.classic.MAX_COMPAT_PREFERENCE_VALUE_CHARS
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_MEMO_CHARS
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_RULES
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_TRIMMED_HASHES
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.flow.first

// Preference, NG rule, image phash and metadata rows of the store. Split out of AndroidCompatibilityStore; the store calls
// them inside its transactions.

internal fun ClassicSql.readCatalogPreference(boardKey: String): ClassicCatalogPreference = query(
    "compat_catalog_preference",
    arrayOf("sort_mode", "layout_mode", "reply_priority_enabled", "show_non_priority", "few_replies_delay"),
    "board_key=?",
    arrayOf(boardKey),
    null,
    null,
    null
).use { cursor ->
    if (!cursor.moveToFirst()) return@use ClassicCatalogPreference(boardKey = boardKey)
    ClassicCatalogPreference(
        boardKey = boardKey,
        sort = runCatching { ClassicCatalogSort.valueOf(cursor.getString(0)) }.getOrDefault(ClassicCatalogSort.CATALOG),
        layout = runCatching { ClassicCatalogLayout.valueOf(cursor.getString(1)) }.getOrDefault(ClassicCatalogLayout.GRID),
        replyPriorityEnabled = cursor.getInt(2) != 0,
        showNonPriority = cursor.getInt(3) != 0,
        fewRepliesDelay = cursor.getInt(4).coerceIn(0, 30)
    )
}

internal fun ClassicSql.upsertCatalogPreference(preference: ClassicCatalogPreference) {
    val values = ContentValues().apply {
        put("board_key", preference.boardKey)
        put("sort_mode", preference.sort.name)
        put("layout_mode", preference.layout.name)
        put("reply_priority_enabled", preference.replyPriorityEnabled.asInt())
        put("show_non_priority", preference.showNonPriority.asInt())
        put("few_replies_delay", preference.fewRepliesDelay.coerceIn(0, 30))
    }
    insertWithOnConflict("compat_catalog_preference", null, values, SQLiteDatabase.CONFLICT_REPLACE)
}

/** The patrol results' rows when they are on the table: the store's raw connection (see ClassicWatchResultRows). */
internal fun ClassicSql.unrecorded(): ClassicSql = (this as? RecordingCompatSql)?.unwrapped ?: this

internal fun ClassicSql.readPreferenceRows(filter: String, orderBy: String, limit: Int): Map<String, String> = query(
    "compat_preference",
    arrayOf("key", "value_json"),
    "key GLOB 'compat.*' AND length(key) BETWEEN 1 AND ? AND length(value_json) <= ? AND $filter",
    arrayOf(MAX_COMPAT_PREFERENCE_KEY_CHARS.toString(), MAX_COMPAT_PREFERENCE_VALUE_CHARS.toString()),
    null,
    null,
    orderBy,
    limit.toString()
).use { cursor ->
    buildMap {
        while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1))
    }
}

/**
 * Own-post markers and last catalog fetch counts accumulate per thread and
 * board. REPLACE re-inserts a written key, so rowid order is least
 * recently written first; drop the oldest markers beyond the cap.
 */
internal fun ClassicSql.trimTransientPreferences() {
    val count = rawQuery(
        "SELECT COUNT(*) FROM compat_preference WHERE $TRANSIENT_PREFERENCE_SQL",
        null
    ).use { if (it.moveToFirst()) it.getLong(0) else 0L }
    if (count <= MAX_COMPAT_TRANSIENT_PREFERENCES) return
    val removed = count - TRANSIENT_PREFERENCE_TRIM_TO
    execSQL(
        "DELETE FROM compat_preference WHERE rowid IN (" +
            "SELECT rowid FROM compat_preference WHERE $TRANSIENT_PREFERENCE_SQL ORDER BY rowid ASC LIMIT ?)",
        arrayOf<Any>(removed)
    )
    Logger.i("AndroidCompatibilityStore", "Trimmed $removed old own-post/catalog-count preference(s)")
}

/**
 * Rules past the [MAX_COMPAT_NG_RULES] read by [readNgRules] (a settings restore before L91 could leave them) are
 * never shown or applied, cannot be deleted, and keep the count at the limit so no new NG can be added. Removes
 * them; the rules read stay as they are.
 */
internal fun ClassicSql.trimNgRules() {
    if (queryNumEntries("compat_ng_rule", null, null) <= MAX_COMPAT_NG_RULES) return
    val removed = delete(
        "compat_ng_rule",
        "rowid NOT IN (SELECT rowid FROM compat_ng_rule WHERE $NG_RULE_READ_SELECTION ORDER BY $NG_RULE_READ_ORDER LIMIT ?)",
        NG_RULE_READ_ARGS + MAX_COMPAT_NG_RULES.toString()
    )
    Logger.i("AndroidCompatibilityStore", "Removed $removed NG rule(s) past the $MAX_COMPAT_NG_RULES read")
}

/** How many rules [readNgRules] could read, past its limit too. */
internal fun ClassicSql.readableNgRuleCount(): Int =
    queryNumEntries("compat_ng_rule", NG_RULE_READ_SELECTION, NG_RULE_READ_ARGS).toInt()

internal fun ClassicSql.countStoredNgRules(ruleIds: List<String>): Int = ruleIds.count { id ->
    longForQuery("SELECT EXISTS(SELECT 1 FROM compat_ng_rule WHERE rule_id=? LIMIT 1)", arrayOf(id)) != 0L
}

internal fun ClassicSql.readNgRules(): List<ClassicNgRule> = query(
    "compat_ng_rule",
    arrayOf("rule_id", "kind", "scope_key", "normalized_value", "created_at", "payload_json"),
    NG_RULE_READ_SELECTION,
    NG_RULE_READ_ARGS,
    null,
    null,
    NG_RULE_READ_ORDER,
    MAX_COMPAT_NG_RULES.toString()
).use { cursor ->
    buildList {
        while (cursor.moveToNext()) {
            val kind = runCatching { ClassicNgKind.valueOf(cursor.getString(1)) }.getOrNull() ?: continue
            val scope = cursor.getString(2) ?: continue
            val payload = runCatching { cursor.getString(5)?.let(::JSONObject) }.getOrNull()
            val imageUrl = payload?.optString("imageUrl")?.takeIf(String::isNotBlank)
            val memo = payload?.optString("memo").orEmpty().cutText(MAX_COMPAT_NG_MEMO_CHARS)
            val isRegex = payload?.optBoolean("regex", false) == true
            // Anything not exactly a row of hashes is left out: the rule itself still stands.
            val trimmed = payload?.optString("trimmed").orEmpty().chunked(16)
                .takeIf { it.size <= MAX_COMPAT_NG_TRIMMED_HASHES && it.all(::isValidCompatImagePhash) }.orEmpty()
            add(ClassicNgRule(cursor.getString(0), kind, scope, cursor.getString(3), cursor.getLong(4), imageUrl, memo, isRegex, trimmed))
        }
    }
}

/** REPLACE deletes and re-inserts, so rowid order is least recently used first. */
internal fun ClassicSql.putImagePhash(key: String, value: String) {
    insertWithOnConflict(
        "compat_metadata",
        null,
        ContentValues().apply { put("key", IMAGE_PHASH_METADATA_PREFIX + key); put("value", value) },
        SQLiteDatabase.CONFLICT_REPLACE
    )
}

internal fun ClassicSql.readImagePhashRows(keys: List<String>): List<ImagePhashRow> = buildList {
    keys.chunked(SQLITE_BIND_CHUNK).forEach { chunk ->
        rawQuery(
            "SELECT key, value, rowid FROM compat_metadata WHERE key IN (${chunk.joinToString(",") { "?" }})",
            chunk.map { IMAGE_PHASH_METADATA_PREFIX + it }.toTypedArray()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                add(
                    ImagePhashRow(
                        key = cursor.getString(0).removePrefix(IMAGE_PHASH_METADATA_PREFIX),
                        value = cursor.getString(1),
                        rowId = cursor.getLong(2)
                    )
                )
            }
        }
    }
}

/** Re-inserts the current value so the row moves to the recently used end. */
internal fun ClassicSql.touchImagePhashes(keys: List<String>) {
    keys.chunked(SQLITE_BIND_CHUNK).forEach { chunk ->
        execSQL(
            "INSERT OR REPLACE INTO compat_metadata(key, value) " +
                "SELECT key, value FROM compat_metadata WHERE key IN (${chunk.joinToString(",") { "?" }})",
            chunk.map<String, Any> { IMAGE_PHASH_METADATA_PREFIX + it }.toTypedArray()
        )
    }
}

internal fun ClassicSql.trimImagePhashes() {
    val count = rawQuery(
        "SELECT COUNT(*) FROM compat_metadata WHERE key GLOB ?",
        arrayOf("$IMAGE_PHASH_METADATA_PREFIX*")
    ).use { if (it.moveToFirst()) it.getLong(0) else 0L }
    if (count <= IMAGE_PHASH_CACHE_MAX_ENTRIES) return
    execSQL(
        "DELETE FROM compat_metadata WHERE rowid IN (" +
            "SELECT rowid FROM compat_metadata WHERE key GLOB ? ORDER BY rowid ASC LIMIT ?)",
        arrayOf<Any>("$IMAGE_PHASH_METADATA_PREFIX*", count - IMAGE_PHASH_CACHE_TRIM_TO)
    )
}

/** Moves hashes stored as preferences by older versions into the cache table. */
internal fun ClassicSql.migrateImagePhashPreferences() {
    val legacy = query(
        "compat_preference",
        arrayOf("key", "value_json"),
        "key GLOB ?",
        arrayOf("compat.imagePhash.*"),
        null,
        null,
        null
    ).use { cursor ->
        buildMap {
            while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1))
        }
    }
    if (legacy.isEmpty()) return
    legacy.forEach { (key, value) -> if (isValidCompatImagePhash(value)) putImagePhash(key, value) }
    delete("compat_preference", "key GLOB ?", arrayOf("compat.imagePhash.*"))
    trimImagePhashes()
}

internal fun ClassicSql.metadataValue(key: String): String? = query(
    "compat_metadata", arrayOf("value"), "key=?", arrayOf(key), null, null, null, "1"
).use { if (it.moveToFirst()) it.getString(0) else null }

internal fun ClassicSql.putMetadata(key: String, value: String) {
    val values = ContentValues().apply { put("key", key); put("value", value) }
    if (update("compat_metadata", values, "key=?", arrayOf(key)) == 0) insertOrThrow("compat_metadata", null, values)
}

internal fun ClassicSql.longForQuery(sql: String): Long = rawQuery(sql, null).use {
    if (it.moveToFirst()) it.getLong(0) else 0L
}

internal fun Cursor.getNullableString(index: Int): String? = if (isNull(index)) null else getString(index)

internal fun Boolean.asInt(): Int = if (this) 1 else 0
