package com.valoser.futacha.shared.state.room.rowset

import android.content.Context
import androidx.core.content.edit
import com.valoser.futacha.shared.service.WatchAlertNotificationLedger
import com.valoser.futacha.shared.service.WatchAlertNotificationLedgerEntry

/**
 * 12-S4 (design part 2, 5-2): where the background work keeps what it already notified ([WatchAlertNotificationLedger]'s
 * entries). Blocking calls: the worker reads and writes under one lock, off the main thread. The ledger's rules (5,000
 * entries, the matches of this run kept, 2 MB) stay in WatchAlertNotificationLedger; a store keeps its text.
 */
interface WatchAlertLedgerStore {
    /** The stored entries' text (`"<time>\t<identity>"` lines), or null. */
    fun read(): String?

    /** Identities stored by older versions (time unknown); empty once [write] ran. */
    fun legacyKeys(): Set<String>

    fun write(serialized: String)
}

/** Today's place: SharedPreferences `watch_alert_notifications`. */
class SharedPreferencesWatchAlertLedgerStore(context: Context) : WatchAlertLedgerStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun read(): String? = prefs.getString(ENTRIES_KEY, null)

    override fun legacyKeys(): Set<String> = prefs.getStringSet(LEGACY_KEYS_KEY, emptySet()).orEmpty()

    override fun write(serialized: String) {
        prefs.edit {
            putString(ENTRIES_KEY, serialized)
            remove(LEGACY_KEYS_KEY)
        }
    }

    companion object {
        const val PREFERENCES_NAME = "watch_alert_notifications"
        const val ENTRIES_KEY = "notified_match_entries"
        const val LEGACY_KEYS_KEY = "notified_match_keys"
        /** Its files under the app's data directory. */
        val RELATIVE_PATHS = listOf("shared_prefs/$PREFERENCES_NAME.xml", "shared_prefs/$PREFERENCES_NAME.xml.bak")
    }
}

/**
 * On watch_alert_ledger: [read] gives the rows as the text the ledger wrote (by time, a tie in the order added), and
 * [write] changes only the rows that differ - a run's new matches are added rows, the oldest beyond the limit deleted
 * rows - in one transaction.
 */
internal class RoomWatchAlertLedgerStore(private val tables: RowSetTablesAccess) : WatchAlertLedgerStore {
    private val lock = Any()

    override fun read(): String? = synchronized(lock) {
        val rows = tables.dao.ledger()
        if (rows.isEmpty()) null else rows.joinToString("\n") { "${it.notifiedAt}\t${it.identityKey}" }
    }

    override fun legacyKeys(): Set<String> = emptySet()

    override fun write(serialized: String) = synchronized(lock) {
        val target = WatchAlertLedgerRows.ordered(WatchAlertNotificationLedger.readEntries(serialized))
        tables.inTransaction {
            val current = tables.dao.ledger().associate { it.identityKey to it.notifiedAt }
            val wanted = target.associate { it.key to it.notifiedAtEpochMillis }
            current.forEach { (key, at) -> if (wanted[key] != at) tables.dao.deleteLedger(key) }
            val added = target.filter { current[it.key] != it.notifiedAtEpochMillis }
            if (added.isNotEmpty()) tables.dao.insertLedger(added.map { WatchAlertLedgerEntity(it.key, it.notifiedAtEpochMillis) })
        }
    }
}

internal object WatchAlertLedgerRows {
    /** The order the table gives back: by time, a tie in the order given (what the ledger's own stable sort keeps). */
    fun ordered(entries: List<WatchAlertNotificationLedgerEntry>): List<WatchAlertNotificationLedgerEntry> =
        entries.distinctBy { it.key }.sortedBy { it.notifiedAtEpochMillis }
}
