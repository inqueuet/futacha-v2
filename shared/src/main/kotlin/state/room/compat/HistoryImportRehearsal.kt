package com.valoser.futacha.shared.state.room.compat

import com.valoser.futacha.shared.util.finallyCleaning
import android.content.Context
import com.valoser.futacha.shared.state.classicstore.ClassicHistoryImportOutcome
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.state.room.history.HistoryTables
import kotlinx.coroutines.flow.first

/**
 * 12-S7 (docs/archive/v2-phase13-design-12-S7.md 5 and 8-5): としあき(仮)'s history import on its own throwaway database, for
 * the kill tests (MigrationKillInstrumentedTest, the debug `:migration_kill_test` process). Touches no user data: the
 * database is named after [name].
 */
class HistoryImportRehearsal(context: Context, name: String) {
    /** The application's context: a given Activity is never kept past it. */
    private val context: Context = context.applicationContext
    enum class Point { INSIDE_IMPORT, IMPORTED }

    /** What a start left: the list as the store reads it, rows still on compat_history, and the import's mark. */
    data class State(val onTable: Boolean, val history: List<String>, val compatHistoryRows: Long, val marked: Boolean, val failures: Long)

    private val databaseName = "kill-history-$name.db"

    private fun open() = com.valoser.futacha.shared.state.room.StoreFactory.compatibilityStore(context, null, databaseName)

    private fun url(no: Int) = "https://may.2chan.net/b/res/$no.htm"

    /** Today's state before the import: [rows] entries on two boards, one deletion, and futacha's history on the table. */
    suspend fun seed(rows: Int = 150): State {
        context.deleteDatabase(databaseName)
        val store = open()
        finallyCleaning({ store.closeForTest() }) {
            store.initialize()
            listOf("b1", "b2").forEachIndexed { index, key ->
                val board = "https://may.2chan.net/$key/"
                store.upsertBoard(ClassicBoard(key, key, board, board, index))
            }
            for (no in 1..rows) {
                store.upsertHistory(
                    ClassicHistoryEntry(
                        url(no), url(no) + "?o", if (no % 3 == 0) "b2" else "b1", "板$no", no.toString(), "題$no",
                        if (no % 2 == 0) null else "https://t/$no.jpg", no, 100L + no, ScrollAnchor("p$no", no, 1, 2L), 5_000L - no % 3,
                    )
                )
            }
            store.deleteHistory(url(rows + 1))
            store.withSqlForTest {
                it.execSQL("INSERT INTO room_import(source, imported_at, rows) VALUES(?, 1, 0)", arrayOf<Any?>(HistoryTables.SOURCE))
            }
            return read(store, onTable = false)
        }
    }

    /** One start: the import, with [checkpoint] called at each point (the kill process kills itself there). */
    suspend fun run(checkpoint: (Point) -> Unit = {}): State {
        val store = open()
        finallyCleaning({ store.closeForTest() }) {
            val outcome = store.importCompatHistory(insideImport = { checkpoint(Point.INSIDE_IMPORT) })
            if (outcome is ClassicHistoryImportOutcome.Imported) checkpoint(Point.IMPORTED)
            return read(store, outcome.onTable)
        }
    }

    private suspend fun read(store: com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore, onTable: Boolean): State {
        val history = store.history.first().map { it.toString() }
        return store.withSqlForTest { sql ->
            fun count(query: String) = sql.longForQuery(query, null)
            State(
                onTable = onTable,
                history = history,
                compatHistoryRows = count("SELECT COUNT(*) FROM compat_history"),
                marked = count("SELECT COUNT(*) FROM room_import WHERE source = 'compat_history'") > 0,
                failures = count("SELECT COALESCE(SUM(import_failures), 0) FROM row_set_meta WHERE source = 'compat_history'"),
            )
        }
    }

    fun delete() {
        context.deleteDatabase(databaseName)
    }
}
