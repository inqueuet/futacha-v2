package com.valoser.futacha.shared.classic.shared

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.classic.registerTestBoard
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.CompatOpenedDatabase
import com.valoser.futacha.shared.state.room.compat.FutachaDatabaseHistoryTables
import com.valoser.futacha.shared.state.room.history.RoomHistoryStore
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json

/**
 * 12-S7 (docs/archive/v2-phase13-design-12-S7.md 8-4): the two sides write history_entry's rows at the same time. futacha's
 * store (RoomHistoryStore on the same database: removals, rewrites, a boardUrl that changes under the same identity)
 * and としあき(仮)'s store on the rows (writes, visits, updates, deletions, a board deleted and added back, which moves
 * its values between rows) run on two coroutines. After each round:
 * - としあき(仮)'s list and backup are those of a store on today's table that got the same writes alone, in the same
 *   order: futacha's writes neither put an old compat value back, nor removed a row holding compat values, nor wrote
 *   another URL's values;
 * - the rows keep design 2-3's invariants (no row in neither list, ...);
 * - futacha's rows, read again by a new store, are what futacha's store last wrote.
 * Each round has its own seed, printed when it fails.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class HistoryOnTableRaceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val json = Json { ignoreUnknownKeys = true }
    private val now = AtomicLong(1_700_000_000_000L)
    private val boardKeys = listOf("b1", "b2")

    private fun store(root: java.io.File, name: String) =
        AndroidCompatibilityStore(context, JvmFileSystem(root), name, currentTimeMillis = { now.get() }).also { context.deleteDatabase(name) }

    private fun url(no: Int) = "https://may.2chan.net/b/res/$no.htm"

    private fun compatEntry(random: Random, no: Int = random.nextInt(1, 13)) = ClassicHistoryEntry(
        canonicalUrl = url(no), originalUrl = url(no), boardKey = boardKeys.random(random), boardName = "板",
        threadNo = no.toString(), title = "互換${random.nextInt(5)}", thumbnailUrl = if (random.nextBoolean()) null else "https://t/$no.jpg",
        replyCount = random.nextInt(0, 50), contentUpdatedAtEpochMillis = now.get() - random.nextLong(0, 100_000),
        scrollAnchor = if (random.nextBoolean()) ScrollAnchor() else ScrollAnchor("p${random.nextInt(9)}", random.nextInt(-5, 5), random.nextInt(9), 1L),
        lastVisitedEpochMillis = now.get() - random.nextLong(0, 1000),
    )

    private val boardUrls = listOf("https://may.2chan.net/b/futaba.php", "https://may.2chan.net/b/")

    private fun appEntry(random: Random, no: Int) = ThreadHistoryEntry(
        no.toString(), "b", "題$no-${random.nextInt(4)}", "", "may", boardUrls.random(random),
        lastVisitedEpochMillis = 1_000L + random.nextLong(0, 5000), replyCount = random.nextInt(0, 30),
    )

    /** futacha's next list: one added or moved to the front, removed, rewritten, its boardUrl changed, or all gone. */
    private fun nextAppList(random: Random, list: List<ThreadHistoryEntry>): List<ThreadHistoryEntry> = when (random.nextInt(6)) {
        0, 1 -> appEntry(random, random.nextInt(1, 13)).let { e -> listOf(e) + list.filterNot { it.threadId == e.threadId } }
        2 -> if (list.isEmpty()) list else list - list.random(random)
        3 -> list.map { if (random.nextInt(3) == 0) it.copy(title = "書き換え${random.nextInt(9)}", replyCount = it.replyCount + 1) else it }
        4 -> list.map { if (random.nextInt(2) == 0) it.copy(boardUrl = boardUrls.first { url -> url != it.boardUrl }) else it }
        else -> if (random.nextInt(4) == 0) emptyList() else list
    }

    /** The same compat write on the store on the rows and on the reference; both fail or neither does. */
    private suspend fun both(rows: AndroidCompatibilityStore, alone: AndroidCompatibilityStore, label: String, write: suspend (AndroidCompatibilityStore) -> Unit) {
        val a = runCatching { write(alone) }
        val b = runCatching { write(rows) }
        assertEquals(a.isSuccess, b.isSuccess, "$label: ${a.exceptionOrNull()} / ${b.exceptionOrNull()}")
    }

    private suspend fun compatStep(rows: AndroidCompatibilityStore, alone: AndroidCompatibilityStore, random: Random, label: String) {
        now.addAndGet(random.nextLong(1, 2000))
        when (random.nextInt(8)) {
            0, 1 -> compatEntry(random).let { e -> both(rows, alone, "$label upsert") { it.upsertHistory(e) } }
            2, 3 -> compatEntry(random).let { e -> both(rows, alone, "$label visit") { it.recordHistoryVisit(e) } }
            4 -> url(random.nextInt(1, 13)).let { u -> val n = random.nextInt(0, 99); both(rows, alone, "$label update") { it.updateHistoryIfPresent(u) { e -> e.copy(replyCount = n, title = "更新") } } }
            5 -> url(random.nextInt(1, 13)).let { u -> both(rows, alone, "$label delete") { it.deleteHistory(u) } }
            6 -> List(3) { url(random.nextInt(1, 13)) }.let { us -> both(rows, alone, "$label delete several") { it.deleteHistories(us) } }
            else -> boardKeys.random(random).let { key -> both(rows, alone, "$label board") { it.deleteBoard(key); it.registerTestBoard(key) } }
        }
    }

    @Test fun theTwoSidesWritingAtOnceKeepEachOthersValues() = runBlocking<Unit> {
        val seeds = Random(1209)
        var shared = 0L
        repeat(30) { round ->
            val seed = seeds.nextLong()
            shared += try {
                runRound(round, seed)
            } catch (failure: Throwable) {
                throw AssertionError("round $round failed with seed $seed: ${failure.message}", failure)
            }
        }
        // The two sides really met on the same rows (a row in both lists at the end of a round).
        kotlin.test.assertTrue(shared > 0, "rows in both lists: $shared")
    }

    /** Runs one round; gives the number of rows in both lists at its end. */
    private suspend fun runRound(round: Int, seed: Long): Long {
        val root = Files.createTempDirectory("futacha-s7-race").toFile()
        val name = "history-race-$round.db"
        val rows = store(root, name).also { it.takeHistoryAsOnTableForTest() }
        val alone = store(root, "history-race-alone-$round.db")
        rows.initialize()
        alone.initialize()
        boardKeys.forEach { key -> rows.registerTestBoard(key); alone.registerTestBoard(key) }
        val lease = CompatDatabases.acquire(context, name, forceHelper = false)
        try {
            val database = (lease.database as CompatOpenedDatabase.OnRoom).database
            val futacha = RoomHistoryStore(FutachaDatabaseHistoryTables(database), null, json, "race")
            var written: List<ThreadHistoryEntry> = futacha.readHistorySnapshot(null) { null }
            val appRandom = Random(seed)
            val compatRandom = Random(seed xor 0x5EED)
            coroutineScope {
                launch(Dispatchers.Default) {
                    repeat(30) {
                        written = nextAppList(appRandom, written)
                        futacha.persistHistorySnapshot(written)
                        yield()
                    }
                }
                launch(Dispatchers.Default) {
                    repeat(30) { step ->
                        compatStep(rows, alone, compatRandom, "step $step")
                        yield()
                    }
                }
            }
            assertEquals(alone.history.first(), rows.history.first(), "としあき(仮)'s list is the one its writes make alone")
            assertEquals(alone.exportSettingsBackup(), rows.exportSettingsBackup(), "the backup too")
            HistoryRowsInvariants.check(rows, "the rows")
            assertEquals(futacha.readHistorySnapshot(null) { null }, written, "futacha's store holds what it wrote")
            val again = RoomHistoryStore(FutachaDatabaseHistoryTables(database), null, json, "race-again")
            assertEquals(written, again.readHistorySnapshot(null) { null }, "futacha's rows, read again")
            return rows.withSqlForTest { it.longForQuery("SELECT COUNT(*) FROM history_entry WHERE in_app = 1 AND in_compat = 1", null) }
        } finally {
            lease.release()
            rows.closeForTest()
            alone.closeForTest()
            root.deleteRecursively()
        }
    }
}
