package com.valoser.futacha.shared.state.room.compat

import android.content.Context
import com.valoser.futacha.shared.state.room.history.FileHistorySourceMover
import com.valoser.futacha.shared.state.room.history.HistoryImportStatus
import com.valoser.futacha.shared.state.room.history.historyDatabaseDispatcher
import com.valoser.futacha.shared.state.room.rowset.RoomWatchAlertLedgerStore
import com.valoser.futacha.shared.state.room.rowset.RowSetImportStatus
import com.valoser.futacha.shared.state.room.rowset.RowSetTables
import com.valoser.futacha.shared.state.room.rowset.SharedPreferencesWatchAlertLedgerStore
import com.valoser.futacha.shared.state.room.rowset.WatchAlertLedgerImporter
import com.valoser.futacha.shared.state.room.rowset.WatchAlertLedgerStore
import com.valoser.futacha.shared.util.Logger
import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 12-S4 (design part 2, 1-3's table and 5-2): where the background work's notified ledger is kept in this process,
 * decided by the first run that needs it, once the user's database opened: SharedPreferences at 14 or while the import
 * failed or gave up; watch_alert_ledger once room_import has the mark (SharedPreferences is never read again then).
 * The answer is kept per opened database; the lease is kept while the table is in use.
 */
object WatchAlertLedgerChoice {
    private const val TAG = "WatchAlertLedgerChoice"

    /** Tests: replaces the importer's checkpoint. */
    @Volatile internal var checkpointForTest: (WatchAlertLedgerImporter.Point) -> Unit = {}

    private class Decision(val database: CompatOpenedDatabase, val store: WatchAlertLedgerStore)

    private val mutex = Mutex()
    private val decisions = HashMap<String, Decision>()

    /** Throws when the user's database is not open (the run then delivers nothing; the next one asks again). */
    suspend fun choose(context: Context, databaseName: String = CompatDatabases.DEFAULT_NAME): WatchAlertLedgerStore = mutex.withLock {
        val app = context.applicationContext
        val lease = CompatDatabases.acquire(app, databaseName, forceHelper = false)
        val opened = lease.database
        decisions[databaseName]?.takeIf { it.database === opened }?.let { decided ->
            lease.release()
            return@withLock decided.store
        }
        val preferences = SharedPreferencesWatchAlertLedgerStore(app)
        if (opened !is CompatOpenedDatabase.OnRoom) {
            lease.release()
            Logger.i(TAG, "The database is at 14 for this start; the notified ledger stays in SharedPreferences")
            return@withLock preferences.also { decisions[databaseName] = Decision(opened, it) }
        }
        val tables = FutachaDatabaseRowSetTables(opened.database)
        val outcome = try {
            HistoryImportStatus.importing {
                withContext(historyDatabaseDispatcher) {
                    WatchAlertLedgerImporter(
                        tables = tables,
                        source = preferences,
                        mover = FileHistorySourceMover(
                            sources = SharedPreferencesWatchAlertLedgerStore.RELATIVE_PATHS.map { File(dataDirectory(app), it) },
                            dataDirectory = dataDirectory(app),
                            preRoomDirectory = File(app.noBackupFilesDir, CompatDatabases.PRE_ROOM_DIRECTORY),
                            sourceName = RowSetTables.SOURCE_WATCH_ALERT_LEDGER,
                        ),
                        checkpoint = checkpointForTest,
                    ).run()
                }
            }
        } catch (failure: Throwable) {
            lease.release()
            throw failure
        }
        RowSetImportStatus.setReset(RowSetTables.SOURCE_WATCH_ALERT_LEDGER) { resetFailures(app, databaseName) }
        when (outcome) {
            is WatchAlertLedgerImporter.Outcome.Failed ->
                RowSetImportStatus.report(RowSetTables.SOURCE_WATCH_ALERT_LEDGER, outcome.failures, outcome.failures >= WatchAlertLedgerImporter.MAX_FAILURES)
            is WatchAlertLedgerImporter.Outcome.GaveUp -> RowSetImportStatus.report(RowSetTables.SOURCE_WATCH_ALERT_LEDGER, outcome.failures, gaveUp = true)
            else -> RowSetImportStatus.report(RowSetTables.SOURCE_WATCH_ALERT_LEDGER, 0, gaveUp = false)
        }
        if (!outcome.onTables) {
            lease.release()
            Logger.i(TAG, "The notified ledger stays in SharedPreferences this start: $outcome")
            return@withLock preferences.also { decisions[databaseName] = Decision(opened, it) }
        }
        RoomWatchAlertLedgerStore(tables).also { decisions[databaseName] = Decision(opened, it) }
    }

    private fun dataDirectory(app: Context): File = checkNotNull(app.filesDir.parentFile)

    /** For [CompatDatabases.userDatabaseSources]: the preference file is still where it was read from. */
    internal fun inPlace(app: Context): Boolean =
        SharedPreferencesWatchAlertLedgerStore.RELATIVE_PATHS.any { File(dataDirectory(app), it).exists() }

    private suspend fun resetFailures(app: Context, databaseName: String): Boolean {
        val lease = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
            CompatDatabases.acquire(app, databaseName, forceHelper = false)
        }.getOrNull() ?: return false
        return try {
            val opened = lease.database as? CompatOpenedDatabase.OnRoom ?: return false
            val tables = FutachaDatabaseRowSetTables(opened.database)
            withContext(historyDatabaseDispatcher) {
                tables.inTransaction { tables.dao.deleteImportFailures(RowSetTables.SOURCE_WATCH_ALERT_LEDGER) }
            }
            true
        } finally {
            lease.release()
        }
    }

    /** Tests: forgets the decisions. */
    internal suspend fun forgetForTest() = mutex.withLock { decisions.clear() }
}
