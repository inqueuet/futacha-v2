package com.valoser.futacha.shared.state.room.compat

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.classicstore.APP_BOARDS_IMPORT_MAX_FAILURES
import com.valoser.futacha.shared.state.classicstore.AppBoardsImportOutcome
import com.valoser.futacha.shared.state.room.rowset.RowSetImportStatus
import com.valoser.futacha.shared.state.room.history.CheckpointStop
import com.valoser.futacha.shared.util.Logger
import kotlin.coroutines.cancellation.CancellationException

/**
 * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §5): the AppState board list moves into compat_board's rows, once.
 *
 * 1. [AppBoardsSource.read] (a restored copy taken into `boards_json` first).
 * 2. [AndroidCompatibilityStore.importAppBoards]: one transaction under the store's Mutex (rows, comparison, marks).
 * 3. After the commit, [AppBoardsSource.moveAside]: the raw value kept under `pre-room/<number>/app_boards/`, then
 *    `boards_json` set to `"[]"`. A failure there leaves the mark: the table is used, and every start finishes it.
 *
 * Runs after the store's own initialization (its `repairCanonicalBoards`, Gemini S6-M3 (4)) and before any board
 * pass of this process (design §4: the choice runs it).
 */
internal class AppBoardsImporter(
    private val store: AndroidCompatibilityStore,
    private val source: AppBoardsSource,
    /** Tests: called at each [Point]; throwing a [CheckpointStop] there stops the import as a killed process would. */
    private val checkpoint: (Point) -> Unit = {},
) {
    enum class Point { INSIDE_IMPORT, IMPORTED, COPIED, MOVED_ASIDE }

    suspend fun run(): AppBoardsImportOutcome {
        // Once per store (audit 2026-12-08 S04-01): initialize() ran the repairs and the full re-read again each time.
        store.ensureInitialized()
        val imported = store.appBoardsImported() ?: return AppBoardsImportOutcome.OnHelper
        if (imported) {
            finishMovingAside()
            return AppBoardsImportOutcome.AlreadyImported
        }
        val outcome = store.importAppBoards(source.read(), insideImport = { checkpoint(Point.INSIDE_IMPORT) })
        report(outcome)
        if (outcome.onTable) {
            checkpoint(Point.IMPORTED)
            finishMovingAside()
        }
        return outcome
    }

    /** The settings' notice (design §5-1, 1-3's table): "移せていません" with the count, "もう一度試す" after the limit. */
    private fun report(outcome: AppBoardsImportOutcome) {
        RowSetImportStatus.setReset(AppBoardsSource.SOURCE) { store.resetAppBoardsImportFailures() }
        when (outcome) {
            is AppBoardsImportOutcome.Failed ->
                RowSetImportStatus.report(AppBoardsSource.SOURCE, outcome.failures, outcome.failures >= APP_BOARDS_IMPORT_MAX_FAILURES)
            is AppBoardsImportOutcome.GaveUp -> RowSetImportStatus.report(AppBoardsSource.SOURCE, outcome.failures, gaveUp = true)
            else -> RowSetImportStatus.report(AppBoardsSource.SOURCE, 0, gaveUp = false)
        }
    }

    private suspend fun finishMovingAside() {
        try {
            val number = store.creationNumber() ?: throw IllegalStateException("no creation number")
            source.moveAside(number, afterCopy = { checkpoint(Point.COPIED) })
            checkpoint(Point.MOVED_ASIDE)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (failure is CheckpointStop) throw failure
            Logger.w(TAG, "Keeping boards_json aside failed; the next start tries again: ${failure.message}")
        }
    }

    private companion object {
        const val TAG = "AppBoardsImporter"
    }
}
