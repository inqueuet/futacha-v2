package com.valoser.futacha.shared.compat.shared

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.compat.AndroidCompatibilityStore
import com.valoser.futacha.shared.compat.canonicalizeBoardUrl
import com.valoser.futacha.shared.compat.compatBoardKey
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 12-S6 (docs/v2-phase13-design-12-S6.md §3): when the store runs the board pass. Only the side in use, only on a
 * change of its own list, after the person's write has committed; never while no screen set a side; not during a
 * restore (the held pass runs once at its end); the AppState write over the limits is skipped and told while the rest
 * of the pass goes on; a board deleted from the compatibility list keeps its AppState entry until the pass decides.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class BoardPassTriggersOnTableTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val may = BoardSummary("may", "虹裏may", "", "https://may.2chan.net/b/", "")
    private val img = BoardSummary("img", "虹裏img", "", "https://img.2chan.net/b/", "")
    private val jun = BoardSummary("jun", "jun", "", "https://jun.2chan.net/jun/", "")
    private val tutorial = BoardSummary("t", "チュートリアル", "", "https://www.example.com/t/", "")
    private fun key(board: BoardSummary) = compatBoardKey(checkNotNull(canonicalizeBoardUrl(board.url)))

    private fun withStore(block: suspend kotlinx.coroutines.CoroutineScope.(AndroidCompatibilityStore) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("futacha-s6-trig").toFile()
        val name = "s6-trig-${System.nanoTime()}.db"
        context.deleteDatabase(name)
        val store = AndroidCompatibilityStore(context, JvmFileSystem(root), name)
        try {
            store.initialize()
            store.takeBoardsAsOnTableForTest()
            block(store)
        } finally {
            store.closeForTest()
            root.deleteRecursively()
        }
    }

    private suspend fun AndroidCompatibilityStore.compatKeys() = boards.first().map { it.key }

    @Test fun noSideNoPass() = withStore { store ->
        store.updateAppBoards { listOf(may, img) }
        store.importModernBoards(listOf(jun))
        assertEquals(listOf(may, img), store.appBoards.value)
        assertEquals(listOf(key(jun)), store.compatKeys(), "no screen: nothing joins the two lists")
    }

    @Test fun anAppStateWriteRunsThePassInTheAppStateModesOnly() = withStore { store ->
        val owner = Any()
        store.setBoardSide(SharedBoardSide.COMPAT, owner)
        store.updateAppBoards { listOf(may, img) }
        assertEquals(emptyList(), store.compatKeys(), "としあき(仮): an AppState write runs no pass")
        store.setBoardSide(SharedBoardSide.APP_STATE, owner) // its list is not empty: its first pass runs
        assertEquals(listOf(key(may), key(img)), store.compatKeys())
        store.updateAppBoards { it + jun }
        assertEquals(listOf(key(may), key(img), key(jun)), store.compatKeys(), "the write's pass, after it")
    }

    @Test fun aCompatibilityWriteRunsThePassInToshiakiOnly() = withStore { store ->
        val owner = Any()
        store.setBoardSide(SharedBoardSide.APP_STATE, owner)
        store.importModernBoards(listOf(jun))
        assertEquals(emptyList(), store.appBoards.value, "an AppState mode: the store's write runs no pass")
        store.setBoardSide(SharedBoardSide.COMPAT, owner)
        assertEquals(listOf(key(jun)), store.appBoards.value.map { it.id }, "added as today: the store's board, its key as id")
        store.importModernBoards(listOf(may))
        assertTrue(store.appBoards.value.any { it.url.contains("may.2chan.net") }, "the write's pass, after it")
    }

    @Test fun anOldScreensClearDoesNotStopTheNewOne() = withStore { store ->
        val old = Any()
        val new = Any()
        store.setBoardSide(SharedBoardSide.COMPAT, old)
        store.setBoardSide(SharedBoardSide.APP_STATE, new)
        store.setBoardSide(null, old) // the old Activity goes after the new one set its side
        store.updateAppBoards { listOf(may) }
        assertEquals(listOf(key(may)), store.compatKeys(), "the new screen's side still runs")
        store.setBoardSide(null, new)
        store.updateAppBoards { it + img }
        assertEquals(listOf(key(may)), store.compatKeys(), "no side: no pass")
    }

    @Test fun noPassDuringARestoreAndTheHeldOneRunsOnceAtItsEnd() = withStore { store ->
        store.setBoardSide(SharedBoardSide.APP_STATE, Any())
        store.beginRestoreHold()
        store.beginRestoreHold()
        store.updateAppBoards { listOf(may) }
        assertEquals(listOf(may), store.appBoards.value, "the write commits")
        assertEquals(emptyList(), store.compatKeys(), "the pass waits")
        store.endRestoreHold()
        assertEquals(emptyList(), store.compatKeys(), "counted: the first end does not lift it")
        store.endRestoreHold()
        assertEquals(listOf(key(may)), store.compatKeys())
    }

    @Test fun aDeletedCompatibilityRowKeepsItsAppStateBoardUntilThePassDecides() = withStore { store ->
        store.updateAppBoards { listOf(may, img) }
        store.runBoardPass(SharedBoardSide.APP_STATE)
        store.deleteBoard(key(img))
        assertEquals(listOf(may, img), store.appBoards.value, "the AppState board moved to a row of its own")
        store.runBoardPass(SharedBoardSide.COMPAT)
        assertEquals(listOf(may), store.appBoards.value, "the compatibility side's pass takes the deletion")
        assertEquals(listOf(key(may)), store.compatKeys())
    }

    @Test fun anAppStateWriteOverTheLimitIsSkippedAndToldAndThePassGoesOn() = withStore { store ->
        val full = List(com.valoser.futacha.shared.model.MAX_REGISTERED_BOARDS) { BoardSummary("x$it", "x$it", "", "https://www.example.com/x$it/futaba.php", "") }
        store.updateAppBoards { full }
        store.importModernBoards(listOf(jun))
        val told = async { withTimeout(10_000) { store.appBoardWriteFailures.first() } }
        kotlinx.coroutines.yield()
        store.runBoardPass(SharedBoardSide.APP_STATE)
        assertTrue(told.await().message.orEmpty().contains("上限"))
        assertEquals(full.size, store.appBoards.value.size, "nothing of the pass reaches the AppState list")
        assertTrue(store.appBoards.value.none { it.id == jun.id })
        assertTrue(store.loadSharedData().containsKey(SHARED_BOARDS_RECORD_KEY), "the rest of the pass went on (its record)")
    }

    @Test fun anAppStateWriteOverTheLimitIsRefusedWithTodaysMessage() = withStore { store ->
        val over = List(com.valoser.futacha.shared.model.MAX_REGISTERED_BOARDS + 1) { BoardSummary("x$it", "x$it", "", "https://www.example.com/x$it/", "") }
        val error = runCatching { store.updateAppBoards { over } }.exceptionOrNull()
        assertEquals("板の登録数が保存上限を超えています", error?.message)
        assertEquals(emptyList(), store.appBoards.value)
    }

    @Test fun theBenchmarksTutorialStaysWhenImgsRowGoes() = withStore { store ->
        store.upsertBenchmarkTutorialBoard(com.valoser.futacha.shared.compat.CompatBoard(
            key(img), "チュートリアル", "https://img.2chan.net/b/", "https://www.example.com/t/futaba.php", 0))
        val benchmarkTutorial = tutorial.copy(url = "https://www.example.com/t/futaba.php")
        store.updateAppBoards { listOf(benchmarkTutorial) }
        store.deleteBoard(key(img))
        assertEquals(listOf(benchmarkTutorial), store.appBoards.value)
    }
}
