package com.valoser.futacha.shared.state.room.history

import com.valoser.futacha.shared.util.moveStoredFileOrThrow
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateHistoryFileStore
import com.valoser.futacha.shared.state.PersistedHistoryTombstones
import com.valoser.futacha.shared.util.CopiedFile
import com.valoser.futacha.shared.util.Logger
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * 12-S3 (design part 2, 1-3 steps 5-7 and 3-3): futacha's history moves from its files into the history tables, once.
 *
 * 1. The old reader reads the source as it does today ([AppStateHistoryFileStore.readHistorySnapshot]: the split
 *    store, or the old history_json preference written into it first), and the deletions
 *    ([AppStateHistoryFileStore.tombstonePersistence]).
 * 2. In ONE transaction: the rows (sort_key 0, 1, 2, ... in the manifest's order), the deletions and cleared_at, what
 *    the reader dropped (history_skipped: a missing entry by name, one over 2 MiB or one that does not decode with its
 *    bytes), and room_import's mark for the source. Still inside it, the tables are read back and compared with what
 *    the old reader returned - the order and every field - and the deletions likewise; any difference throws, and
 *    the rows and the mark roll back together.
 * 3. After the commit, the source is moved aside ([HistorySourceMover]: `pre-room/<number>/history/`, never deleted)
 *    and history_json becomes "[]". A failure there leaves the mark: the tables are used, and the next start moves the
 *    files again.
 *
 * Not imported this time (the store stays on the files): an entry whose file is there but cannot be read now (I/O; the
 * old store keeps it for the next start), more entries than the reader accepts, a reading or comparison failure. Each
 * is counted (history_meta.import_failures); after [MAX_FAILURES] the import is no longer tried by itself.
 */
internal class HistorySourceImporter(
    private val tables: HistoryTablesAccess,
    private val fileStore: AppStateHistoryFileStore,
    private val json: Json,
    private val readLegacyHistoryJson: suspend () -> String?,
    private val clearLegacyHistoryJson: suspend () -> Unit,
    private val mover: HistorySourceMover,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    /** Tests: called at each [Point]; throwing there stops the import as a killed process would. */
    private val checkpoint: (Point) -> Unit = {},
) {
    enum class Point { INSIDE_IMPORT, IMPORTED, MOVED_ASIDE }

    sealed interface Outcome {
        /** The tables hold the history: use them. */
        val onTables: Boolean
        data class Imported(val rows: Int, val skipped: Int) : Outcome { override val onTables = true }
        data object AlreadyImported : Outcome { override val onTables = true }
        /** Not imported this time; [failures] counted so far. */
        data class Failed(val failures: Int, val reason: String) : Outcome { override val onTables = false }
        /** [MAX_FAILURES] reached: not tried by itself any more. */
        data class GaveUp(val failures: Int) : Outcome { override val onTables = false }
    }

    suspend fun run(): Outcome = withContext(historyDatabaseDispatcher) {
        if (tables.importMark(HistoryTables.SOURCE) != null) {
            finishMovingAside()
            return@withContext Outcome.AlreadyImported
        }
        val failures = tables.dao.meta(HistoryTables.META_IMPORT_FAILURES)?.toIntOrNull() ?: 0
        if (failures >= MAX_FAILURES) return@withContext Outcome.GaveUp(failures)
        val imported = try {
            importOnce()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (stop: CheckpointStop) {
            throw stop
        } catch (failure: Throwable) {
            Logger.e(TAG, "The history was not moved this time; it stays on its files", failure)
            val counted = failures + 1
            runCatching { tables.inTransaction { tables.dao.setMeta(HistoryMetaEntity(HistoryTables.META_IMPORT_FAILURES, counted.toString())) } }
                .onFailure { Logger.w(TAG, "Counting the failure failed: ${it.message}") }
            return@withContext Outcome.Failed(counted, failure.message ?: failure.javaClass.simpleName)
        }
        checkpoint(Point.IMPORTED)
        finishMovingAside()
        imported
    }

    private suspend fun importOnce(): Outcome.Imported {
        val startedNanos = System.nanoTime()
        val expected = fileStore.readHistorySnapshot(clearLegacyHistoryJson = null, readLegacyHistoryJson = readLegacyHistoryJson)
        val source = fileStore.readImportSource(expected)
        if (source.unreadable > 0) throw HistoryImportException("${source.unreadable} entry files are there but cannot be read now")
        if (source.tooMany) throw HistoryImportException("the manifest has more entries than the reader accepts")
        if (source.rows.map { it.second } != expected) throw HistoryImportException("the source's rows differ from the snapshot read just before")
        // R-4: history only in history_json whose split write failed (a full disk). Moving it would empty history_json
        // with no file put aside in pre-room/, so a later 「控えから戻す」 would bring the history back empty. It stays as
        // it is and the next start tries again (counted).
        if (!source.fromManifest && expected.isNotEmpty()) {
            throw HistoryImportException("history_json could not be written into the split store; it is not moved yet")
        }
        val deletions = fileStore.tombstonePersistence().read()
        // The opens kept for としあき(仮)'s store move with them: left behind, they would never be applied.
        val opens = fileStore.tombstonePersistence().readOtherModeOpens()
        val now = nowMillis()
        tables.inTransaction {
            // 12-S7 (design 3-1): the import replaces the whole table, so it only runs before としあき(仮)'s list is
            // on it (the order of the imports keeps it so; this makes it a rule).
            val compatRows = tables.dao.compatEntryCount()
            if (compatRows > 0) throw HistoryImportException("$compatRows rows already hold としあき(仮)'s history; the table is not replaced")
            tables.dao.deleteAllEntries()
            tables.dao.deleteSkipped(HistoryTables.SOURCE)
            if (source.rows.isNotEmpty()) {
                tables.dao.insertEntries(source.rows.mapIndexed { index, (identity, entry) -> entry.toHistoryRow(identity, index.toLong(), json) })
            }
            RoomHistoryTombstones.writeNow(tables, deletions)
            RoomHistoryTombstones.writeOpensNow(tables, opens)
            if (source.skipped.isNotEmpty()) {
                tables.dao.insertSkipped(source.skipped.map { HistorySkippedEntity(HistoryTables.SOURCE, it.name, it.reason, it.raw) })
            }
            tables.writeImportMark(HistoryTables.SOURCE, now, source.rows.size)
            checkpoint(Point.INSIDE_IMPORT)
            compare(expected, tables.dao.entries().map { it.toThreadHistoryEntry(json) })
            if (normalized(RoomHistoryTombstones.readNow(tables)) != normalized(deletions)) {
                throw HistoryImportException("the deletions read back differ from the file's")
            }
            if (RoomHistoryTombstones.readOpensNow(tables) != opens) throw HistoryImportException("the kept opens read back differ from the file's")
            tables.dao.deleteMeta(HistoryTables.META_IMPORT_FAILURES)
        }
        Logger.i(TAG, "Moved ${source.rows.size} history entries (${source.skipped.size} kept as unreadable) and ${deletions.entries.size} deletions to the tables in ${(System.nanoTime() - startedNanos) / 1_000_000} ms")
        return Outcome.Imported(source.rows.size, source.skipped.size)
    }

    /** Design 1-3 step 7, after the mark: the files aside and history_json "[]"; tried again at each start until done. */
    private suspend fun finishMovingAside() {
        try {
            val number = tables.creationNumber() ?: throw HistoryImportException("no creation number")
            mover.moveAside(number)
            val legacy = readLegacyHistoryJson()
            if (legacy != null && legacy.trim() != "[]") clearLegacyHistoryJson()
            checkpoint(Point.MOVED_ASIDE)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (failure is CheckpointStop) throw failure
            Logger.w(TAG, "Moving the history's files aside failed; the next start tries again: ${failure.message}")
        }
    }

    private fun compare(expected: List<ThreadHistoryEntry>, actual: List<ThreadHistoryEntry>) {
        if (expected == actual) return
        val at = expected.indices.firstOrNull { it >= actual.size || expected[it] != actual[it] } ?: expected.size
        throw HistoryImportException("the tables read back differ from the old reader at row $at of ${expected.size} (read back ${actual.size})")
    }

    private fun normalized(tombstones: PersistedHistoryTombstones): Triple<Long, Long, Map<String, Triple<Long, Long, String?>>> =
        Triple(tombstones.clearedAtMillis, tombstones.droppedBeforeMillis, LinkedHashMap<String, Triple<Long, Long, String?>>().also { map ->
            tombstones.entries.forEach { map[it.key] = Triple(it.atMillis, it.lastVisitedEpochMillis, it.threadUrl) }
        }.toSortedMap())

    companion object {
        private const val TAG = "HistorySourceImporter"
        const val MAX_FAILURES = 10
    }
}

class HistoryImportException(message: String) : IllegalStateException(message)

/** Tests: a checkpoint that stops the run as a killed process would (not swallowed by the best-effort steps). */
open class CheckpointStop(message: String) : RuntimeException(message)

/**
 * Moves the history's source files aside after the import (design 1-3 step 7). Does nothing for files not there. Not a
 * `fun interface`: a lambda made into a suspend one fails at its call (AbstractMethodError) with this build's lambdas.
 */
internal interface HistorySourceMover {
    suspend fun moveAside(creationNumber: String)
}

/**
 * The split store, the deletions and their backup, each to `pre-room/<number>/history/<path relative to the app's
 * data directory>`: where "控えから戻す" from the copy before the migration moves them back
 * (CompatDatabaseRestore.moveSourcesBack). A name already taken there (an earlier move cut short) is kept and the
 * newcomer gets a suffix.
 */
internal class FileHistorySourceMover(
    private val sources: List<File>,
    private val dataDirectory: File,
    private val preRoomDirectory: File,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    /** The folder under `pre-room/<number>/`: the source's room_import name (12-S2 moves the auto-save index too). */
    private val sourceName: String = HistoryTables.SOURCE,
    /** 12-S2: sources found only when moving (the delete operations' backups of the auto-save index). */
    private val moreSources: () -> List<File> = { emptyList() },
) : HistorySourceMover {
    // Gemini 12-07 M-05: on the copies' queue "clear all history" deletes pre-room/ on, so a move is never cut by it (a
    // folder deleted between its making and the rename) and never lands after it. File work only, no database.
    override suspend fun moveAside(creationNumber: String) = com.valoser.futacha.shared.state.room.compat.CompatDatabases.withCopies {
        val root = File(preRoomDirectory, "$creationNumber/$sourceName")
        (sources + moreSources()).filter(File::exists).forEach { source ->
            var target = File(root, source.relativeTo(dataDirectory).path)
            if (target.exists()) target = File(target.path + "-" + nowMillis())
            val parent = checkNotNull(target.parentFile)
            check(parent.isDirectory || parent.mkdirs()) { "could not make $parent" }
            moveStoredFileOrThrow(source, target) { "could not move ${source.name} aside" }
        }
    }

    companion object {
        /** The history's files under [AppStateHistoryFileStore]'s paths ("private/..." is the app's files directory). */
        // The copies set aside as unreadable go with the rest: they are kept for the person, not left behind.
        val RELATIVE_PATHS = listOf("private/history_store") +
            CopiedFile.pathsOf("private/history_tombstones.json") + CopiedFile.pathsOf("private/history_other_mode_opens.json")
    }
}
