package com.valoser.futacha.shared.state.room.compat

import android.content.Context
import com.valoser.futacha.shared.state.PlatformStateStorage
import com.valoser.futacha.shared.state.room.history.HistoryImportStatus
import com.valoser.futacha.shared.state.room.history.historyDatabaseDispatcher
import com.valoser.futacha.shared.state.room.rowset.OwnPostImporter
import com.valoser.futacha.shared.state.room.rowset.OwnPostSource
import com.valoser.futacha.shared.state.room.rowset.RoomOwnPostStore
import com.valoser.futacha.shared.state.room.rowset.RowSetImportStatus
import com.valoser.futacha.shared.state.room.rowset.RowSetTables
import com.valoser.futacha.shared.state.room.rowset.RoutedOwnPostStorage
import com.valoser.futacha.shared.util.Logger
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * 12-S4 (design part 2, 1-3's table and 5-1): where futacha's own-post marks are kept in this process, decided on their
 * first use once the user's compatibility database ([CompatDatabases.DEFAULT_NAME]) opened:
 *
 * - at 14 on today's helper: DataStore;
 * - at 15 on Room: the value is imported if it was not ([OwnPostImporter]); own_post when the mark is there, DataStore
 *   when the import failed or gave up.
 *
 * Every store of the process gets the same answer (and the same [RoomOwnPostStore], as they share one DataStore). A
 * database that stops or fails to open decides nothing: the write fails and the next use asks again. A database file
 * replaced under the process is decided again.
 */
internal object OwnPostChoice {
    private const val TAG = "OwnPostChoice"

    /** Tests: replaces the importer's checkpoint. */
    @Volatile internal var checkpointForTest: (OwnPostImporter.Point) -> Unit = {}



    /** [storage] with its own-post marks routed by the source's state (createAppStateStore). */
    fun routed(context: Context, storage: PlatformStateStorage, databaseName: String = CompatDatabases.DEFAULT_NAME): PlatformStateStorage {
        val app = context.applicationContext
        return RoutedOwnPostStorage(storage) { choose(app, source(app, storage), databaseName) }
    }

    fun source(app: Context, storage: PlatformStateStorage): OwnPostSource = OwnPostSource(
        readValue = { storage.selfPostIdentifiersJson.first() },
        writeValue = { storage.updateSelfPostIdentifiersJson(it) },
        dataDirectory = checkNotNull(app.filesDir.parentFile),
        preRoomDirectory = File(app.noBackupFilesDir, CompatDatabases.PRE_ROOM_DIRECTORY),
        movedMarker = movedMarker(app),
    )

    fun movedMarker(app: Context): File = File(app.noBackupFilesDir, OwnPostSource.MOVED_MARKER)

    /** For [CompatDatabases.userDatabaseSources]: the kept value put back by a restore, or not moved yet. */
    fun inPlace(app: Context): Boolean =
        KeptCopies(OwnPostSource.RELATIVE_COPY, decodes = { true }, maxBytes = 0).candidates(checkNotNull(app.filesDir.parentFile)).isNotEmpty() ||
            !movedMarker(app).exists()

    /** The answer per opened database, and the lease an answer on the tables keeps. */
    private val decisions = userDatabaseDecisions<RoomOwnPostStore?>()

    suspend fun choose(app: Context, source: OwnPostSource, databaseName: String): RoomOwnPostStore? = decisions.choose(
        databaseName,
        acquire = {
            try {
                CompatDatabases.acquire(app, databaseName, forceHelper = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                Logger.w(TAG, "The database is not open; the own-post marks wait: ${failure.message}")
                throw IllegalStateException("the user's database is not open; the own-post marks are not available now", failure)
            }
        },
    ) { lease ->
        val opened = lease.database
        if (opened !is CompatOpenedDatabase.OnRoom) {
            Logger.i(TAG, "The database is at 14 for this start; the own-post marks stay in DataStore")
            return@choose DatabaseDecisions.Answer.Elsewhere(null)
        }
        val tables = FutachaDatabaseRowSetTables(opened.database)
        val outcome = HistoryImportStatus.importing {
            OwnPostImporter(tables = tables, source = source, checkpoint = checkpointForTest).run()
        }
        RowSetImportStatus.setReset(RowSetTables.SOURCE_OWN_POST) { resetFailures(app, databaseName) }
        when (outcome) {
            is OwnPostImporter.Outcome.Failed -> RowSetImportStatus.report(RowSetTables.SOURCE_OWN_POST, outcome.failures, outcome.failures >= OwnPostImporter.MAX_FAILURES)
            is OwnPostImporter.Outcome.GaveUp -> RowSetImportStatus.report(RowSetTables.SOURCE_OWN_POST, outcome.failures, gaveUp = true)
            else -> RowSetImportStatus.report(RowSetTables.SOURCE_OWN_POST, 0, gaveUp = false)
        }
        if (!outcome.onTables) {
            Logger.i(TAG, "The own-post marks stay in DataStore this start: $outcome")
            return@choose DatabaseDecisions.Answer.Elsewhere(null)
        }
        DatabaseDecisions.Answer.OnTables(RoomOwnPostStore(tables))
    }

    /** The settings' "もう一度試す": the failure count back to 0 on the open database. */
    private suspend fun resetFailures(app: Context, databaseName: String): Boolean {
        val lease = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
            CompatDatabases.acquire(app, databaseName, forceHelper = false)
        }.getOrNull() ?: return false
        return try {
            val opened = lease.database as? CompatOpenedDatabase.OnRoom ?: return false
            val tables = FutachaDatabaseRowSetTables(opened.database)
            withContext(historyDatabaseDispatcher) {
                tables.inTransaction { tables.dao.deleteImportFailures(RowSetTables.SOURCE_OWN_POST) }
            }
            true
        } finally {
            lease.release()
        }
    }

    /** Tests: forgets the decisions (a new database per test). */
    internal suspend fun forgetForTest() = decisions.forgetForTest()
}
