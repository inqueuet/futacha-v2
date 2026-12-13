package com.valoser.futacha.shared.state.room.compat

import com.valoser.futacha.shared.util.readTextWithin
import android.util.AtomicFile
import androidx.core.util.writeText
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
    private val restored = File(dataDirectory, RELATIVE_COPY)

    @Serializable
    internal data class Copy(val present: Boolean, val boards_json: String? = null)

    fun inPlace(): Boolean = restored.exists() || !movedMarker.exists()

    /** `boards_json` for the import (null: no key), the restored copy taken into it first. */
    suspend fun read(): String? {
        if (restored.exists()) {
            val current = readValue()
            // The copy is read only when it is needed: a damaged one no longer stops a usable value from being read
            // (audit 2026-12-08 G04).
            if (current == null || current == MOVED) {
                val copy = decode(restored.readTextWithin(com.valoser.futacha.shared.state.APP_STATE_BOARDS_JSON_MAX_CHARS * 4L))
                if (copy.present) writeValue(checkNotNull(copy.boards_json)) else clearValue()
            }
        }
        return readValue()
    }

    suspend fun moveAside(creationNumber: String, afterCopy: () -> Unit = {}) {
        val value = readValue()
        // Done already (every start after the import comes here): nothing to keep.
        if (!restored.exists() && movedMarker.exists() && value == MOVED) return
        val root = File(preRoomDirectory, "$creationNumber/$SOURCE")
        CompatDatabases.withCopiesLock {
            // A copy cut short before its rename (audit 2026-12-08 G03): may be truncated and is never read back, so it
            // is not the copy. It goes and the copy is made again (the value is still the original one: MOVED is
            // written only after the copy). `.new` is AtomicFile's; `.partial` is what 15.0 internal builds left.
            root.walkTopDown().filter { it.isFile && it.isUnfinishedCopy() }.toList().forEach { it.delete() }
            var target = File(root, RELATIVE_COPY)
            if (target.exists()) target = File(target.path + "-" + nowMillis())
            val parent = checkNotNull(target.parentFile)
            check(parent.isDirectory || parent.mkdirs()) { "could not make $parent" }
            when {
                restored.exists() -> check(restored.renameTo(target)) { "could not move ${restored.name} aside" }
                // Cut short after the copy (before or after the value was set to "[]"): the copy is already there and
                // is not made again (design §5-5).
                root.walkTopDown().any { it.isFile && !it.isUnfinishedCopy() } -> Unit
                else -> {
                    // Phase 14 stage 4 (11-4): AtomicFile writes `<copy>.new`, syncs it to storage, then renames it, so
                    // a power cut can no longer leave an empty copy that the next start takes as done.
                    AtomicFile(target).writeText(encode(Copy(present = value != null, boards_json = value)))
                    check(target.isFile) { "could not keep boards_json" }
                }
            }
        }
        afterCopy()
        if (value != MOVED) writeValue(MOVED)
        val markerParent = checkNotNull(movedMarker.parentFile)
        check(markerParent.isDirectory || markerParent.mkdirs()) { "could not make $markerParent" }
        if (!movedMarker.exists()) movedMarker.writeText(creationNumber)
    }

    companion object {
        /** room_import's source name and the folder under `pre-room/<number>/`. */
        const val SOURCE = "app_boards"
        /** Under the app's data directory (`filesDir`'s parent), where a restore puts the kept value back. */
        const val RELATIVE_COPY = "files/room-import/boards.json"
        private const val PARTIAL = ".partial"
        private const val ATOMIC_NEW = ".new"

        private fun File.isUnfinishedCopy() = name.endsWith(PARTIAL) || name.endsWith(ATOMIC_NEW)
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
            File(checkNotNull(app.filesDir.parentFile), RELATIVE_COPY).exists() || !movedMarker(app).exists()

        private val json = Json { ignoreUnknownKeys = true }
        fun encode(copy: Copy): String = json.encodeToString(Copy.serializer(), copy)
        fun decode(raw: String): Copy = json.decodeFromString(Copy.serializer(), raw)
    }
}
