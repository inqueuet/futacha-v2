package com.valoser.futacha.shared.state.room.savedthread

import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadIndex
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.repository.existsAt
import com.valoser.futacha.shared.repository.getFileSizeAt
import com.valoser.futacha.shared.repository.isValidSavedThreadIndexEntry
import com.valoser.futacha.shared.repository.readStringAt
import com.valoser.futacha.shared.repository.resolveSavedThreadStorageId
import com.valoser.futacha.shared.state.room.history.CheckpointStop
import com.valoser.futacha.shared.state.room.history.HistorySourceMover
import com.valoser.futacha.shared.state.room.history.historyDatabaseDispatcher
import com.valoser.futacha.shared.util.Logger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * 12-S2 (design part 2, 1-3 steps 5-7 and 4-4): the auto-save index moves from `autosaved_threads/index.json` into the
 * auto-save index tables, once.
 *
 * 1. Today's reader reads the source as it does now ([SavedThreadRepository.readIndexFilesForImport]: index.json, or
 *    its backup when it cannot be read; both unreadable throws, and the import stops).
 * 2. In ONE transaction: the rows (sort_key 0, 1, 2, ... in the order read), totalSize and lastUpdated, what the
 *    reader dropped (saved_thread_skipped, each entry's JSON as it was: an invalid entry, a duplicate storage id, one
 *    beyond the entry limit), and room_import's mark. Still inside it, the tables are read back and the index they
 *    make is compared with what the reader returned - the order, every field, totalSize and lastUpdated; any
 *    difference throws, and the rows and the mark roll back together.
 * 3. After the commit, index.json, its backup and the delete operations' backups (`index.json.<ms>.*.backup`) are
 *    moved aside ([mover]: `pre-room/<number>/autosave_index/`). The thread folders, their metadata.json, pictures and
 *    videos stay where they are. A failure there leaves the mark: the tables are used, and the next start moves the
 *    files again.
 *
 * A reading or comparison failure is counted (saved_thread_meta.import_failures) and the index stays on index.json;
 * after [MAX_FAILURES] the import is no longer tried by itself.
 */
internal class SavedThreadIndexImporter(
    private val tables: SavedThreadTablesAccess,
    private val repository: SavedThreadRepository,
    private val mover: HistorySourceMover,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    /** Tests: called at each [Point]; throwing a [CheckpointStop] there stops the import as a killed process would. */
    private val checkpoint: (Point) -> Unit = {},
) {
    enum class Point { INSIDE_IMPORT, IMPORTED, MOVED_ASIDE }

    sealed interface Outcome {
        /** The tables hold the index: use them. */
        val onTables: Boolean
        data class Imported(val rows: Int, val skipped: Int) : Outcome { override val onTables = true }
        data object AlreadyImported : Outcome { override val onTables = true }
        data class Failed(val failures: Int, val reason: String) : Outcome { override val onTables = false }
        data class GaveUp(val failures: Int) : Outcome { override val onTables = false }
    }

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun run(): Outcome {
        if (onDatabase { tables.importMark(SavedThreadTables.SOURCE) } != null) {
            finishMovingAside()
            return Outcome.AlreadyImported
        }
        val failures = onDatabase { tables.dao.meta(SavedThreadTables.META_IMPORT_FAILURES)?.toIntOrNull() ?: 0 }
        if (failures >= MAX_FAILURES) return Outcome.GaveUp(failures)
        val imported = try {
            importOnce()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (stop: CheckpointStop) {
            throw stop
        } catch (failure: Throwable) {
            Logger.e(TAG, "The auto-save index was not moved this time; it stays in index.json", failure)
            val counted = failures + 1
            runCatching {
                onDatabase { tables.inTransaction { tables.dao.setMeta(SavedThreadMetaEntity(SavedThreadTables.META_IMPORT_FAILURES, counted.toString())) } }
            }.onFailure { Logger.w(TAG, "Counting the failure failed: ${it.message}") }
            return Outcome.Failed(counted, failure.message ?: failure.javaClass.simpleName)
        }
        checkpoint(Point.IMPORTED)
        finishMovingAside()
        return imported
    }

    private suspend fun importOnce(): Outcome.Imported {
        val startedNanos = System.nanoTime()
        val expected = repository.readIndexFilesForImport()
        val skipped = droppedEntries(expected)
        val now = nowMillis()
        onDatabase {
            tables.inTransaction {
                tables.dao.deleteAllRows()
                tables.dao.deleteSkipped(SavedThreadTables.SOURCE)
                if (expected.threads.isNotEmpty()) {
                    tables.dao.insertRows(expected.threads.mapIndexed { position, thread ->
                        thread.toSavedThreadRow(resolveSavedThreadStorageId(thread), position.toLong())
                    })
                }
                tables.dao.setMeta(SavedThreadMetaEntity(SavedThreadTables.META_TOTAL_SIZE, expected.totalSize.toString()))
                tables.dao.setMeta(SavedThreadMetaEntity(SavedThreadTables.META_LAST_UPDATED, expected.lastUpdated.toString()))
                if (skipped.isNotEmpty()) tables.dao.insertSkipped(skipped)
                tables.writeImportMark(SavedThreadTables.SOURCE, now, expected.threads.size)
                checkpoint(Point.INSIDE_IMPORT)
                compare(expected, readBack())
                tables.dao.deleteMeta(SavedThreadTables.META_IMPORT_FAILURES)
            }
        }
        Logger.i(TAG, "Moved ${expected.threads.size} auto-save index entries (${skipped.size} kept as dropped) to the tables in ${(System.nanoTime() - startedNanos) / 1_000_000} ms")
        return Outcome.Imported(expected.threads.size, skipped.size)
    }

    private fun readBack(): SavedThreadIndex = SavedThreadIndex(
        threads = tables.dao.rows().map { it.toSavedThread() },
        totalSize = checkNotNull(tables.dao.meta(SavedThreadTables.META_TOTAL_SIZE)).toLong(),
        lastUpdated = checkNotNull(tables.dao.meta(SavedThreadTables.META_LAST_UPDATED)).toLong(),
    )

    private fun compare(expected: SavedThreadIndex, actual: SavedThreadIndex) {
        if (expected == actual) return
        val at = expected.threads.indices.firstOrNull { it >= actual.threads.size || expected.threads[it] != actual.threads[it] }
        throw SavedThreadImportException(
            "the tables read back differ from today's reader " +
                (at?.let { "at row $it of ${expected.threads.size} (read back ${actual.threads.size})" }
                    ?: "in totalSize or lastUpdated (${expected.totalSize}/${actual.totalSize}, ${expected.lastUpdated}/${actual.lastUpdated})")
        )
    }

    /**
     * What today's reader left out of [expected], each entry as its JSON in the file it read: the file chosen as the
     * reader chooses (index.json, else the backup), the newest entries kept up to the entry limit, then the invalid
     * entries and the older of two with one storage id dropped. Throws when the entries this finds kept are not
     * [expected]'s (the reader then did something this does not know of; the index stays on its file).
     */
    private suspend fun droppedEntries(expected: SavedThreadIndex): List<SavedThreadSkippedEntity> {
        val (name, text) = readableSource() ?: run {
            if (expected.threads.isNotEmpty()) throw SavedThreadImportException("the reader returned entries from no readable file")
            return emptyList()
        }
        val decoded = json.decodeFromString(SavedThreadIndex.serializer(), text).threads
        val elements = (json.parseToJsonElement(text).jsonObject["threads"] as? JsonArray)?.jsonArray
            ?: throw SavedThreadImportException("$name has no threads array")
        if (elements.size != decoded.size) throw SavedThreadImportException("$name's threads array changed while reading")
        val dropped = ArrayList<Pair<Int, String>>()
        var order: List<Int> = decoded.indices.toList()
        if (order.size > repository.indexEntryLimit) {
            val sorted = order.sortedByDescending { decoded[it].savedAt }
            order = sorted.take(repository.indexEntryLimit)
            sorted.drop(repository.indexEntryLimit).forEach { dropped += it to REASON_OVER_LIMIT }
        }
        val valid = order.filter { position ->
            isValidSavedThreadIndexEntry(decoded[position]).also { if (!it) dropped += position to REASON_INVALID }
        }
        val byId = LinkedHashMap<String, Int>()
        valid.forEach { position ->
            val id = resolveSavedThreadStorageId(decoded[position])
            val kept = byId[id]
            if (kept == null || decoded[position].savedAt > decoded[kept].savedAt) {
                if (kept != null) dropped += kept to REASON_DUPLICATE
                byId[id] = position
            } else {
                dropped += position to REASON_DUPLICATE
            }
        }
        val keptThreads: List<SavedThread> = byId.values.map { decoded[it] }
        if (keptThreads != expected.threads) throw SavedThreadImportException("the entries kept from $name are not those the reader returned")
        return dropped.sortedBy { it.first }.map { (position, reason) ->
            SavedThreadSkippedEntity(SavedThreadTables.SOURCE, "$name#$position", reason, elements[position].toString().encodeToByteArray())
        }
    }

    /** The file today's reader takes the index from, with its text; null when neither can be read. */
    private suspend fun readableSource(): Pair<String, String>? {
        for (name in listOf(repository.indexRelativePath, "${repository.indexRelativePath}.backup")) {
            if (!repository.existsAt(name)) continue
            val size = runCatching { repository.getFileSizeAt(name) }.getOrNull() ?: continue
            if (size !in 0L..repository.indexByteLimit) continue
            val text = repository.readStringAt(name).getOrNull() ?: continue
            if (text.encodeToByteArray().size.toLong() > repository.indexByteLimit) continue
            if (runCatching { json.decodeFromString(SavedThreadIndex.serializer(), text) }.isFailure) continue
            return name to text
        }
        return null
    }

    /** Design 1-3 step 7, after the mark: the index files aside; tried again at each start until done. */
    private suspend fun finishMovingAside() {
        try {
            val number = onDatabase { tables.creationNumber() } ?: throw SavedThreadImportException("no creation number")
            mover.moveAside(number)
            checkpoint(Point.MOVED_ASIDE)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (failure is CheckpointStop) throw failure
            Logger.w(TAG, "Moving the auto-save index files aside failed; the next start tries again: ${failure.message}")
        }
    }

    private suspend fun <T> onDatabase(block: () -> T): T = withContext(historyDatabaseDispatcher) { block() }

    companion object {
        private const val TAG = "SavedThreadIndexImporter"
        const val MAX_FAILURES = 10
        const val REASON_INVALID = "invalid"
        const val REASON_DUPLICATE = "duplicate"
        const val REASON_OVER_LIMIT = "over_entry_limit"
    }
}

class SavedThreadImportException(message: String) : IllegalStateException(message)
