package com.valoser.futacha.shared.classic.shared

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.classic.registerTestBoard
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * 12-S7 step 4 (docs/archive/v2-phase13-design-12-S7.md 3-2, 3-3, 4, 8-3): としあき(仮)'s history on history_entry's rows does
 * what compat_history does. The same random writes (open, visit, reply counts, delete one or several, clear, forget
 * the marks, the AppState import, trims, board deletion and addition, the reading position) go to a store on today's
 * table and to one on the rows; after each, both give the same list, refuse the same writes, and export the same
 * backup. futacha's rows written in between (by SQL, as RoomHistoryStore writes them) change nothing of it, and the
 * rows keep design 2-3's invariants.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CompatHistoryOnTableEquivalenceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var now = 1_700_000_000_000L
    private val boardKeys = listOf("b1", "b2", "b3")

    private fun store(root: java.io.File, name: String) =
        AndroidCompatibilityStore(context, JvmFileSystem(root), name, currentTimeMillis = { now }).also { context.deleteDatabase(name) }

    private fun url(no: Int) = "https://may.2chan.net/b/res/$no.htm"

    private fun entry(random: Random): ClassicHistoryEntry {
        val no = random.nextInt(1, 40)
        return ClassicHistoryEntry(
            canonicalUrl = url(no), originalUrl = if (random.nextInt(4) == 0) url(no) + "?x" else url(no),
            boardKey = if (random.nextInt(12) == 0) "unknown" else boardKeys.random(random), boardName = "板",
            threadNo = no.toString(), title = "題${random.nextInt(5)}", thumbnailUrl = if (random.nextBoolean()) null else "https://t/$no.jpg",
            replyCount = random.nextInt(0, 50), contentUpdatedAtEpochMillis = now - random.nextLong(0, 100_000),
            scrollAnchor = if (random.nextBoolean()) ScrollAnchor() else ScrollAnchor("p${random.nextInt(9)}", random.nextInt(-5, 5), random.nextInt(9), 1L),
            lastVisitedEpochMillis = now - random.nextLong(0, 1000).let { it - it % 3 },
        )
    }

    private fun modern(random: Random) = List(random.nextInt(0, 6)) {
        val no = random.nextInt(1, 40)
        ThreadHistoryEntry(no.toString(), "b", "題$no", "", "may", "https://may.2chan.net/b/futaba.php",
            lastVisitedEpochMillis = now - random.nextLong(0, 5000), replyCount = random.nextInt(0, 30))
    }

    /** The same write on both; both fail or neither does. */
    private suspend fun both(old: AndroidCompatibilityStore, new: AndroidCompatibilityStore, label: String, write: suspend (AndroidCompatibilityStore) -> Unit) {
        val a = runCatching { write(old) }
        val b = runCatching { write(new) }
        assertEquals(a.isSuccess, b.isSuccess, "$label: ${a.exceptionOrNull()} / ${b.exceptionOrNull()}")
    }

    /** futacha's side writes a row by SQL (a row of its own, or one of a URL としあき(仮) may hold). */
    private suspend fun futachaRow(store: AndroidCompatibilityStore, random: Random) = store.withSqlForTest { sql ->
        val no = random.nextInt(1, 40)
        if (random.nextBoolean()) {
            sql.execSQL(
                "INSERT INTO history_entry(identity, sort_key, thread_id, board_id, board_url, board_name, title, title_image_url, " +
                    "last_visited_at, reply_count, last_read_item_index, last_read_item_offset, has_auto_save, auto_refresh_disabled, " +
                    "has_self_post, canonical_thread_url, in_app, in_compat) VALUES(?, ?, ?, 'b', 'https://may.2chan.net/b/', 'may', 'ふ', '', 1, 2, 3, 0, 0, 0, 1, ?, 1, 0) " +
                    "ON CONFLICT(identity) DO UPDATE SET in_app = 1, title = 'ふ', board_url = 'https://may.2chan.net/b/', canonical_thread_url = excluded.canonical_thread_url",
                arrayOf<Any?>("b::$no", random.nextLong(-50, 50), no.toString(), url(no)),
            )
        } else {
            // As RoomHistoryStore leaves a row: futacha's values back to the defaults, the row deleted if not in the other list.
            sql.execSQL(
                "UPDATE history_entry SET in_app = 0, board_url = '', board_name = '', title = '', title_image_url = '', last_visited_at = 0, " +
                    "reply_count = 0, last_read_item_index = 0, last_read_item_offset = 0, last_read_post_id = NULL, has_auto_save = 0, " +
                    "auto_refresh_disabled = 0, last_confirmed_alive_at = NULL, has_self_post = 0, last_self_post_at = NULL, thread_status = NULL, " +
                    "viewed_post_count = NULL, viewed_last_post_id = NULL, viewed_at = NULL, canonical_thread_url = NULL WHERE identity = ? AND in_compat = 1",
                arrayOf<Any?>("b::$no"),
            )
            sql.execSQL("DELETE FROM history_entry WHERE identity = ? AND in_compat = 0", arrayOf<Any?>("b::$no"))
        }
    }

    @Test fun theRowsDoWhatCompatHistoryDoes() = runBlocking<Unit> {
        val random = Random(1208)
        var rowsSeen = 0L
        repeat(40) { round ->
            val root = Files.createTempDirectory("futacha-s7-history").toFile()
            val old = store(root, "history-old-$round.db")
            val new = store(root, "history-new-$round.db").also { it.takeHistoryAsOnTableForTest() }
            try {
                old.initialize()
                new.initialize()
                boardKeys.forEach { key -> old.registerTestBoard(key); new.registerTestBoard(key) }
                repeat(20) { step ->
                    now += random.nextLong(1, 2000)
                    val label = "round $round step $step"
                    val known = old.history.first().map { it.canonicalUrl }
                    fun someUrl() = if (known.isNotEmpty() && random.nextInt(4) != 0) known.random(random) else url(random.nextInt(1, 40))
                    when (random.nextInt(14)) {
                        0, 1 -> entry(random).let { e -> both(old, new, "$label upsert") { it.upsertHistory(e) } }
                        2, 3 -> entry(random).let { e -> both(old, new, "$label visit") { it.recordHistoryVisit(e) } }
                        4 -> someUrl().let { u -> val n = random.nextInt(0, 99); both(old, new, "$label update") { it.updateHistoryIfPresent(u) { e -> e.copy(replyCount = n, title = "更新") } } }
                        5 -> someUrl().let { u -> both(old, new, "$label delete") { it.deleteHistory(u) } }
                        6 -> List(3) { someUrl() }.let { us -> both(old, new, "$label delete several") { it.deleteHistories(us) } }
                        7 -> if (random.nextInt(3) == 0) both(old, new, "$label clear") { it.clearHistory() }
                        8 -> List(2) { someUrl() }.let { us -> both(old, new, "$label forget") { it.forgetHistoryTombstones(us) } }
                        9 -> modern(random).let { m -> both(old, new, "$label import") { it.importModernHistory(m) } }
                        10 -> {
                            // Past the 200 limit: the oldest go down to 190.
                            val many = (1..random.nextInt(195, 215)).map { n ->
                                entry(random).copy(canonicalUrl = "https://may.2chan.net/b/res/${1000 + n}.htm", originalUrl = "https://may.2chan.net/b/res/${1000 + n}.htm",
                                    threadNo = (1000 + n).toString(), boardKey = boardKeys.random(random), lastVisitedEpochMillis = now - n % 7)
                            }
                            both(old, new, "$label many") { s -> many.forEach { s.upsertHistory(it) } }
                        }
                        11 -> boardKeys.random(random).let { key -> both(old, new, "$label board") { it.deleteBoard(key); it.registerTestBoard(key) } }
                        12 -> futachaRow(new, random)
                        else -> someUrl().let { u -> val e = entry(random).copy(canonicalUrl = u, originalUrl = u); both(old, new, "$label open") { it.recordHistoryVisit(e) } }
                    }
                    assertEquals(old.history.first(), new.history.first(), "$label: the list")
                    assertEquals(old.exportSettingsBackup(), new.exportSettingsBackup(), "$label: the backup")
                    HistoryRowsInvariants.check(new, label)
                    val onRows = new.withSqlForTest { it.longForQuery("SELECT COUNT(*) FROM history_entry WHERE in_compat = 1", null) }
                    assertEquals(new.history.first().size.toLong(), onRows, "$label: the new store's list is on history_entry")
                    rowsSeen = maxOf(rowsSeen, onRows)
                }
            } finally {
                old.closeForTest()
                new.closeForTest()
                root.deleteRecursively()
            }
        }
        assertEquals(true, rowsSeen >= 190, "the trims ran on the rows ($rowsSeen)")
    }
}
