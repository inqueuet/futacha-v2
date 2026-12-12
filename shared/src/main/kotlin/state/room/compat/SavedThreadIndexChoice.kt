package com.valoser.futacha.shared.state.room.compat

import android.content.Context
import com.valoser.futacha.shared.repository.SavedThreadIndexChooser
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.repository.extractSavedThreadOperationBackupTimestamp
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.state.room.history.FileHistorySourceMover
import com.valoser.futacha.shared.state.room.history.HistoryImportStatus
import com.valoser.futacha.shared.state.room.history.historyDatabaseDispatcher
import com.valoser.futacha.shared.state.room.savedthread.RoomSavedThreadIndex
import com.valoser.futacha.shared.state.room.savedthread.SavedThreadImportStatus
import com.valoser.futacha.shared.state.room.savedthread.SavedThreadIndexImporter
import com.valoser.futacha.shared.state.room.savedthread.SavedThreadTables
import com.valoser.futacha.shared.util.AndroidFileSystem
import com.valoser.futacha.shared.util.Logger
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 12-S2 (design part 2, 1-3's table and 4-1): where the app's auto-save index is kept in this process, decided on the
 * first use of any auto-save repository, once the user's compatibility database ([CompatDatabases.DEFAULT_NAME])
 * opened - not when a repository is made:
 *
 * - at 14 on today's helper (not enough space, the change to 15 failed): index.json;
 * - at 15 on Room: index.json is imported if it was not ([SavedThreadIndexImporter]); the tables when the mark is
 *   there - from then on index.json is never read again, even if it was not moved aside yet - and index.json when the
 *   import failed or gave up.
 *
 * Every repository of the process gets the same answer (and the same [RoomSavedThreadIndex]). A database that stops
 * or fails to open this time decides nothing: the index operation fails and the next one asks again. The lease is kept
 * while the tables are in use (the process's lifetime). A database file replaced under the process (an instrumented
 * test's teardown) is decided again.
 */
internal object SavedThreadIndexChoice {
    private const val TAG = "SavedThreadIndexChoice"

    /** Tests: replaces the importer's checkpoint. */
    @Volatile internal var checkpointForTest: (SavedThreadIndexImporter.Point) -> Unit = {}

    private class Decision(val database: CompatOpenedDatabase, val index: RoomSavedThreadIndex?)

    private val mutex = Mutex()
    private val decisions = HashMap<String, Decision>()

    /** At app start: the auto-save root's repositories choose their index through [chooser] (SavedThreadIndexRouting). */
    fun install() {
        com.valoser.futacha.shared.repository.SavedThreadIndexRouting.tablesChooser = { context -> chooser(context) }
    }

    fun chooser(context: Context, databaseName: String = CompatDatabases.DEFAULT_NAME): SavedThreadIndexChooser =
        SavedThreadIndexChooser { repository -> choose(context.applicationContext, repository, databaseName) }

    suspend fun choose(app: Context, repository: SavedThreadRepository, databaseName: String): RoomSavedThreadIndex? = mutex.withLock {
        val lease = try {
            CompatDatabases.acquire(app, databaseName, forceHelper = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Logger.w(TAG, "The database is not open; the auto-save index waits: ${failure.message}")
            throw IllegalStateException("the user's database is not open; the auto-save index is not available now", failure)
        }
        val opened = lease.database
        decisions[databaseName]?.takeIf { it.database === opened }?.let { decided ->
            lease.release()
            return@withLock decided.index
        }
        if (opened !is CompatOpenedDatabase.OnRoom) {
            lease.release()
            Logger.i(TAG, "The database is at 14 for this start; the auto-save index stays in index.json")
            decisions[databaseName] = Decision(opened, null)
            return@withLock null
        }
        val tables = FutachaDatabaseSavedThreadTables(opened.database)
        val outcome = try {
            HistoryImportStatus.importing {
                SavedThreadIndexImporter(
                    tables = tables,
                    repository = repository,
                    mover = autoSaveIndexMover(app, repository),
                    checkpoint = checkpointForTest,
                ).run()
            }
        } catch (failure: Throwable) {
            lease.release()
            throw failure
        }
        SavedThreadImportStatus.resetFailures = { resetFailures(app, databaseName) }
        SavedThreadImportStatus.report(outcome)
        if (!outcome.onTables) {
            lease.release()
            Logger.i(TAG, "The auto-save index stays in index.json this start: $outcome")
            decisions[databaseName] = Decision(opened, null)
            return@withLock null
        }
        RoomSavedThreadIndex(tables).also { decisions[databaseName] = Decision(opened, it) }
    }

    /** index.json, its backup and the delete operations' backups, to `pre-room/<number>/autosave_index/`. */
    private fun autoSaveIndexMover(app: Context, repository: SavedThreadRepository): FileHistorySourceMover {
        val directory = File(repository.fileSystem.resolveAbsolutePath(AUTO_SAVE_DIRECTORY))
        return FileHistorySourceMover(
            sources = autoSaveIndexFiles(directory),
            dataDirectory = checkNotNull(app.filesDir.parentFile),
            preRoomDirectory = File(app.noBackupFilesDir, CompatDatabases.PRE_ROOM_DIRECTORY),
            sourceName = SavedThreadTables.SOURCE,
            moreSources = { autoSaveOperationBackups(directory) },
        )
    }

    /** The auto-save index's own files in [directory] (the app's `autosaved_threads`). */
    fun autoSaveIndexFiles(directory: File): List<File> = listOf(File(directory, "index.json"), File(directory, "index.json.backup"))

    fun autoSaveOperationBackups(directory: File): List<File> =
        directory.listFiles().orEmpty().filter { it.isFile && extractSavedThreadOperationBackupTimestamp(it.name) != null }

    /** For [CompatDatabases.userDatabaseSources]: the app's auto-save folder. */
    fun autoSaveDirectory(app: Context): File = File(AndroidFileSystem(app).resolveAbsolutePath(AUTO_SAVE_DIRECTORY))

    /** The settings' "もう一度試す": the failure count back to 0 on the open database. */
    private suspend fun resetFailures(app: Context, databaseName: String): Boolean {
        val lease = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
            CompatDatabases.acquire(app, databaseName, forceHelper = false)
        }.getOrNull() ?: return false
        return try {
            val opened = lease.database as? CompatOpenedDatabase.OnRoom ?: return false
            val tables = FutachaDatabaseSavedThreadTables(opened.database)
            withContext(historyDatabaseDispatcher) {
                tables.inTransaction { tables.dao.deleteMeta(SavedThreadTables.META_IMPORT_FAILURES) }
            }
            true
        } finally {
            lease.release()
        }
    }
}

/** App start (FutachaApplication.onCreate): see [SavedThreadIndexChoice.install]. Public for the app module. */
fun installSavedThreadIndexChoice() {
    SavedThreadIndexChoice.install()
}
