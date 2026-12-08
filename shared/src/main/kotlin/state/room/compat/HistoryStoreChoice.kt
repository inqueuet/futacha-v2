package com.valoser.futacha.shared.state.room.compat

import android.content.Context
import com.valoser.futacha.shared.state.AppStateHistoryFileStore
import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.AppStateHistoryUnavailableException
import com.valoser.futacha.shared.state.room.history.FileHistorySourceMover
import com.valoser.futacha.shared.state.room.history.HistoryImportStatus
import com.valoser.futacha.shared.state.room.history.HistorySourceImporter
import com.valoser.futacha.shared.state.room.history.HistoryTables
import com.valoser.futacha.shared.state.room.history.ProvisionalHistoryStore
import com.valoser.futacha.shared.state.room.history.RoomHistoryStore
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.Json

/**
 * 12-S3 (design part 2, 1-3's table and 3-4): which store keeps futacha's history in this process, decided once the
 * user's compatibility database ([CompatDatabases.DEFAULT_NAME]) opened:
 *
 * - at 14 on today's helper (not enough space, the change to 15 failed): the files;
 * - at 15 on Room: the history is imported if it was not ([HistorySourceImporter]); the tables when the mark is there,
 *   the files when the import failed or gave up.
 *
 * The database stopping (or failing to open this time) chooses nothing: [AppStateHistoryUnavailableException], and the
 * next read tries again. The lease on the database is kept while the tables are in use (the process's lifetime).
 */
internal object HistoryStoreChoice {
    private const val TAG = "HistoryStoreChoice"

    /** Tests: replaces the importer's checkpoint. */
    @Volatile internal var checkpointForTest: (HistorySourceImporter.Point) -> Unit = {}

    suspend fun choose(
        context: Context,
        fileSystem: FileSystem,
        fileStore: AppStateHistoryFileStore,
        json: Json,
        readLegacyHistoryJson: suspend () -> String?,
        clearLegacyHistoryJson: suspend () -> Unit,
        databaseName: String = CompatDatabases.DEFAULT_NAME,
    ): AppStateHistoryStore {
        val app = context.applicationContext
        val lease = try {
            CompatDatabases.acquire(app, databaseName, forceHelper = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Logger.w(TAG, "The database is not open; the history waits: ${failure.message}")
            throw AppStateHistoryUnavailableException()
        }
        val opened = lease.database
        if (opened !is CompatOpenedDatabase.OnRoom) {
            lease.release()
            Logger.i(TAG, "The database is at 14 for this start; the history stays on its files")
            return fileStore
        }
        val tables = FutachaDatabaseHistoryTables(opened.database)
        val outcome = try {
            HistoryImportStatus.importing {
                if (sourceNotCreatedYet(tables, fileSystem, readLegacyHistoryJson)) return@importing null
                HistorySourceImporter(
                    tables = tables,
                    fileStore = fileStore,
                    json = json,
                    readLegacyHistoryJson = readLegacyHistoryJson,
                    clearLegacyHistoryJson = clearLegacyHistoryJson,
                    mover = FileHistorySourceMover(
                        sources = FileHistorySourceMover.RELATIVE_PATHS.map { File(fileSystem.resolveAbsolutePath(it)) },
                        dataDirectory = checkNotNull(app.filesDir.parentFile),
                        preRoomDirectory = File(app.noBackupFilesDir, CompatDatabases.PRE_ROOM_DIRECTORY),
                    ),
                    checkpoint = checkpointForTest,
                ).run()
            }
        } catch (failure: Throwable) {
            lease.release()
            // After the lease, a failure (a table that cannot be read, the import's first reads) chooses nothing, as
            // the open failing does: the routed store tries again later (audit 2026-12-08 S03-03).
            if (failure is kotlinx.coroutines.CancellationException || failure !is Exception) throw failure
            throw AppStateHistoryUnavailableException(failure)
        }
        if (outcome == null) {
            lease.release()
            Logger.i(TAG, "The history has no source yet (the first start's seed is not written); chosen again at the next read")
            return ProvisionalHistoryStore(fileStore)
        }
        HistoryImportStatus.resetFailures = { resetFailures(app, databaseName) }
        HistoryImportStatus.report(outcome)
        if (!outcome.onTables) {
            lease.release()
            Logger.i(TAG, "The history stays on its files this start: $outcome")
            return fileStore
        }
        return RoomHistoryStore(tables, fileSystem, json, "AppStateStore")
    }

    /**
     * A fresh install before its seed: no mark, no history_json preference (the seed writes it; the files' store only
     * ever replaces it with "[]") and none of the history's files. Importing then would mark an empty history, and the
     * seed written just after would never reach the tables.
     */
    private suspend fun sourceNotCreatedYet(
        tables: FutachaDatabaseHistoryTables,
        fileSystem: FileSystem,
        readLegacyHistoryJson: suspend () -> String?,
    ): Boolean {
        val marked = kotlinx.coroutines.withContext(com.valoser.futacha.shared.state.room.history.historyDatabaseDispatcher) {
            tables.importMark(HistoryTables.SOURCE) != null
        }
        if (marked || readLegacyHistoryJson() != null) return false
        return (FileHistorySourceMover.RELATIVE_PATHS + HISTORY_MANIFESTS).none { fileSystem.exists(it) }
    }

    private val HISTORY_MANIFESTS = listOf("private/history_store/manifest.json", "private/history_store/manifest.json.backup")

    /** The settings' "もう一度試す": the failure count back to 0 on the open database. */
    private suspend fun resetFailures(app: Context, databaseName: String): Boolean {
        val lease = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
            CompatDatabases.acquire(app, databaseName, forceHelper = false)
        }.getOrNull() ?: return false
        return try {
            val opened = lease.database as? CompatOpenedDatabase.OnRoom ?: return false
            val tables = FutachaDatabaseHistoryTables(opened.database)
            kotlinx.coroutines.withContext(com.valoser.futacha.shared.state.room.history.historyDatabaseDispatcher) {
                tables.inTransaction { tables.dao.deleteMeta(HistoryTables.META_IMPORT_FAILURES) }
            }
            true
        } finally {
            lease.release()
        }
    }
}
