package com.valoser.futacha.shared.classic.shared

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import com.valoser.futacha.shared.state.shareddata.SHARED_BOARDS_RECORD_KEY
import com.valoser.futacha.shared.state.shareddata.decodeSharedBoardsRecord
import com.valoser.futacha.shared.state.shareddata.reconcileSharedBoards

/**
 * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §0-3, §3): the pass in the store ([AndroidCompatibilityStore.runBoardPass]
 * on the two lists of the table) leaves the same two lists and the same record as today's [reconcileSharedBoards] on
 * the AppState store and the compatibility store, after the same writes, pass after pass, on both sides.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class BoardPassOnTableEquivalenceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val officials = listOf(
        "https://may.2chan.net/b/", "https://img.2chan.net/b/", "https://dat.2chan.net/b/", "https://jun.2chan.net/jun/",
        "https://may.2chan.net/27/", "https://dec.2chan.net/up2/", "https://zip.2chan.net/1/", "https://cgi.2chan.net/f/",
    )
    private val tutorial = "https://www.example.com/t/"
    private val others = listOf("https://nijiurachan.net/b/ai2/", "https://example.org/board/")

    private fun randomUrl(random: Random) = when (random.nextInt(8)) {
        0 -> tutorial
        1 -> others.random(random)
        2 -> officials.random(random).replace("https://", "http://") + "futaba.php"
        else -> officials.random(random)
    }

    private fun randomBoard(random: Random, n: Int) = BoardSummary(
        id = "id$n", name = if (random.nextInt(6) == 0) "" else "板$n", category = listOf("", "その他").random(random),
        url = randomUrl(random), description = if (random.nextBoolean()) "説明$n" else "", pinned = random.nextInt(5) == 0,
    )

    private fun compatBoard(url: String, order: Int, name: String): ClassicBoard {
        val canonical = checkNotNull(canonicalizeBoardUrl(url))
        return ClassicBoard(compatBoardKey(canonical), name, canonical, url, order)
    }

    private class Pair2(val state: AppStateStore, val old: AndroidCompatibilityStore, val new: AndroidCompatibilityStore)

    private fun store(root: java.io.File, name: String) =
        AndroidCompatibilityStore(context, JvmFileSystem(root), name).also { context.deleteDatabase(name) }

    private suspend fun assertSame(stores: Pair2, label: String) {
        assertEquals(stores.state.boards.first(), stores.new.appBoards.value, "$label: the AppState list")
        assertEquals(stores.old.boards.first(), stores.new.boards.first(), "$label: the compatibility list")
        assertEquals(stores.old.loadSharedData()[SHARED_BOARDS_RECORD_KEY]?.let(::decodeSharedBoardsRecord),
            stores.new.loadSharedData()[SHARED_BOARDS_RECORD_KEY]?.let(::decodeSharedBoardsRecord), "$label: the record")
    }

    @Test fun thePassInTheStoreDoesWhatTodaysPassDoes() = runBlocking<Unit> {
        val random = Random(1207)
        repeat(40) { round ->
            val root = Files.createTempDirectory("futacha-s6-pass").toFile()
            val stores = Pair2(AppStateStore(FakePlatformStateStorage()), store(root, "pass-old-$round.db"), store(root, "pass-new-$round.db"))
            try {
                stores.old.initialize()
                stores.new.initialize()
                stores.new.takeBoardsAsOnTableForTest()
                val compat = officials.shuffled(random).take(random.nextInt(0, officials.size))
                    .mapIndexed { i, url -> compatBoard(url, random.nextInt(0, 3), "互換$i") }.distinctBy { it.key }
                if (compat.isNotEmpty()) {
                    stores.old.upsertBoards(compat)
                    stores.new.upsertBoards(compat)
                }
                var n = 0
                val app = List(random.nextInt(0, 10)) { randomBoard(random, n++) }
                stores.state.setBoards(app)
                stores.new.updateAppBoards { app }
                assertSame(stores, "round $round start")
                repeat(8) { step ->
                    when (random.nextInt(6)) {
                        0 -> { // the person edits the AppState list
                            // Drawn once: the same edit on both stores.
                            val added = randomBoard(random, n++)
                            val pick = random.nextInt(1_000)
                            val edit: (List<BoardSummary>) -> List<BoardSummary> = when (random.nextInt(3)) {
                                0 -> { list -> list + added }
                                1 -> { list -> if (list.isEmpty()) list else list.filterIndexed { i, _ -> i != pick % list.size } }
                                else -> { list -> list.reversed() }
                            }
                            stores.state.updateBoards(edit)
                            stores.new.updateAppBoards(transform = edit)
                        }
                        1 -> { // the person deletes a compatibility board
                            stores.old.boards.first().randomOrNull(random)?.key?.let { key ->
                                stores.old.deleteBoard(key)
                                stores.new.deleteBoard(key)
                            }
                        }
                        2 -> { // a compatibility import
                            val board = randomBoard(random, n++)
                            stores.old.importModernBoards(listOf(board))
                            stores.new.importModernBoards(listOf(board))
                        }
                        else -> { // a pass
                            val side = if (random.nextBoolean()) SharedBoardSide.APP_STATE else SharedBoardSide.COMPAT
                            reconcileSharedBoards(stores.state, stores.old, side, nowEpochMillis = { 1_800_000_000_000L + step })
                            stores.new.runBoardPassForTest(side, 1_800_000_000_000L + step)
                        }
                    }
                    assertSame(stores, "round $round step $step")
                }
            } finally {
                stores.state.close()
                stores.old.closeForTest()
                stores.new.closeForTest()
                root.deleteRecursively()
            }
        }
    }
}
