package com.valoser.futacha.shared.classic.shared

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.classic.shared.SingleMode.img
import com.valoser.futacha.shared.classic.shared.SingleMode.may
import com.valoser.futacha.shared.classic.shared.SingleMode.withStores
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.room.history.RoomHistoryStoreFixture
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.valoser.futacha.shared.state.shareddata.synchronizeSharedHistory

/**
 * 12-S7 step 1 (docs/archive/v2-phase13-design-12-S7.md 8-2): what the two history lists do today, fixed before the one-table
 * route exists, so that the same cases can run on the table later without changing an expectation. The compatibility
 * store's own rules first: the 200 -> 190 trim, a board's deletion, a write for a board it does not know, read positions.
 */
abstract class HistoryTodayCases {
    /** The AppState history's store: the history tables (12-S3), as on every device that will take the table route. */
    internal abstract fun historyStore(): AppStateHistoryStore?

    /** The compatibility store's statement logs keep the running subclass's name (compatSqlLogCheck). */
    @get:org.junit.Rule val compatSqlLogTestClass: org.junit.rules.TestRule = com.valoser.futacha.shared.classic.CompatSqlLogForTest.testClassRule()

    protected fun url(board: BoardSummary, threadId: String) = SingleMode.threadUrl(board, threadId)
    protected fun boardKey(board: BoardSummary) = compatBoardKey(SharedKeys.board(board).canonicalBoardUrl!!)

    protected fun visit(threadId: String, at: Long, board: BoardSummary = may, anchor: ScrollAnchor = ScrollAnchor()) = ClassicHistoryEntry(
        canonicalUrl = url(board, threadId), originalUrl = url(board, threadId), boardKey = boardKey(board), boardName = board.name,
        threadNo = threadId, title = "スレ$threadId", replyCount = 3, contentUpdatedAtEpochMillis = at, lastVisitedEpochMillis = at,
        scrollAnchor = anchor
    )

    private suspend fun AndroidCompatibilityStore.urls() = history.first().map { it.canonicalUrl }

    @Test fun theTwoHundredAndFirstRowTrimsToOneHundredAndNinetyOldestFirstAndByUrlOnATie() = withStores(historyStore = historyStore()) { compat, _ ->
        // 12 rows share the oldest visit time; 189 are newer. The 201st write deletes the 11 oldest: on the tie, the
        // smallest URLs go (ORDER BY last_visited_at ASC, canonical_url ASC).
        val tied = (100..111).map { visit("$it", at = 10) }
        tied.forEach { compat.recordHistoryVisit(it) }
        (200 until 389).forEach { compat.recordHistoryVisit(visit("$it", at = it.toLong())) }
        val left = compat.urls().toSet()
        assertEquals(190, left.size)
        val tiedLeft = tied.map { it.canonicalUrl }.filter { it in left }
        assertEquals(listOf(tied.map { it.canonicalUrl }.max()), tiedLeft, "of the tied rows only the largest URL stays")
        // Shown newest first; on a tie by URL ascending.
        assertEquals(compat.history.first().sortedWith(compareByDescending<ClassicHistoryEntry> { it.lastVisitedEpochMillis }.thenBy { it.canonicalUrl }), compat.history.first())
    }

    @Test fun deletingABoardTakesOnlyItsCompatibilityHistoryAndLeavesNoTombstone() = withStores(historyStore = historyStore()) { compat, state ->
        compat.recordHistoryVisit(visit("100", at = 10))
        compat.recordHistoryVisit(visit("200", at = 20, board = img))
        state.importHistoryEntries(listOf(ThreadHistoryEntry("100", "b", "スレ100", "", "may", url(may, "100"), 10, replyCount = 3)))
        val board = compat.boards.first().single { it.key == boardKey(may) }
        compat.deleteBoard(board.key)
        assertEquals(listOf(url(img, "200")), compat.urls(), "only the deleted board's rows go")
        assertEquals(listOf("100"), state.history.first().map { it.threadId }, "the AppState history keeps its row")
        // No tombstone: with the board back, upsertHistory (which skips a tombstoned URL) writes the row again.
        compat.upsertBoard(board)
        compat.upsertHistory(visit("100", at = 30))
        assertTrue(url(may, "100") in compat.urls(), "no tombstone was left by the board's deletion")
    }

    @Test fun aWriteForABoardTheStoreDoesNotKnowFailsAndWritesNothing() = withStores(historyStore = historyStore()) { compat, _ ->
        val unknown = BoardSummary("zz", "zz", "", "https://zz.2chan.net/b/futaba.php", "")
        val entry = visit("100", at = 10, board = unknown)
        assertFailsWith<Throwable> { compat.recordHistoryVisit(entry) }
        assertFailsWith<Throwable> { compat.upsertHistory(entry) }
        assertFailsWith<Throwable> { compat.openTab(SingleMode.tab(unknown, "100", insertedAt = 10), entry) }
        assertEquals(emptyList(), compat.urls())
        assertEquals(emptyList(), compat.tabs.first())
    }

    @Test fun rewritingAKnownRowWithAnUnknownBoardKeyFailsAndRollsBack() = withStores(historyStore = historyStore()) { compat, _ ->
        compat.recordHistoryVisit(visit("100", at = 10))
        assertFailsWith<Throwable> {
            compat.updateHistoryIfPresent(url(may, "100")) { it.copy(boardKey = "unknown-board", title = "changed") }
        }
        val row = compat.history.first().single()
        assertEquals(boardKey(may), row.boardKey)
        assertEquals("スレ100", row.title, "the failed write left nothing")
    }

    /** Takes [board]'s row away with the foreign keys off, as an old version could leave it (CompatDatabaseOpener keeps such rows). */
    private fun orphan(board: BoardSummary) {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val name = context.databaseList().single { it.startsWith("compat-") && it.endsWith(".db") }
        android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("PRAGMA foreign_keys=OFF")
            db.execSQL("DELETE FROM compat_board WHERE board_key=?", arrayOf(boardKey(board)))
        }
    }

    @Test fun aRowWhoseBoardIsGoneIsShownTakesPositionsAndDeletesButFailsAWholeRowWrite() = withStores(historyStore = historyStore()) { compat, _ ->
        val tab = SingleMode.tab(may, "100", insertedAt = 10)
        compat.openTab(tab, visit("100", at = 10))
        orphan(may)
        compat.recordHistoryVisit(visit("200", at = 20, board = img)) // any history write reads the list again
        assertEquals(setOf(url(may, "100"), url(img, "200")), compat.urls().toSet(), "shown in toshiaki: the list does not join the boards")
        // A position alone is written (only scroll_anchor_json changes).
        val anchor = ScrollAnchor(postNo = "7", offsetPx = 1, fallbackIndex = 6, snapshotRevision = 1)
        compat.updateScrollAnchor(tab.key, anchor)
        compat.recordHistoryVisit(visit("201", at = 21, board = img))
        assertEquals(anchor, compat.history.first().single { it.canonicalUrl == url(may, "100") }.scrollAnchor)
        // Every whole-row write sets board_key again, fails the foreign key and rolls the whole write back.
        assertFailsWith<Throwable> { compat.upsertHistory(visit("100", at = 30)) }
        assertFailsWith<Throwable> { compat.updateHistoryIfPresent(url(may, "100")) { it.copy(title = "changed") } }
        assertFailsWith<Throwable> {
            compat.applyCatalogReplyCounts(listOf(com.valoser.futacha.shared.classic.ClassicCatalogReplyCountUpdate(tab.key, url(may, "100"), 99)))
        }
        assertFailsWith<Throwable> { compat.closeTabs(setOf(tab.key), nowEpochMillis = 40, finalScrollAnchors = mapOf(tab.key to ScrollAnchor(postNo = "8"))) }
        val row = compat.history.first().single { it.canonicalUrl == url(may, "100") }
        assertEquals("スレ100", row.title)
        assertEquals(anchor, row.scrollAnchor)
        assertEquals(listOf(tab.key), compat.tabs.first().map { it.key }, "the failed close left the tab")
        // A deletion goes through.
        compat.deleteHistory(url(may, "100"))
        assertEquals(setOf(url(img, "200"), url(img, "201")), compat.urls().toSet())
    }

    @Test fun theStartUpBoardRepairKeepsToshiakisHistoryUnderTheCorrectedKey() = kotlinx.coroutines.runBlocking<Unit> {
        val root = java.nio.file.Files.createTempDirectory("futacha-history-repair").toFile()
        try {
            val fs = com.valoser.futacha.shared.util.JvmFileSystem(root)
            val first = com.valoser.futacha.shared.classic.androidCompatibilityStore(fs) { SingleMode.FIXTURE_NOW_MILLIS }
            first.initialize()
            first.closeForTest()
            // An old version stored the board under its futaba.php address (a key the start-up repair corrects).
            val legacyKey = "legacy-futaba-php-board"
            val legacyUrl = "https://may.2chan.net/b/futaba.php"
            val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            val name = context.databaseList().single { it.startsWith("compat-") && it.endsWith(".db") }
            android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.execSQL("INSERT INTO compat_board(board_key,name,canonical_url,original_url,sort_order) VALUES(?,?,?,?,?)", arrayOf<Any?>(legacyKey, "may", legacyUrl, legacyUrl, 0))
                if (HistoryRouteForTest.onTable) {
                    // 12-S7 8-1: the same row where an imported device keeps it (a row of its own on history_entry).
                    val identity = "compat::" + url(may, "100")
                    db.execSQL(
                        "INSERT INTO history_entry(identity, sort_key, thread_id, board_id, board_url, board_name, title, title_image_url, last_visited_at, reply_count, " +
                            "last_read_item_index, last_read_item_offset, has_auto_save, auto_refresh_disabled, has_self_post, in_app, in_compat, compat_url, compat_original_url, " +
                            "compat_board_key, compat_board_name, compat_thread_no, compat_title, compat_thumbnail_url, compat_reply_count, compat_content_updated_at, compat_last_visited_at) " +
                            "VALUES(?, 0, '100', ?, '', '', '', '', 0, 0, 0, 0, 0, 0, 0, 0, 1, ?, ?, ?, 'may', '100', 'スレ100', NULL, 3, 10, 10)",
                        arrayOf<Any?>(identity, legacyKey, url(may, "100"), url(may, "100"), legacyKey)
                    )
                    db.execSQL("INSERT INTO history_position(identity, mode, payload) VALUES(?, 'toshiaki', '{}')", arrayOf<Any?>(identity))
                } else {
                    db.execSQL(
                        "INSERT INTO compat_history(canonical_url,original_url,board_key,board_name,thread_no,title,thumbnail_url,reply_count,content_updated_at,last_visited_at,scroll_anchor_json) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                        arrayOf<Any?>(url(may, "100"), url(may, "100"), legacyKey, "may", "100", "スレ100", null, 3, 10L, 10L, "{}")
                    )
                }
            }
            val second = com.valoser.futacha.shared.classic.androidCompatibilityStore(fs) { SingleMode.FIXTURE_NOW_MILLIS }
            try {
                second.initialize()
                val row = second.history.first().single()
                assertEquals(url(may, "100"), row.canonicalUrl)
                assertEquals(boardKey(may), row.boardKey, "the row moved with its board to the corrected key")
                assertTrue(second.boards.first().none { it.key == legacyKey })
            } finally { second.closeForTest() }
        } finally { root.deleteRecursively() }
    }

    // --- With the copy between the two lists running (synchronizeSharedHistory, as any mode's screen runs it). ---

    private fun withSync(block: suspend kotlinx.coroutines.CoroutineScope.(AndroidCompatibilityStore, com.valoser.futacha.shared.state.AppStateStore, List<Throwable>) -> Unit) =
        withStores(historyStore = historyStore()) { compat, state -> kotlinx.coroutines.coroutineScope {
            val failures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
            val sync = launch(kotlinx.coroutines.Dispatchers.Default) {
                synchronizeSharedHistory(state, compat, importDebounceMillis = 50) { _, failure -> failures += failure }
            }
            try { block(compat, state, failures) } finally { sync.cancel() }
        } }

    private suspend fun waitUntil(what: String, condition: suspend () -> Boolean) {
        try { kotlinx.coroutines.withTimeout(10_000) { while (!condition()) kotlinx.coroutines.delay(20) } }
        catch (timeout: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("timed out: $what", timeout) }
    }

    private fun appRow(threadId: String, at: Long, board: BoardSummary = may, boardId: String = board.id, readIndex: Int = 0, readOffset: Int = 0) =
        ThreadHistoryEntry(threadId, boardId, "スレ$threadId", "", board.name, url(board, threadId), at, replyCount = 4,
            lastReadItemIndex = readIndex, lastReadItemOffset = readOffset)

    @Test fun rowsTrimmedFromToshiakisListStayInTheAppStateList() = withSync { compat, state, failures ->
        (1..201).forEach { compat.recordHistoryVisit(visit("${1000 + it}", at = it.toLong())) }
        waitUntil("all 201 rows reach the AppState list") { state.history.first().size == 201 }
        assertEquals(190, compat.history.first().size)
        kotlinx.coroutines.delay(300)
        assertEquals(201, state.history.first().size, "a difference never deletes: the trimmed rows stay in AppState")
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test fun aBoardsDeletionComesBackOnlyAtAnExplicitTrigger() = withSync { compat, state, _ ->
        state.importHistoryEntries(listOf(appRow("100", at = 10)))
        waitUntil("copied to toshiaki") { url(may, "100") in compat.urls() }
        kotlinx.coroutines.delay(500) // the passes settle (both lists agree), so no copy is still pending
        val board = compat.boards.first().single { it.key == boardKey(may) }
        compat.deleteBoard(board.key)
        assertEquals(emptyList(), compat.urls())
        compat.upsertBoard(board)
        kotlinx.coroutines.delay(400)
        assertEquals(emptyList(), compat.urls(), "adding the board again alone does not bring the row back")
        assertEquals(listOf("100"), state.history.first().map { it.threadId }, "AppState kept it")
        // A change of the AppState list's shared fields (here a new visit elsewhere) runs the AppState -> toshiaki pass.
        state.importHistoryEntries(listOf(appRow("101", at = 11)))
        waitUntil("back in toshiaki at the next pass") { url(may, "100") in compat.urls() }
    }

    @Test fun aRowCopiedToToshiakiStartsAtTheAppStatePosition() = withSync { compat, state, _ ->
        state.importHistoryEntries(listOf(appRow("100", at = 10, readIndex = 7, readOffset = 9)))
        waitUntil("copied") { url(may, "100") in compat.urls() }
        val anchor = compat.history.first().single().scrollAnchor
        assertEquals(7, anchor.fallbackIndex)
        assertEquals(9, anchor.offsetPx)
    }

    @Test fun twoAppStateRowsOfOneThreadBecomeOneAtTheFirstPassNewestVisitFirst() = withSync { compat, state, _ ->
        state.importHistoryEntries(listOf(
            appRow("100", at = 30), appRow("100", at = 20, boardId = boardKey(may)), appRow("200", at = 25)
        ))
        compat.recordHistoryVisit(visit("300", at = 5)) // a toshiaki change runs the toshiaki -> AppState pass
        waitUntil("the toshiaki row reaches AppState") { "300" in state.history.first().map { it.threadId } }
        val rows = state.history.first()
        assertEquals(listOf("100", "200", "300"), rows.map { it.threadId }.sorted(), "one row per thread")
        assertEquals(rows.sortedByDescending { it.lastVisitedEpochMillis }, rows, "newest visit first")
        // Which of the two rows of 100 stays (visited at 30 or at 20) depends on the order the passes run in today: both
        // were seen (2026-12-07), so only the kept row being one of them is fixed here.
        assertTrue(rows.single { it.threadId == "100" }.lastVisitedEpochMillis in setOf(20L, 30L))
    }

    @Test fun aToshiakiRowOfABoardAppStateDoesNotKnowArrivesUnderTheCompatibilityKey() = withSync { compat, state, _ ->
        state.setBoards(listOf(may))
        compat.recordHistoryVisit(visit("100", at = 10, board = img))
        waitUntil("arrives in AppState") { state.history.first().isNotEmpty() }
        assertEquals(boardKey(img), state.history.first().single().boardId)
    }

    @Test fun clearingOneListAloneLeavesTheOther() = withSync { compat, state, _ ->
        state.importHistoryEntries(listOf(appRow("100", at = 10)))
        compat.recordHistoryVisit(visit("200", at = 20))
        waitUntil("both lists hold both") { compat.urls().size == 2 && state.history.first().size == 2 }
        compat.clearHistory() // toshiaki's 「履歴を全消去」 path that clears its own store only
        kotlinx.coroutines.delay(400)
        assertEquals(emptyList(), compat.urls())
        assertEquals(setOf("100", "200"), state.history.first().map { it.threadId }.toSet(), "AppState keeps both")
        state.clearHistory()
        kotlinx.coroutines.delay(400)
        assertEquals(emptyList(), state.history.first())
        assertEquals(emptyList(), compat.urls())
    }

    @Test fun toshiakisReadPositionStaysThroughAnchorUpdatesAndTabClose() = withStores(historyStore = historyStore()) { compat, _ ->
        val tab = SingleMode.tab(may, "100", insertedAt = 10)
        compat.openTab(tab, visit("100", at = 10))
        val first = ScrollAnchor(postNo = "5", offsetPx = 12, fallbackIndex = 4, snapshotRevision = 2)
        compat.updateScrollAnchor(tab.key, first)
        assertEquals(first, compat.history.first().single().scrollAnchor, "the tab's anchor is the history's too")
        val last = ScrollAnchor(postNo = "9", offsetPx = 3, fallbackIndex = 8, snapshotRevision = 3)
        compat.closeTabs(setOf(tab.key), nowEpochMillis = 20, finalScrollAnchors = mapOf(tab.key to last))
        assertEquals(last, compat.history.first().single().scrollAnchor, "the last frame's anchor stays after the close")
    }
}

/** HistoryTodayCases on today's two stores: the compatibility store's own history and the AppState history tables. */
@RunWith(RobolectricTestRunner::class)
open class HistoryTodayCharacterizationTest : HistoryTodayCases() {
    private val tables = RoomHistoryStoreFixture("history-today-characterization-test.db")

    @AfterTest fun closeTables() = tables.close()

    override fun historyStore(): AppStateHistoryStore? = tables.store(null, "AppStateStore")
}
