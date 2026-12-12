package com.valoser.futacha.shared.state.room.compat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.classicstore.AppBoardsImportOutcome
import com.valoser.futacha.shared.state.classicstore.APP_BOARDS_IMPORT_MAX_FAILURES
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.state.room.history.CheckpointStop
import com.valoser.futacha.shared.state.room.rowset.RowSetImportStatus
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §5): the board import. Both lists as rows with no sync computation and
 * compared; the marks; `boards_json` kept aside then `"[]"`; an unreadable value fails (counted, nothing touched);
 * a killed import at each point; a restored copy taken back; a later store decides on its own.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class AppBoardsImportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val json = Json { ignoreUnknownKeys = true }
    private val may = BoardSummary("may", "虹裏", "", "https://may.2chan.net/b/", "")
    private val may2 = BoardSummary("may2", "虹裏 2つ目", "その他", "http://may.2chan.net/b/futaba.php", "説明", pinned = true)
    private val tutorial = BoardSummary("t", "チュートリアル", "", "https://www.example.com/t/", "")
    private val aimoge = BoardSummary("a", "", "", "https://nijiurachan.net/b/ai2/", "")
    private val app = listOf(tutorial, may, may2, aimoge)

    private class World(val root: File, val name: String, val store: AndroidCompatibilityStore, var raw: String?) {
        val data = File(root, "data").apply { mkdirs() }
        val preRoom = File(root, "pre-room")
        val marker = File(root, "nobackup/room-sources/app_boards.moved")
        val source get() = AppBoardsSource({ raw }, { raw = it }, { raw = null }, data, preRoom, marker)
    }

    private fun world(raw: String?, block: suspend World.() -> Unit) = runBlocking {
        val root = Files.createTempDirectory("futacha-s6-import").toFile()
        val name = "s6-import-${System.nanoTime()}.db"
        context.deleteDatabase(name)
        val w = World(root, name, AndroidCompatibilityStore(context, JvmFileSystem(root), name), raw)
        try { w.block() } finally { w.store.closeForTest(); root.deleteRecursively() }
    }

    private fun encode(boards: List<BoardSummary>) = json.encodeToString(ListSerializer(BoardSummary.serializer()), boards)
    private fun compat(url: String, order: Int) = checkNotNull(canonicalizeBoardUrl(url)).let { ClassicBoard(compatBoardKey(it), "互換$order", it, url, order) }
    private fun World.copies() = preRoom.walkTopDown().filter { it.isFile }.toList()

    @Test fun bothListsBecomeRowsAsTheyAreAndTheValueGoesAside() = world(null) {
        raw = encode(app)
        store.initialize()
        val compatBoards = listOf(compat("https://img.2chan.net/b/", 0), compat("https://may.2chan.net/b/", 1))
        store.upsertBoards(compatBoards)
        val before = store.boards.first()
        val outcome = AppBoardsImporter(store, source).run()
        assertEquals(AppBoardsImportOutcome.Imported(app.size), outcome)
        assertEquals(app, store.appBoards.value, "the AppState list, order and fields")
        assertEquals(before, store.boards.first(), "the compatibility list as it was")
        assertEquals(AppBoardsSource.MOVED, raw)
        val copy = AppBoardsSource.decode(copies().single().readText())
        assertEquals(AppBoardsSource.Copy(true, encode(app)), copy)
        assertTrue(copies().single().path.endsWith("app_boards/files/room-import/boards.json"))
        assertTrue(marker.exists())
        assertEquals(AppBoardsImportOutcome.AlreadyImported, AppBoardsImporter(store, source).run())
        assertEquals(1, copies().size, "not copied again")
    }

    @Test fun noKeyImportsAnEmptyListAndKeepsTheDeviceNew() = world(null) {
        assertEquals(AppBoardsImportOutcome.Imported(0), AppBoardsImporter(store, source).run())
        assertEquals(emptyList(), store.appBoards.value)
        assertEquals(AppBoardsSource.Copy(false), AppBoardsSource.decode(copies().single().readText()))
        assertEquals("{\"present\":false}", copies().single().readText())
        assertEquals(AppBoardsSource.MOVED, raw)
    }

    @Test fun anUnreadableValueFailsTouchesNothingAndIsCountedUntilItGivesUp() = world("{not json") {
        RowSetImportStatus.clearForTest()
        repeat(APP_BOARDS_IMPORT_MAX_FAILURES) { i ->
            val outcome = AppBoardsImporter(store, source).run()
            assertIs<AppBoardsImportOutcome.Failed>(outcome)
            assertEquals(i + 1, outcome.failures)
            assertEquals(RowSetImportStatus.Failure(i + 1, gaveUp = i + 1 >= APP_BOARDS_IMPORT_MAX_FAILURES), RowSetImportStatus.failure.value, "the settings' notice")
        }
        assertIs<AppBoardsImportOutcome.GaveUp>(AppBoardsImporter(store, source).run())
        assertEquals(RowSetImportStatus.Failure(APP_BOARDS_IMPORT_MAX_FAILURES, gaveUp = true), RowSetImportStatus.failure.value)
        assertEquals("{not json", raw, "boards_json untouched")
        assertTrue(copies().isEmpty())
        assertFalse(marker.exists())
        assertEquals(false, store.appBoardsImported())
        assertTrue(RowSetImportStatus.retry(), "もう一度試す resets the count")
        assertIs<AppBoardsImportOutcome.Failed>(AppBoardsImporter(store, source).run(), "tried again after the reset")
        raw = encode(app)
        assertEquals(AppBoardsImportOutcome.Imported(app.size), AppBoardsImporter(store, source).run())
        assertEquals(null, RowSetImportStatus.failure.value, "the notice goes once imported")
        RowSetImportStatus.clearForTest()
    }

    @Test fun overTheLimitFailsToo() = world(null) {
        raw = encode(List(com.valoser.futacha.shared.model.MAX_REGISTERED_BOARDS + 1) { BoardSummary("x$it", "x", "", "https://example.org/$it/", "") })
        assertIs<AppBoardsImportOutcome.Failed>(AppBoardsImporter(store, source).run())
        assertTrue(raw!!.startsWith("["))
        assertTrue(copies().isEmpty())
    }

    @Test fun aKilledImportAtEachPointEndsTheSameAtTheNextStart() {
        AppBoardsImporter.Point.entries.forEach { point ->
            world(null) {
                raw = encode(app)
                val killed = runCatching {
                    AppBoardsImporter(store, source) { if (it == point) throw CheckpointStop("killed at $point") }.run()
                }.exceptionOrNull()
                assertIs<CheckpointStop>(killed, "$point")
                assertEquals(point != AppBoardsImporter.Point.INSIDE_IMPORT, store.appBoardsImported(), "$point: the mark")
                val next = AppBoardsImporter(store, source).run()
                assertTrue(next.onTable, "$point: $next")
                assertEquals(app, store.appBoards.value, "$point")
                assertEquals(AppBoardsSource.MOVED, raw, "$point")
                assertEquals(AppBoardsSource.Copy(true, encode(app)), AppBoardsSource.decode(copies().single().readText()), "$point: one copy, the raw value")
            }
        }
    }

    @Test fun aRestoredCopyIsTakenBackIntoBoardsJsonBeforeTheImport() = world(AppBoardsSource.MOVED) {
        val restored = File(data, AppBoardsSource.RELATIVE_COPY).apply { parentFile!!.mkdirs() }
        restored.writeText(AppBoardsSource.encode(AppBoardsSource.Copy(true, encode(app))))
        marker.parentFile!!.mkdirs(); marker.writeText("old")
        assertTrue(source.inPlace())
        assertEquals(AppBoardsImportOutcome.Imported(app.size), AppBoardsImporter(store, source).run())
        assertEquals(app, store.appBoards.value)
        assertFalse(restored.exists(), "the restored copy moved aside again")
        assertFalse(source.inPlace())
    }

    @Test fun aRestoredCopyWithoutAKeyTakesTheKeyAway() = world(AppBoardsSource.MOVED) {
        File(data, AppBoardsSource.RELATIVE_COPY).apply { parentFile!!.mkdirs() }.writeText("{\"present\":false}")
        assertEquals(null, source.read())
    }

    /**
     * Design §5-6 (Gemini S6-C1): "控えから戻す" with a backup taken before the import puts the kept boards_json back with
     * the database; the next start imports it again and both lists are what they were (a board added after is gone).
     */
    @Test fun aBackupFromBeforeTheImportRestoresAndImportsTheSameListsAgain() = world(null) {
        raw = encode(app)
        store.initialize()
        store.upsertBoards(listOf(compat("https://img.2chan.net/b/", 0), compat("https://may.2chan.net/b/", 1)))
        val compatBefore = store.boards.first()
        val backups = File(root, "backups")
        checkNotNull(store.backUpUserDataIfDue(backups)) { "the daily backup before the import" }
        assertEquals(AppBoardsImportOutcome.Imported(app.size), AppBoardsImporter(store, source).run())
        store.updateAppBoards { it + BoardSummary("later", "後で足した", "", "https://jun.2chan.net/b/", "") }
        store.closeForTest()

        val sources = listOf(PreRoomCleanup.Source(AppBoardsSource.SOURCE) { source.inPlace() })
        val backup = assertIs<CompatDatabaseRestore.Source.Backup>(CompatDatabaseRestore.candidate(backups, preRoom, null, sources))
        assertEquals(setOf(AppBoardsSource.SOURCE), backup.unmarkedSources)
        CompatDatabaseRestore.restore(backup, context.getDatabasePath(name), File(root, "db-aside"), preRoom, data, null, 1_800_000_000_000L)
        assertTrue(source.inPlace(), "the kept value is back where the import reads it")

        val again = AndroidCompatibilityStore(context, JvmFileSystem(root), name)
        try {
            assertEquals(AppBoardsImportOutcome.Imported(app.size), AppBoardsImporter(again, source).run())
            assertEquals(app, again.appBoards.value, "the AppState list as it was")
            assertEquals(compatBefore, again.boards.first(), "the compatibility list as it was")
            assertEquals(AppBoardsSource.MOVED, raw)
        } finally {
            again.closeForTest()
        }
    }

    /** Audit 2026-12-08 G03: a copy cut short before its rename was taken for the copy, and the value was moved anyway. */
    @Test fun aCopyCutShortBeforeItsRenameIsMadeAgain() = world(null) {
        raw = encode(app)
        val partial = File(preRoom, "n1/${AppBoardsSource.SOURCE}/${AppBoardsSource.RELATIVE_COPY}.partial").apply { parentFile!!.mkdirs() }
        partial.writeText("{\"present\":true,\"boards_js")
        source.moveAside("n1")
        assertEquals(AppBoardsSource.MOVED, raw)
        assertEquals(listOf("boards.json"), copies().map { it.name }, "the partial went and the copy was made")
        assertEquals(AppBoardsSource.Copy(true, encode(app)), AppBoardsSource.decode(copies().single().readText()))
    }

    /** 11-4: AtomicFile's unfinished `.new` (cut short before its rename) is not the copy either. */
    @Test fun anAtomicFileCopyCutShortBeforeItsRenameIsMadeAgain() = world(null) {
        raw = encode(app)
        val unfinished = File(preRoom, "n1/${AppBoardsSource.SOURCE}/${AppBoardsSource.RELATIVE_COPY}.new").apply { parentFile!!.mkdirs() }
        unfinished.writeText("{\"present\":true,\"boards_js")
        source.moveAside("n1")
        assertEquals(AppBoardsSource.MOVED, raw)
        assertEquals(listOf("boards.json"), copies().map { it.name }, "the unfinished copy went and the copy was made")
        assertEquals(AppBoardsSource.Copy(true, encode(app)), AppBoardsSource.decode(copies().single().readText()))
    }

    /** Audit 2026-12-08 G04: a damaged restored copy stopped the read even when the value itself was usable. */
    @Test fun aDamagedRestoredCopyDoesNotStopAUsableValue() = world(null) {
        raw = encode(app)
        File(data, AppBoardsSource.RELATIVE_COPY).apply { parentFile!!.mkdirs() }.writeText("{\"present\":tr")
        assertEquals(encode(app), source.read())
    }

    @Test fun aLaterStoreSeesTheMarkOnItsOwn() = world(null) {
        raw = encode(listOf(may2))
        store.initialize()
        store.upsertBoards(listOf(compat("https://may.2chan.net/b/", 0)))
        AppBoardsImporter(store, source).run()
        store.closeForTest()
        val later = AndroidCompatibilityStore(context, JvmFileSystem(root), name)
        try {
            later.initialize()
            assertEquals(listOf(compat("https://may.2chan.net/b/", 0).key), later.boards.first().map { it.key },
                "the AppState-only row (the same key's second board) is not one of としあき(仮)'s boards")
            assertEquals(listOf(may2), later.appBoards.value)
        } finally {
            later.closeForTest()
        }
    }
}
