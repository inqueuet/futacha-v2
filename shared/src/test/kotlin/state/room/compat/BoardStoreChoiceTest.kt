package com.valoser.futacha.shared.state.room.compat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.state.shareddata.bridgeProfileBoardsAndHistory
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.classic.shared.SharedBoardSide
import com.valoser.futacha.shared.state.shareddata.reconcileSharedBoards
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.state.AppStateBoardRoute
import com.valoser.futacha.shared.state.AppStateBoardStore
import com.valoser.futacha.shared.state.AppStateSeedDefaults
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.util.JvmFileSystem
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §4): the AppState store with the routed board store. The choice imports and
 * routes to the table; reads, writes, the seed and "explicitly empty" go there; a file the import fails on stays on
 * DataStore; an undecided choice shows no list and fails the writes; the bridge and the switch's pass run in the
 * compatibility store; the RoomBoardStore and the choice only call the store's functions (§6).
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class BoardStoreChoiceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val json = Json { ignoreUnknownKeys = true }
    private val may = BoardSummary("may", "虹裏", "", "https://may.2chan.net/b/", "")
    private val img = BoardSummary("img", "二次元裏", "", "https://img.2chan.net/b/", "")
    private val jun = BoardSummary("jun", "jun", "", "http://jun.2chan.net/b/", "")

    private class World(val storage: FakePlatformStateStorage, val compat: AndroidCompatibilityStore, val state: AppStateStore)

    private fun world(boardsJson: String?, block: suspend World.() -> Unit) = runBlocking {
        val root = Files.createTempDirectory("futacha-s6-choice").toFile()
        val name = "s6-choice-${System.nanoTime()}.db"
        context.deleteDatabase(name)
        File(context.noBackupFilesDir, AppBoardsSource.MOVED_MARKER).delete()
        File(checkNotNull(context.filesDir.parentFile), AppBoardsSource.RELATIVE_COPY).delete()
        val storage = FakePlatformStateStorage()
        if (boardsJson != null) storage.updateBoardsJson(boardsJson)
        val compat = AndroidCompatibilityStore(context, JvmFileSystem(root), name)
        val state = AppStateStore(storage, boardStore = RoutedBoardStore(context, storage, { compat }, name))
        try {
            World(storage, compat, state).block()
        } finally {
            state.close(); compat.closeForTest(); root.deleteRecursively()
            File(context.noBackupFilesDir, CompatDatabases.PRE_ROOM_DIRECTORY).deleteRecursively()
            File(context.noBackupFilesDir, AppBoardsSource.MOVED_MARKER).delete()
        }
    }

    private fun encode(boards: List<BoardSummary>) = json.encodeToString(ListSerializer(BoardSummary.serializer()), boards)
    private suspend fun World.started(): AppStateBoardRoute { state.startBoardStoreChoice(); return withTimeout(30_000) { state.boardRoute() } }

    @Test fun theChoiceImportsAndTheStoreReadsAndWritesTheTable() = world(null) {
        storage.updateBoardsJson(encode(listOf(may, jun)))
        assertIs<AppStateBoardRoute.Table>(started())
        assertEquals(listOf(may, jun), state.boards.first())
        assertEquals("[]", storage.boardsJson.first(), "boards_json kept aside")
        state.updateBoards { it + img }
        assertEquals(listOf(may, jun, img), state.boards.first())
        assertEquals(listOf(may, jun, img), compat.appBoards.value)
        assertEquals("[]", storage.boardsJson.first(), "DataStore is not written any more")
        state.setBoards(emptyList())
        assertEquals(emptyList(), state.boards.first())
        assertTrue(state.boardsExplicitlyEmpty.first())
        assertNull(state.lastStorageError.value)
    }

    @Test fun aNewDeviceIsSeededOnTheTableAndAnEmptiedOneIsNot() {
        world(null) {
            assertIs<AppStateBoardRoute.Table>(started())
            assertFalse(state.boardsExplicitlyEmpty.first(), "no key: not the person's empty list")
            state.seedIfEmpty(AppStateSeedDefaults(boards = listOf(may, img), history = emptyList()))
            assertEquals(listOf(may, img), state.boards.first())
            state.seedIfEmpty(AppStateSeedDefaults(boards = listOf(jun), history = emptyList()))
            assertEquals(listOf(may, img), state.boards.first(), "seeded once")
        }
        world("[]") {
            assertIs<AppStateBoardRoute.Table>(started())
            assertTrue(state.boardsExplicitlyEmpty.first(), "today's [] stays the person's empty list")
            state.seedIfEmpty(AppStateSeedDefaults(boards = listOf(may), history = emptyList()))
            assertEquals(emptyList(), state.boards.first())
        }
    }

    @Test fun theSeedRepairsAStoredListAsToday() = world(null) {
        storage.updateBoardsJson(encode(listOf(jun, may, may)))
        assertIs<AppStateBoardRoute.Table>(started())
        state.seedIfEmpty(AppStateSeedDefaults(boards = listOf(img), history = emptyList()))
        assertEquals(listOf(jun.copy(url = "https://jun.2chan.net/b/"), may), state.boards.first())
    }

    @Test fun anUpdateWithNoChangeDoesNotTakeTheSeedAway() = world(null) {
        assertIs<AppStateBoardRoute.Table>(started())
        state.updateBoards { it }
        assertFalse(state.boardsExplicitlyEmpty.first())
        state.seedIfEmpty(AppStateSeedDefaults(boards = listOf(may), history = emptyList()))
        assertEquals(listOf(may), state.boards.first())
    }

    @Test fun anUnreadableValueStaysOnDataStore() = world("{not json") {
        assertEquals(AppStateBoardRoute.DataStore, started())
        assertEquals("{not json", storage.boardsJson.first())
        state.updateBoards { it + may }
        assertEquals("{not json", storage.boardsJson.first(), "today's refusal of an unreadable list")
    }

    @Test fun anUndecidedChoiceShowsNoListAndFailsTheWrites() = runBlocking {
        val storage = FakePlatformStateStorage()
        storage.updateBoardsJson(encode(listOf(may)))
        val undecided = object : AppStateBoardStore {
            override fun start(scope: CoroutineScope) = Unit
            override suspend fun route() = AppStateBoardRoute.Unavailable(IllegalStateException("closed this time"))
        }
        val state = AppStateStore(storage, boardStore = undecided)
        try {
            state.startBoardStoreChoice()
            assertNull(withTimeoutOrNull(500) { state.boards.first() }, "no empty placeholder, no DataStore list")
            state.updateBoards { it + img }
            assertEquals(encode(listOf(may)), storage.boardsJson.first(), "DataStore is not written either")
            assertEquals("updateBoards", state.lastStorageError.value?.operation)
        } finally {
            state.close()
        }
    }

    @Test fun theBridgeSetsTheSideAndTheStoreRunsThePass() = world(null) {
        storage.updateBoardsJson(encode(listOf(may)))
        assertIs<AppStateBoardRoute.Table>(started())
        val bridge = CoroutineScope(Dispatchers.Default).launch {
            bridgeProfileBoardsAndHistory(state, compat, usesAppStateData = true) { _, failure -> throw AssertionError(failure) }
        }
        try {
            withTimeout(10_000) { while (compat.boards.first().none { it.name == may.name }) delay(20) }
            state.updateBoards { it + img }
            withTimeout(10_000) { while (compat.boards.first().none { it.canonicalUrl == canonicalizeBoardUrl(img.url) }) delay(20) }
        } finally {
            bridge.cancelAndJoin()
        }
        // The side is cleared with the screen: a later AppState write runs no pass.
        state.updateBoards { it + jun }
        delay(200)
        assertTrue(compat.boards.first().none { it.canonicalUrl == canonicalizeBoardUrl(jun.url) })
        // A switch's pass of the side being left is the store's.
        reconcileSharedBoards(state, compat, SharedBoardSide.APP_STATE)
        assertTrue(compat.boards.first().any { it.canonicalUrl == canonicalizeBoardUrl(jun.url) })
    }

    @Test fun aRestoreHoldsThePassesOfTheStore() = world(null) {
        storage.updateBoardsJson(encode(listOf(may)))
        assertIs<AppStateBoardRoute.Table>(started())
        val owner = Any()
        compat.setBoardSide(SharedBoardSide.APP_STATE, owner)
        val key = compatBoardKey(checkNotNull(canonicalizeBoardUrl(img.url)))
        com.valoser.futacha.shared.state.shareddata.withSharedBoardsRestore(compat, state, keep = { _: Unit -> false }) {
            state.updateBoards { it + img }
            assertTrue(compat.boards.first().none { it.key == key }, "held during the restore")
        }
        assertTrue(compat.boards.first().any { it.key == key }, "the held pass ran at the end")
        compat.setBoardSide(null, owner)
    }

    @Test fun theTableStoreAndTheChoiceOnlyCallTheCompatibilityStore() {
        val dir = File("src/main/kotlin/state/room/compat")
        listOf("RoomBoardStore.kt", "BoardStoreChoice.kt").forEach { name ->
            val source = File(dir, name).readText()
            listOf("execSQL", "rawQuery", "writableDatabase", "openHelper", "Dao", "CompatDatabases.acquire", "SQLiteDatabase").forEach { banned ->
                assertFalse(banned in source, "$name must not use $banned")
            }
        }
    }

    @Suppress("unused") private fun compat(url: String, order: Int) =
        checkNotNull(canonicalizeBoardUrl(url)).let { ClassicBoard(compatBoardKey(it), "互換$order", it, url, order) }

    @Test fun boardsThatCannotBeReadFailAOneShotReadAndAreTold() = runBlocking {
        val undecided = object : AppStateBoardStore {
            override fun start(scope: CoroutineScope) = Unit
            override suspend fun route() = AppStateBoardRoute.Unavailable(IllegalStateException("closed this time"))
        }
        val state = AppStateStore(FakePlatformStateStorage(), boardStore = undecided)
        try {
            // Waited for ever: a watch run kept its lock, a mode switch never ended.
            val read = kotlinx.coroutines.withTimeout(10_000) { runCatching { state.readBoards() } }
            assertTrue(read.isFailure)
            state.startBoardStoreChoice()
            val told = kotlinx.coroutines.withTimeout(10_000) { state.failureToTell.first { it != null } }
            assertEquals(AppStateStore.BOARDS_NOT_READ_MESSAGE, told)
            state.failureWasTold(told!!)
            state.tellFailure(told)
            assertEquals(null, state.failureToTell.value, "the same failure is told once in a process")
        } finally {
            state.close()
        }
    }

    @Test fun onlyAStoredListThatDoesNotDecodeIsUnreadable() = runBlocking {
        for ((stored, unreadable) in listOf(null to false, "[]" to false, encode(listOf(may)) to false, "{not json" to true)) {
            val storage = FakePlatformStateStorage()
            if (stored != null) storage.updateBoardsJson(stored)
            val state = AppStateStore(storage)
            assertEquals(unreadable, state.storedBoardsUnreadable(), "$stored")
            state.close()
        }
    }
}
