package com.valoser.futacha.shared.state.room.rowset

import com.valoser.futacha.shared.state.WatchAlertNotificationLedger
import com.valoser.futacha.shared.state.room.history.CheckpointStop
import com.valoser.futacha.shared.state.room.history.HistorySourceMover
import com.valoser.futacha.shared.util.Logger
import kotlin.coroutines.cancellation.CancellationException

/**
 * 12-S4 (design part 2, 1-3 steps 5-7 and 5-2): what the background work already notified moves from SharedPreferences
 * `watch_alert_notifications` into watch_alert_ledger, once.
 *
 * 1. Today's reader reads the entries ([WatchAlertNotificationLedger.readEntries] of the stored text, or of the older
 *    versions' identities) - what the ledger itself works on.
 * 2. In ONE transaction: the rows (in the order the ledger's own stable sort by time keeps) and room_import's mark;
 *    still inside it the rows are read back as the text the store gives and read again by the ledger's reader; a
 *    difference from step 1 (identities, times, order) throws, and the rows and the mark roll back together.
 * 3. After the commit the preference file goes to `pre-room/<number>/watch_alert_ledger/` ([mover]). A failure there
 *    leaves the mark: the table is used, and the next run moves it again.
 *
 * A failure is counted (row_set_meta) and the ledger stays in SharedPreferences; [MAX_FAILURES] stop the automatic tries.
 * On the database's thread: the worker runs it before it delivers anything. The move aside waits for the copies' queue
 * without holding the thread.
 */
internal class WatchAlertLedgerImporter(
    private val tables: RowSetTablesAccess,
    private val source: WatchAlertLedgerStore,
    private val mover: HistorySourceMover,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val checkpoint: (Point) -> Unit = {},
) {
    enum class Point { INSIDE_IMPORT, IMPORTED, MOVED_ASIDE }

    sealed interface Outcome {
        val onTables: Boolean
        data class Imported(val rows: Int) : Outcome { override val onTables = true }
        data object AlreadyImported : Outcome { override val onTables = true }
        data class Failed(val failures: Int, val reason: String) : Outcome { override val onTables = false }
        data class GaveUp(val failures: Int) : Outcome { override val onTables = false }
    }

    suspend fun run(): Outcome {
        if (tables.importMark(RowSetTables.SOURCE_WATCH_ALERT_LEDGER) != null) {
            finishMovingAside()
            return Outcome.AlreadyImported
        }
        val failures = tables.dao.importFailures(RowSetTables.SOURCE_WATCH_ALERT_LEDGER) ?: 0
        if (failures >= MAX_FAILURES) return Outcome.GaveUp(failures)
        val imported = try {
            importOnce()
        } catch (stop: CheckpointStop) {
            throw stop
        } catch (failure: Exception) {
            Logger.e(TAG, "The notified ledger was not moved this time; it stays in SharedPreferences", failure)
            val counted = failures + 1
            runCatching {
                tables.inTransaction { tables.dao.setImportFailures(RowSetMetaEntity(RowSetTables.SOURCE_WATCH_ALERT_LEDGER, counted)) }
            }.onFailure { Logger.w(TAG, "Counting the failure failed: ${it.message}") }
            return Outcome.Failed(counted, failure.message ?: failure.javaClass.simpleName)
        }
        checkpoint(Point.IMPORTED)
        finishMovingAside()
        return imported
    }

    private fun importOnce(): Outcome.Imported {
        val startedNanos = System.nanoTime()
        val read = WatchAlertNotificationLedger.readEntries(source.read(), source.legacyKeys())
        val expected = WatchAlertLedgerRows.ordered(read)
        val room = RoomWatchAlertLedgerStore(tables)
        tables.inTransaction {
            tables.dao.deleteAllLedger()
            if (expected.isNotEmpty()) tables.dao.insertLedger(expected.map { WatchAlertLedgerEntity(it.key, it.notifiedAtEpochMillis) })
            tables.writeImportMark(RowSetTables.SOURCE_WATCH_ALERT_LEDGER, nowMillis(), expected.size)
            checkpoint(Point.INSIDE_IMPORT)
            val back = WatchAlertNotificationLedger.readEntries(room.read())
            if (back != expected) throw IllegalStateException("watch_alert_ledger read back differs (${back.size}/${expected.size})")
            tables.dao.deleteImportFailures(RowSetTables.SOURCE_WATCH_ALERT_LEDGER)
        }
        Logger.i(TAG, "Moved ${expected.size} notified entries to ${RowSetTables.WATCH_ALERT_LEDGER} in ${(System.nanoTime() - startedNanos) / 1_000_000} ms")
        return Outcome.Imported(expected.size)
    }

    private suspend fun finishMovingAside() {
        try {
            val number = tables.creationNumber() ?: throw IllegalStateException("no creation number")
            mover.moveAside(number)
            checkpoint(Point.MOVED_ASIDE)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (failure is CheckpointStop) throw failure
            Logger.w(TAG, "Moving the notified ledger aside failed; the next run tries again: ${failure.message}")
        }
    }

    companion object {
        private const val TAG = "WatchAlertLedgerImporter"
        const val MAX_FAILURES = 10
    }
}
