package com.valoser.futacha.shared.state.room.rowset

import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.state.room.compat.KeptCopies
import com.valoser.futacha.shared.state.room.compat.UndecidableCopyException
import com.valoser.futacha.shared.util.replaceStoredFileOrThrow
import com.valoser.futacha.shared.state.APP_STATE_SETTINGS_JSON_MAX_CHARS
import com.valoser.futacha.shared.state.SELF_POST_THREAD_IDENTIFIER_MAX_ENTRIES
import com.valoser.futacha.shared.state.decodeSelfPostIdentifierMapValue
import com.valoser.futacha.shared.state.room.history.CheckpointStop
import com.valoser.futacha.shared.state.room.history.historyDatabaseDispatcher
import com.valoser.futacha.shared.util.Logger
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * The copy of the own-post marks. Its writer has no limit (the setting value is copied as it is), so the reader takes
 * what the file system can read at all: a smaller limit would refuse a real copy.
 */
private const val OWN_POST_COPY_MAX_BYTES = com.valoser.futacha.shared.util.MAX_FILE_SYSTEM_FILE_SIZE

/**
 * 12-S4 (design part 2, 1-3 steps 5-7 and 5-1): futacha's own-post marks move from DataStore
 * (`self_post_identifiers_json`) into own_post, once.
 *
 * 1. Today's strict reader reads the value ([source]; unreadable or over 2 MB throws, and the import stops).
 * 2. In ONE transaction: the rows (inserted_seq 1, 2, ... in the map's order) and room_import's mark. Still inside it
 *    the rows are read back and the map they make is compared with the one read - keys, numbers and their order; a
 *    difference throws, and the rows and the mark roll back together.
 * 3. After the commit the value is kept under `pre-room/<number>/own_post/` and the DataStore value is emptied (design
 *    1-3 step 7, as history_json). A failure there leaves the mark: the table is used, and the next start does it again.
 *
 * A reading or comparison failure is counted (row_set_meta) and the marks stay in DataStore; after [MAX_FAILURES] the
 * import is no longer tried by itself.
 */
internal class OwnPostImporter(
    private val tables: RowSetTablesAccess,
    private val source: OwnPostSource,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    /** Tests: called at each [Point]; throwing a [CheckpointStop] there stops the import as a killed process would. */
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
        if (onDatabase { tables.importMark(RowSetTables.SOURCE_OWN_POST) } != null) {
            finishMovingAside()
            return Outcome.AlreadyImported
        }
        val failures = onDatabase { tables.dao.importFailures(RowSetTables.SOURCE_OWN_POST) ?: 0 }
        if (failures >= MAX_FAILURES) return Outcome.GaveUp(failures)
        val imported = try {
            importOnce()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (stop: CheckpointStop) {
            throw stop
        } catch (failure: Throwable) {
            Logger.e(TAG, "The own-post marks were not moved this time; they stay in DataStore", failure)
            val counted = failures + 1
            runSuspendCatchingPreservingCancellation {
                onDatabase { tables.inTransaction { tables.dao.setImportFailures(RowSetMetaEntity(RowSetTables.SOURCE_OWN_POST, counted)) } }
            }.onFailure { Logger.w(TAG, "Counting the failure failed: ${it.message}") }
            return Outcome.Failed(counted, failure.message ?: failure.javaClass.simpleName)
        }
        checkpoint(Point.IMPORTED)
        finishMovingAside()
        return imported
    }

    private suspend fun importOnce(): Outcome.Imported {
        val startedNanos = System.nanoTime()
        val raw = source.read()
        val read = decodeSelfPostIdentifierMapValue(raw, codec, serializer)
        val expected = OwnPostRows.normalize(read)
        val rows = OwnPostRows.numbered(expected)
        val now = nowMillis()
        onDatabase {
            tables.inTransaction {
                tables.dao.deleteAllOwnPosts()
                if (rows.isNotEmpty()) tables.dao.insertOwnPosts(rows)
                tables.writeImportMark(RowSetTables.SOURCE_OWN_POST, now, rows.size)
                checkpoint(Point.INSIDE_IMPORT)
                val back = OwnPostRows.toMap(tables.dao.ownPosts())
                if (back.toList() != expected.toList()) {
                    throw IllegalStateException("own_post read back differs from the DataStore value (${back.size}/${expected.size} threads)")
                }
                tables.dao.deleteImportFailures(RowSetTables.SOURCE_OWN_POST)
            }
        }
        Logger.i(TAG, "Moved ${rows.size} own-post marks of ${expected.size} threads to ${RowSetTables.OWN_POST} in ${(System.nanoTime() - startedNanos) / 1_000_000} ms")
        return Outcome.Imported(rows.size)
    }

    private suspend fun finishMovingAside() {
        try {
            val number = onDatabase { tables.creationNumber() } ?: throw IllegalStateException("no creation number")
            source.moveAside(number)
            checkpoint(Point.MOVED_ASIDE)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (failure is CheckpointStop) throw failure
            Logger.w(TAG, "Keeping the own-post marks aside failed; the next start tries again: ${failure.message}")
        }
    }

    private suspend fun <T> onDatabase(block: () -> T): T = withContext(historyDatabaseDispatcher) { block() }

    companion object {
        private const val TAG = "OwnPostImporter"
        const val MAX_FAILURES = 10
        private val codec = Json { ignoreUnknownKeys = true }
        private val serializer = MapSerializer(String.serializer(), ListSerializer(String.serializer()))
    }
}

/**
 * The own-post marks' source: the DataStore value, and where it is kept once moved (design 1-3 step 7 and 1-5).
 *
 * - Moving aside writes the value to `pre-room/<number>/own_post/[RELATIVE_COPY]` (always, an empty value too, so a
 *   restore can tell the source was there) and then empties the DataStore value; [movedMarker] records that it went.
 * - "控えから戻す" (CompatDatabaseRestore) puts that file back at `<data directory>/[RELATIVE_COPY]`. [read] then takes it
 *   into the DataStore value (merged with marks a start at 14 wrote there since), so the import runs again on both.
 * - [inPlace] (PreRoomCleanup and the restore's choice): the file put back is there, or the value has not been moved.
 */
internal class OwnPostSource(
    private val readValue: suspend () -> String?,
    private val writeValue: suspend (String) -> Unit,
    private val dataDirectory: File,
    private val preRoomDirectory: File,
    private val movedMarker: File,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val copies = KeptCopies(RELATIVE_COPY, decodes = ::isOwnPostCopy, maxBytes = OWN_POST_COPY_MAX_BYTES, nowMillis = nowMillis)

    fun inPlace(): Boolean = copies.candidates(dataDirectory).isNotEmpty() || !movedMarker.exists()

    suspend fun read(): String? {
        when (val kept = copies.choose(dataDirectory)) {
            KeptCopies.Choice.None -> Unit
            is KeptCopies.Choice.One -> {
                val current = readValue()
                val back = kept.text
                when {
                    isEmpty(current) -> writeValue(back)
                    // A start at 14 after the restore wrote newer marks to DataStore: both are kept, the restored ones
                    // first (they are older), then the newer ones - the copy goes aside after the import, so neither
                    // may be dropped. Done again after a kill before the import, it gives the same value.
                    !isEmpty(back) -> writeValue(capped(merged(decode(back), decode(current))))
                }
            }
            is KeptCopies.Choice.Several -> throw UndecidableCopyException("the restored own-post copies differ: ${kept.names}")
            is KeptCopies.Choice.Unknown -> throw UndecidableCopyException("the restored own-post copy ${kept.name} cannot be read: ${kept.cause.message}")
        }
        return readValue()
    }

    /**
     * Today's writer's caps, in its order: each thread's numbers (trimmed, blanks out, duplicates ignoring case,
     * the newest [SELF_POST_THREAD_IDENTIFIER_MAX_ENTRIES] kept: mergeSelfPostIdentifierMap), then the encoded value's
     * [APP_STATE_SETTINGS_JSON_MAX_CHARS] (persistAppStateSelfPostIdentifierMap), which refuses the write and leaves
     * the stored value as it was. Here that fails the import (counted; the marks stay in DataStore and the file put
     * back stays) instead of writing a value the strict reader can no longer read.
     */
    private fun capped(map: Map<String, List<String>>): String {
        val perThread = LinkedHashMap<String, List<String>>()
        map.forEach { (key, numbers) ->
            perThread[key] = numbers.map { it.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }
                .takeLast(SELF_POST_THREAD_IDENTIFIER_MAX_ENTRIES)
        }
        val encoded = RoomOwnPostStore.encode(perThread)
        require(encoded.length <= APP_STATE_SETTINGS_JSON_MAX_CHARS) { "自分の投稿記録が保存上限を超えました。既存の記録は変更していません" }
        return encoded
    }

    private fun decode(raw: String?): Map<String, List<String>> =
        decodeSelfPostIdentifierMapValue(raw, Json { ignoreUnknownKeys = true }, MapSerializer(String.serializer(), ListSerializer(String.serializer())))

    private fun merged(older: Map<String, List<String>>, newer: Map<String, List<String>>): Map<String, List<String>> =
        LinkedHashMap(older).apply { newer.forEach { (key, numbers) -> put(key, (get(key).orEmpty() + numbers).distinct()) } }

    /**
     * Keeps the value under `pre-room/<creationNumber>/own_post/` (always, an empty value too) and then empties it. The
     * value is emptied only once a copy that reads back as it is was written whole (StoredFile, folder synced). An empty
     * value is also a person's own state, so it never proves the copy is there; the same table as AppBoardsSource's:
     * a restored copy goes back aside as it is; a value not emptied is kept when one copy holds it, written otherwise (the
     * others set aside); an emptied value with one copy is kept, with none at all is written, with several or only damaged
     * ones is undecidable (nothing touched, no mark, so the source stays in place and PreRoomCleanup keeps pre-room/).
     */
    suspend fun moveAside(creationNumber: String) {
        // Done already (every start after the import comes here): nothing to keep. Going on would make
        // pre-room/<number>/own_post/ again after PreRoomCleanup deleted pre-room/.
        if (copies.candidates(dataDirectory).isEmpty() && movedMarker.exists() && isEmpty(readValue())) return
        val root = File(preRoomDirectory, "$creationNumber/${RowSetTables.SOURCE_OWN_POST}")
        val value = readValue()
        // Gemini 12-07 r2 R2-H6: the files under pre-room/ move on the copies' queue, as the other sources' do, so
        // "clear all history" never runs in the middle (the value itself is read and emptied outside: it suspends).
        com.valoser.futacha.shared.state.room.compat.CompatDatabases.withCopies {
            copies.dropUnfinished(root)
            if (copies.candidates(dataDirectory).isNotEmpty()) {
                copies.moveBack(dataDirectory, root)
            } else {
                val expected = value.orEmpty()
                val kept = copies.choose(root)
                when {
                    !isEmpty(value) && kept == KeptCopies.Choice.One(expected) -> Unit
                    !isEmpty(value) -> copies.write(root, expected)
                    kept is KeptCopies.Choice.One -> Unit
                    kept == KeptCopies.Choice.None && copies.candidates(root).isEmpty() -> copies.write(root, expected)
                    else -> throw UndecidableCopyException("the own-post marks are already empty and the copy under pre-room cannot be told ($kept)")
                }
            }
        }
        if (!isEmpty(value)) writeValue(EMPTY)
        if (!movedMarker.exists()) replaceStoredFileOrThrow(movedMarker, creationNumber.encodeToByteArray()) { "could not mark the own-post marks moved" }
    }

    private fun isEmpty(value: String?): Boolean = value.isNullOrBlank() || value == EMPTY

    /** A copy of the value: empty (the value was), or a JSON object as the value is. Anything else is not one. */
    private fun isOwnPostCopy(text: String): Boolean =
        text.isBlank() || runCatching { Json.parseToJsonElement(text) is kotlinx.serialization.json.JsonObject }.getOrDefault(false)

    companion object {
        /** Under the app's data directory (`filesDir`'s parent), where a restore puts the kept value back. */
        const val RELATIVE_COPY = "files/room-import/self_post_identifiers.json"
        const val EMPTY = "{}"
        /** Under noBackupFilesDir. */
        const val MOVED_MARKER = "room-sources/own_post.moved"
    }
}
