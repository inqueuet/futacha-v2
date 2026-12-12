package com.valoser.futacha.shared.state.room.rowset

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * 12-S4 (design part 2, 5): the row sets in tables of the user's database.
 *
 * - own_post (5-1): futacha's own-post marks (DataStore `self_post_identifiers_json`). としあき(仮)'s marks
 *   (`compat.ownpost.*`) stay preference rows (owner's answer to question 4, 2026-12-05).
 * - watch_result (5-2): the patrol results `compat.watcher.result.<0..499>`, one row per slot, the JSON as it was.
 * - watch_alert_ledger (5-2): what the background work already notified (SharedPreferences `watch_alert_notifications`).
 * - row_set_meta: each source's failed imports (design 1-3's table: 10 stop the automatic tries).
 *
 * The rules (`compat.watcher.rules`) stay a preference row: compat_watch_rule has no column for a rule's `enabled`
 * flag nor for the list's order and the absent-versus-empty difference the watch backup keeps (5-2's stop condition).
 *
 * The file is never made by Room (design 1-2): CompatSchema15 creates these tables in the 14 -> 15 transaction with
 * the SQL Room expects ([RowSetTables.createStatements]; FutachaDatabaseSchemaTest compares it with 15.json - with
 * watch_result's CHECK, which Room does not write - and opens the result with Room's schema check).
 */

@Entity(
    tableName = RowSetTables.OWN_POST,
    primaryKeys = ["thread_key", "post_no"],
    indices = [Index(value = ["inserted_seq"], name = "own_post_seq_idx")],
)
data class OwnPostEntity(
    /** Today's key: `"<board id>::<thread>"`, or the thread alone for an old mark. */
    @ColumnInfo(name = "thread_key") val threadKey: String,
    @ColumnInfo(name = "post_no") val postNo: String,
    /** The order: the map's keys by their first row, each key's numbers in their order (OwnPostRows). */
    @ColumnInfo(name = "inserted_seq") val insertedSeq: Long,
)

@Entity(tableName = RowSetTables.WATCH_RESULT)
data class WatchResultEntity(
    /** 0..499, the number after `compat.watcher.result.` (CHECK in the SQL). */
    @PrimaryKey @ColumnInfo(name = "slot") val slot: Int,
    /** The ClassicWatchResult JSON as the preference row held it. */
    @ColumnInfo(name = "payload") val payload: String,
)

@Entity(tableName = RowSetTables.WATCH_ALERT_LEDGER)
data class WatchAlertLedgerEntity(
    @PrimaryKey @ColumnInfo(name = "identity_key") val identityKey: String,
    @ColumnInfo(name = "notified_at") val notifiedAt: Long,
)

@Entity(tableName = RowSetTables.META)
data class RowSetMetaEntity(
    /** room_import's source name. */
    @PrimaryKey @ColumnInfo(name = "source") val source: String,
    @ColumnInfo(name = "import_failures") val importFailures: Int,
)

object RowSetTables {
    const val OWN_POST = "own_post"
    const val WATCH_RESULT = "watch_result"
    const val WATCH_ALERT_LEDGER = "watch_alert_ledger"
    const val META = "row_set_meta"

    /** room_import's source names (and the folders under `pre-room/<number>/`, design 1-3). */
    const val SOURCE_OWN_POST = "own_post"
    const val SOURCE_WATCH_RESULT = "watch_result"
    const val SOURCE_WATCH_ALERT_LEDGER = "watch_alert_ledger"

    const val WATCH_RESULT_SLOTS = 500

    /** Run by CompatSchema15 in the 14 -> 15 transaction: the SQL Room's schema check expects for the entities above. */
    val createStatements = listOf(
        "CREATE TABLE IF NOT EXISTS `own_post` (`thread_key` TEXT NOT NULL, `post_no` TEXT NOT NULL, " +
            "`inserted_seq` INTEGER NOT NULL, PRIMARY KEY(`thread_key`, `post_no`))",
        "CREATE INDEX IF NOT EXISTS `own_post_seq_idx` ON `own_post` (`inserted_seq`)",
        "CREATE TABLE IF NOT EXISTS `watch_result` (`slot` INTEGER NOT NULL CHECK(`slot` BETWEEN 0 AND 499), " +
            "`payload` TEXT NOT NULL, PRIMARY KEY(`slot`))",
        "CREATE TABLE IF NOT EXISTS `watch_alert_ledger` (`identity_key` TEXT NOT NULL, `notified_at` INTEGER NOT NULL, " +
            "PRIMARY KEY(`identity_key`))",
        "CREATE TABLE IF NOT EXISTS `row_set_meta` (`source` TEXT NOT NULL, `import_failures` INTEGER NOT NULL, " +
            "PRIMARY KEY(`source`))",
    )

    /** The one part of [createStatements] Room's own SQL (15.json) does not have. */
    const val WATCH_RESULT_CHECK = " CHECK(`slot` BETWEEN 0 AND 499)"
}
