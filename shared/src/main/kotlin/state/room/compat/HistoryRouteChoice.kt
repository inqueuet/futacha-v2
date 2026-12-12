package com.valoser.futacha.shared.state.room.compat

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.classicstore.CLASSIC_HISTORY_IMPORT_MAX_FAILURES
import com.valoser.futacha.shared.state.classicstore.ClassicHistoryImportOutcome
import com.valoser.futacha.shared.state.classicstore.ClassicHistoryRows
import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.room.history.RoomHistoryStore
import com.valoser.futacha.shared.state.room.history.RoutedHistoryStore
import com.valoser.futacha.shared.state.room.rowset.RowSetImportStatus
import com.valoser.futacha.shared.util.Logger
import kotlin.coroutines.cancellation.CancellationException

/** 12-S7 (docs/archive/v2-phase13-design-12-S7.md 6-1): where としあき(仮)'s history is kept in this process. */
sealed interface HistoryRoute {
    /** On history_entry's rows (the import's mark, or the import done now). */
    data object Table : HistoryRoute
    /** Today's two stores and today's sync (a file at 14, futacha's history on its files, an import that failed). */
    data object Sync : HistoryRoute
    /** Anything else: no history sync this start (whether the import ran cannot be told). Chosen again next start. */
    data class Unavailable(val reason: Throwable) : HistoryRoute
}

/**
 * 12-S7 (design 6-1): decided once, after the board store's choice (so after the gate and the compatibility store's
 * initialization), outside every lock: futacha's history store is chosen first (12-S3's import), then としあき(仮)'s
 * history import (design 5). The sync computation is today's either way ([synchronizeSharedHistory]); only the
 * statements under the compatibility store's functions differ.
 */
internal object HistoryRouteChoice {
    private const val TAG = "HistoryRouteChoice"

    /** Design 5's kill points of the import (12-S5's kill-point run on real data; debug's MigrationKillPointProvider). */
    enum class ImportPoint { INSIDE_IMPORT, IMPORTED }

    @Volatile internal var checkpointForTest: (ImportPoint) -> Unit = {}

    // Like the other store choices (BoardStoreChoice, HistoryStoreChoice): whatever stops the choice, an Error included,
    // ends in Unavailable (no history sync this start) instead of taking the process down; a cancellation is rethrown.
    @Suppress("TooGenericExceptionCaught")
    suspend fun choose(compat: AndroidCompatibilityStore, historyStore: AppStateHistoryStore?): HistoryRoute = try {
        // Once per store (audit 2026-12-08 S04-01): initialize() ran the repairs and the full re-read again each time.
        compat.ensureInitialized()
        val futachaOnTables = when (historyStore) {
            is RoutedHistoryStore -> historyStore.store() is RoomHistoryStore
            else -> false
        }
        if (compat.historyImportOffForTest) {
            HistoryRoute.Sync
        } else if (!futachaOnTables) {
            // futacha's history on its files (or not chosen for good yet: the first start's seed): today's sync. A device
            // whose としあき(仮) history was already imported keeps its route (the mark is read by the store itself).
            if (compat.historyOnTableDecided()) HistoryRoute.Table else HistoryRoute.Sync
        } else {
            RowSetImportStatus.setReset(ClassicHistoryRows.SOURCE) { compat.resetCompatHistoryImportFailures() }
            val outcome = compat.importCompatHistory(insideImport = { checkpointForTest(ImportPoint.INSIDE_IMPORT) })
            if (outcome is ClassicHistoryImportOutcome.Imported) checkpointForTest(ImportPoint.IMPORTED)
            when (outcome) {
                is ClassicHistoryImportOutcome.Failed ->
                    RowSetImportStatus.report(ClassicHistoryRows.SOURCE, outcome.failures, outcome.failures >= CLASSIC_HISTORY_IMPORT_MAX_FAILURES)
                is ClassicHistoryImportOutcome.GaveUp -> RowSetImportStatus.report(ClassicHistoryRows.SOURCE, outcome.failures, gaveUp = true)
                else -> RowSetImportStatus.report(ClassicHistoryRows.SOURCE, 0, gaveUp = false)
            }
            Logger.i(TAG, "としあき(仮)'s history: $outcome")
            if (outcome.onTable) HistoryRoute.Table else HistoryRoute.Sync
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        Logger.e(TAG, "Where としあき(仮)'s history is could not be decided; no history sync this start", failure)
        HistoryRoute.Unavailable(failure)
    }
}
