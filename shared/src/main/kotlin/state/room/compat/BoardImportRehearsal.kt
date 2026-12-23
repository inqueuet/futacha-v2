package com.valoser.futacha.shared.state.room.compat

import com.valoser.futacha.shared.util.finallyCleaning
import com.valoser.futacha.shared.util.replaceStoredFileOrThrow
import com.valoser.futacha.shared.util.readTextWithin
import android.content.Context
import com.valoser.futacha.shared.model.BoardSummary
import java.io.File

/**
 * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §5): the board import on throwaway files under [directory] and its own
 * database, for the kill tests (MigrationKillInstrumentedTest, the debug `:migration_kill_test` process). Touches no
 * user data: `boards_json` is a file there, and the database is named after the directory.
 */
class BoardImportRehearsal(context: Context, private val directory: File) {
    /** The application's context: a given Activity is never kept past it. */
    private val context: Context = context.applicationContext
    enum class Point { INSIDE_IMPORT, IMPORTED, COPIED, MOVED_ASIDE }

    /** What a finished import left. [copies]: the kept values under pre-room, as written. */
    data class State(val onTable: Boolean, val appBoards: List<BoardSummary>, val boardsJson: String?, val copies: List<String>)

    private val databaseName = "kill-boards-${directory.name}.db"
    private val value = File(directory, "boards_json")
    private val preRoom = File(directory, "pre-room")

    private val source get() = AppBoardsSource(
        readValue = { value.takeIf(File::exists)?.readTextWithin(com.valoser.futacha.shared.state.APP_STATE_BOARDS_JSON_MAX_CHARS * 4L) },
        writeValue = { replaceStoredFileOrThrow(value, it.encodeToByteArray()) { "could not write boards_json" } },
        clearValue = { value.delete() },
        dataDirectory = File(directory, "data"),
        preRoomDirectory = preRoom,
        movedMarker = File(directory, "moved"),
    )

    fun seed(boardsJson: String) {
        context.deleteDatabase(databaseName)
        directory.deleteRecursively()
        check(directory.mkdirs()) { "could not make $directory" }
        replaceStoredFileOrThrow(value, boardsJson.encodeToByteArray()) { "could not seed boards_json" }
    }

    /** Runs the import; [checkpoint] is called at each point (the kill process kills itself there). */
    suspend fun run(checkpoint: (Point) -> Unit = {}): State {
        val store = com.valoser.futacha.shared.state.room.StoreFactory.compatibilityStore(context, null, databaseName)
        finallyCleaning({ store.closeForTest() }) {
            val outcome = AppBoardsImporter(store, source) { checkpoint(Point.valueOf(it.name)) }.run()
            return State(
                onTable = outcome.onTable,
                appBoards = store.appBoards.value,
                boardsJson = value.takeIf(File::exists)?.readTextWithin(com.valoser.futacha.shared.state.APP_STATE_BOARDS_JSON_MAX_CHARS * 4L),
                copies = preRoom.walkTopDown().filter { it.isFile }.map { it.readTextWithin(com.valoser.futacha.shared.state.APP_STATE_BOARDS_JSON_MAX_CHARS * 4L) }.toList(),
            )
        }
    }

    /** The kept value's form (`{"present":true,"boards_json":...}`) for [raw]. */
    fun keptForm(raw: String?): String = AppBoardsSource.encode(AppBoardsSource.Copy(present = raw != null, boards_json = raw))

    fun delete() {
        context.deleteDatabase(databaseName)
        directory.deleteRecursively()
    }
}
