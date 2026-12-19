package com.valoser.futacha.shared.state.room.compat

import com.valoser.futacha.shared.util.replaceStoredFileOrThrow
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §5-5, §5-6): the AppState board list's source, `boards_json`, as
 * [com.valoser.futacha.shared.state.room.rowset.OwnPostSource] keeps its own.
 *
 * - Moving aside writes `{"present":true,"boards_json":"<raw>"}` (`{"present":false}` when there was no key) to
 *   `pre-room/<number>/app_boards/[RELATIVE_COPY]` and then sets `boards_json` to `"[]"` (not taken away: `seedFrom`
 *   would write the first boards back at every start); [movedMarker] records that it went.
 * - "控えから戻す" (CompatDatabaseRestore) puts that file back at `<data directory>/[RELATIVE_COPY]`. [read] then takes it
 *   into `boards_json` (or takes the key away when it had none) unless a start at 14 since wrote a list there, so the
 *   import runs again on it.
 * - [inPlace]: the file put back is there, or the value has not been moved. `"[]"` is not the source's value, so it
 *   never counts as in place (no copy is made again at every start for it).
 */
internal class AppBoardsSource(
    private val readValue: suspend () -> String?,
    private val writeValue: suspend (String) -> Unit,
    private val clearValue: suspend () -> Unit,
    private val dataDirectory: File,
    private val preRoomDirectory: File,
    private val movedMarker: File,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val copies = KeptCopies(RELATIVE_COPY, decodes = { decodeOrNull(it) != null }, maxBytes = com.valoser.futacha.shared.state.APP_STATE_BOARDS_JSON_MAX_CHARS * 4L, nowMillis = nowMillis)

    @Serializable
    internal data class Copy(val present: Boolean, val boards_json: String? = null)

    fun inPlace(): Boolean = copies.candidates(dataDirectory).isNotEmpty() || !movedMarker.exists()

    /**
     * `boards_json` for the import (null: no key), the restored copy taken into it first. The copy is read only when it is
     * needed: a damaged one no longer stops a usable value from being read (audit 2026-12-08 G04). Restored copies that
     * hold different values are not chosen between: the read fails (counted by the import) and nothing is taken.
     */
    suspend fun read(): String? {
        val current = readValue()
        if (current == null || current == MOVED) {
            when (val kept = copies.choose(dataDirectory)) {
                KeptCopies.Choice.None -> Unit
                is KeptCopies.Choice.One -> {
                    val copy = checkNotNull(decodeOrNull(kept.text))
                    if (copy.present) writeValue(checkNotNull(copy.boards_json)) else clearValue()
                }
                is KeptCopies.Choice.Several -> throw UndecidableCopyException("the restored board copies differ: ${kept.names}")
                is KeptCopies.Choice.Unknown -> throw UndecidableCopyException("the restored board copy ${kept.name} cannot be read: ${kept.cause.message}")
            }
        }
        return readValue()
    }

    /**
     * Keeps the value under `pre-room/<creationNumber>/app_boards/` and then sets it to [MOVED]. The value is moved only
     * once a copy that reads back as it is was written whole (StoredFile, folder synced): "[]" is also an empty list, so
     * it never proves the copy is there. What is there and the value together decide (KeptCopies' rule):
     *
     * | value | copies under pre-room | what is done |
     * |---|---|---|
     * | anything | put back by a restore | moved back aside as they are |
     * | not moved | one, holding this value | kept (a kill after the copy) |
     * | not moved | none, another value, several, damaged | the others set aside, this value written |
     * | moved | one | kept (a kill after the value was moved, before the mark) |
     * | moved | none at all | the value is the person's own empty list: written |
     * | moved | several, or only damaged or unreadable ones | undecidable: nothing touched, no mark (the source stays in place, so PreRoomCleanup keeps pre-room/) |
     */
    suspend fun moveAside(creationNumber: String, afterCopy: () -> Unit = {}) {
        val value = readValue()
        // Done already (every start after the import comes here): nothing to keep.
        if (copies.candidates(dataDirectory).isEmpty() && movedMarker.exists() && value == MOVED) return
        val root = File(preRoomDirectory, "$creationNumber/$SOURCE")
        CompatDatabases.withCopies {
            copies.dropUnfinished(root)
            if (copies.candidates(dataDirectory).isNotEmpty()) {
                copies.moveBack(dataDirectory, root)
            } else {
                val expected = encode(Copy(present = value != null, boards_json = value))
                val kept = copies.choose(root)
                when {
                    value != MOVED && kept == KeptCopies.Choice.One(expected) -> Unit
                    value != MOVED -> copies.write(root, expected)
                    kept is KeptCopies.Choice.One -> Unit
                    kept == KeptCopies.Choice.None && copies.candidates(root).isEmpty() -> copies.write(root, expected)
                    else -> throw UndecidableCopyException("boards_json is already \"[]\" and the copy under pre-room cannot be told ($kept)")
                }
            }
        }
        afterCopy()
        if (value != MOVED) writeValue(MOVED)
        if (!movedMarker.exists()) replaceStoredFileOrThrow(movedMarker, creationNumber.encodeToByteArray()) { "could not mark boards_json moved" }
    }

    companion object {
        /** room_import's source name and the folder under `pre-room/<number>/`. */
        const val SOURCE = "app_boards"
        /** Under the app's data directory (`filesDir`'s parent), where a restore puts the kept value back. */
        const val RELATIVE_COPY = "files/room-import/boards.json"
        /** What `boards_json` holds once moved. */
        const val MOVED = "[]"
        /** Under noBackupFilesDir, as own_post's. */
        const val MOVED_MARKER = "room-sources/app_boards.moved"

        /** The app's source over [storage] (its DataStore `boards_json`). */
        fun of(app: android.content.Context, storage: com.valoser.futacha.shared.state.PlatformStateStorage): AppBoardsSource = AppBoardsSource(
            readValue = { storage.boardsJson.first() },
            writeValue = { storage.updateBoardsJson(it) },
            clearValue = { storage.clearBoardsJson() },
            dataDirectory = checkNotNull(app.filesDir.parentFile),
            preRoomDirectory = File(app.noBackupFilesDir, CompatDatabases.PRE_ROOM_DIRECTORY),
            movedMarker = movedMarker(app),
        )

        fun movedMarker(app: android.content.Context): File = File(app.noBackupFilesDir, MOVED_MARKER)

        /** For [CompatDatabases.userDatabaseSources]: the kept value put back by a restore, or not moved yet. */
        fun inPlace(app: android.content.Context): Boolean =
            KeptCopies(RELATIVE_COPY, decodes = { true }, maxBytes = 0).candidates(checkNotNull(app.filesDir.parentFile)).isNotEmpty() ||
                !movedMarker(app).exists()

        private val json = Json { ignoreUnknownKeys = true }
        fun encode(copy: Copy): String = json.encodeToString(Copy.serializer(), copy)
        fun decode(raw: String): Copy = json.decodeFromString(Copy.serializer(), raw)

        /** A copy that says what it holds: a value when present, none when not. Anything else is not a copy. */
        fun decodeOrNull(raw: String): Copy? = runCatching { decode(raw) }.getOrNull()?.takeIf { it.present == (it.boards_json != null) }
    }
}
