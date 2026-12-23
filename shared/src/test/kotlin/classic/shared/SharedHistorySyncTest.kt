package com.valoser.futacha.shared.classic.shared

import com.valoser.futacha.shared.state.forgetHistoryTombstonesNow

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.classic.classicHistorySharedMetadata
import com.valoser.futacha.shared.classic.mergeCompatibilityHistory
import com.valoser.futacha.shared.classic.planModernHistoryImport
import com.valoser.futacha.shared.classic.shared.SingleMode.may
import com.valoser.futacha.shared.classic.shared.SingleMode.withStores
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.FutachaThreadHistoryContext
import com.valoser.futacha.shared.ui.dismissHistoryEntry
import com.valoser.futacha.shared.ui.recordFutachaVisitedThreadNow
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import com.valoser.futacha.shared.state.shareddata.withSharedBoardsRestore
import com.valoser.futacha.shared.state.shareddata.modernHistorySharedMetadata
import com.valoser.futacha.shared.state.shareddata.synchronizeSharedHistory

/**
 * The history of the four modes as one list (plan B3, state/shareddata/SharedHistory.kt): copied both ways whatever mode is
 * shown, never deleted by a difference, and a deletion does not come back.
 */
abstract class SharedHistorySyncCases {
    protected val now get() = Clock.System.now().toEpochMilliseconds()
    protected fun mayUrl(threadId: String) = SingleMode.threadUrl(may, threadId)

    /** 12-S3 (design part 2, 3-5): the AppState history's store; null keeps the old single preference. */
    internal abstract fun historyStore(): AppStateHistoryStore?

    /** The compatibility store's statement logs keep the running subclass's name (compatSqlLogCheck). */
    @get:org.junit.Rule val compatSqlLogTestClass: org.junit.rules.TestRule = com.valoser.futacha.shared.classic.CompatSqlLogForTest.testClassRule()

    protected fun visit(threadId: String, at: Long) = ClassicHistoryEntry(
        canonicalUrl = mayUrl(threadId), originalUrl = mayUrl(threadId),
        boardKey = compatBoardKey("https://may.2chan.net/b/"), boardName = "may", threadNo = threadId,
        title = "スレ$threadId", replyCount = 3, contentUpdatedAtEpochMillis = at, lastVisitedEpochMillis = at,
        scrollAnchor = ScrollAnchor()
    )

    protected suspend fun openInFutacha(state: AppStateStore, threadId: String, at: Long) {
        val context = FutachaThreadHistoryContext("スレ$threadId", mayUrl(threadId), 4, "")
        recordFutachaVisitedThreadNow(state, state.history.first(), threadId, may, context, currentTimeMillis = at)
    }

    /** Runs [block] with the shared history copy running, as the screen of any mode does. */
    private fun withSync(block: suspend CoroutineScope.(AndroidCompatibilityStore, AppStateStore, List<Throwable>) -> Unit) =
        withStores(historyStore = historyStore()) { compat, state -> coroutineScope {
            val failures = CopyOnWriteArrayList<Throwable>()
            val sync = launch(Dispatchers.Default) {
                synchronizeSharedHistory(state, compat, importDebounceMillis = 50) { _, failure -> failures += failure }
            }
            try { block(compat, state, failures) } finally { sync.cancel() }
        } }

    protected suspend fun waitUntil(what: String, condition: suspend () -> Boolean) {
        try { withTimeout(10_000) { while (!condition()) delay(20) } }
        catch (timeout: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("timed out: $what", timeout) }
    }

    protected suspend fun AppStateStore.threads() = history.first().map { it.threadId }.toSet()
    protected suspend fun AndroidCompatibilityStore.threads() = history.first().map { it.threadNo }.toSet()

    @Test fun aThreadReadInToshiakiShowsInTheAppStateModesWithoutASwitch() = withSync { compat, state, failures ->
        compat.recordHistoryVisit(visit("100", now))
        waitUntil("the AppState history gets the row") { "100" in state.threads() }
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test fun aThreadOpenedInAnAppStateModeShowsInToshiakiWithoutASwitch() = withSync { compat, state, failures ->
        openInFutacha(state, "200", now)
        waitUntil("the compatibility history gets the row") { "200" in compat.threads() }
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test fun aDifferenceNeverDeletes() = withSync { compat, state, _ ->
        openInFutacha(state, "300", now)
        compat.recordHistoryVisit(visit("301", now))
        waitUntil("both rows in both stores") { state.threads() == setOf("300", "301") && compat.threads() == setOf("300", "301") }
        // A row missing on one side (here taken away there alone) is not a deletion of the other side's.
        compat.deleteHistory(mayUrl("301"))
        state.removeHistoryEntry(state.history.first().first { it.threadId == "300" })
        delay(400)
        assertTrue("301" in state.threads(), "the AppState row stays")
        assertTrue("300" in compat.threads(), "the compatibility row stays")
    }

    @Test fun aDeletionDoesNotComeBackThroughTheCopy() = withSync { compat, state, failures ->
        openInFutacha(state, "400", now)
        waitUntil("copied") { "400" in compat.threads() }
        val _ = dismissHistoryEntry(state, autoSavedThreadRepository = null, compatibilityStore = compat, entry = state.history.first().single()) // reason: the stores are checked
        delay(400)
        assertEquals(emptySet(), state.threads())
        assertEquals(emptySet(), compat.threads())
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test fun aThreadOpenedAgainComesBackInBothEvenWithAClockSetBack() = withSync { compat, state, _ ->
        // The other store's clock is fixed at FIXTURE_NOW_MILLIS here: visits before it are older than its deletion (with
        // the wall clock they were always newer, and the copy alone brought the row back).
        openInFutacha(state, "500", SingleMode.FIXTURE_NOW_MILLIS - 1_000)
        waitUntil("copied") { "500" in compat.threads() }
        val _ = dismissHistoryEntry(state, autoSavedThreadRepository = null, compatibilityStore = compat, entry = state.history.first().single()) // reason: the stores are checked
        // Opened again with a visit time before the deletion (a clock set back): the open forgets both tombstones.
        openInFutacha(state, "500", SingleMode.FIXTURE_NOW_MILLIS - 60_000)
        waitUntil("back in the AppState history") { "500" in state.threads() }
        waitUntil("back in the compatibility history") { "500" in compat.threads() }
    }

    @Test fun aThreadOpenedAgainWhileNoScreenListensComesBackInToshiakiOnceOneDoes() = withStores(historyStore = historyStore()) { compat, state ->
        coroutineScope {
            val failures = CopyOnWriteArrayList<Throwable>()
            fun sync() = launch(Dispatchers.Default) {
                synchronizeSharedHistory(state, compat, importDebounceMillis = 50) { _, failure -> failures += failure }
            }
            val first = sync()
            // Visits before the other store's clock (fixed at FIXTURE_NOW_MILLIS here), so its deletion is newer than both.
            openInFutacha(state, "700", SingleMode.FIXTURE_NOW_MILLIS - 1_000)
            waitUntil("copied") { "700" in compat.threads() }
            val row = state.history.first().single()
            dismissHistoryEntry(state, autoSavedThreadRepository = null, compatibilityStore = compat, entry = row)
            waitUntil("deleted in both") { "700" !in compat.threads() && "700" !in state.threads() }
            first.cancelAndJoin()
            // Opened again with a visit before the deletion (a clock set back) while no screen copies the history: the
            // notice has no one to hear it, and the copy alone keeps the row out there.
            val reopened = row.copy(lastVisitedEpochMillis = SingleMode.FIXTURE_NOW_MILLIS - 60_000)
            assertEquals(
                com.valoser.futacha.shared.state.HistoryOpenOutcome.Saved,
                state.prependOrReplaceHistoryEntry(reopened, state.askHistoryOpen(row.threadId, row.boardId, row.boardUrl)),
            )
            assertTrue("700" in state.threads())
            assertTrue("700" !in compat.threads())
            val second = sync()
            try {
                waitUntil("back in the compatibility history") { "700" in compat.threads() }
            } finally {
                second.cancel()
            }
            assertTrue(failures.isEmpty(), failures.toString())
        }
    }

    /**
     * More re-openings than the notice queue holds (64), while no screen copies the history, and then while one does:
     * every one comes back in としあき(仮)'s store (the notice only wakes the copy; the kept list says what to apply).
     */
    @Test fun moreReopensThanTheNoticesHoldAllComeBackInToshiaki() = withStores(historyStore = historyStore()) { compat, state ->
        coroutineScope {
            val failures = CopyOnWriteArrayList<Throwable>()
            fun sync() = launch(Dispatchers.Default) {
                synchronizeSharedHistory(state, compat, importDebounceMillis = 50) { _, failure -> failures += failure }
            }
            val ids = (1..70).map { "${8_000 + it}" }
            val first = sync()
            ids.forEachIndexed { i, id -> openInFutacha(state, id, SingleMode.FIXTURE_NOW_MILLIS - 10_000 + i) }
            waitUntil("all copied") { compat.threads().containsAll(ids) }
            val rows = state.history.first()
            assertEquals(ids.toSet(), rows.map { it.threadId }.toSet())
            for (row in rows) {
                dismissHistoryEntry(state, autoSavedThreadRepository = null, compatibilityStore = compat, entry = row)
            }
            waitUntil("all deleted in both") { compat.threads().none { it in ids } && state.threads().none { it in ids } }
            // The first 70 while nothing listens, with visits before the deletions (a clock set back).
            first.cancelAndJoin()
            for (row in rows) {
                val entry = row.copy(lastVisitedEpochMillis = SingleMode.FIXTURE_NOW_MILLIS - 60_000)
                assertEquals(
                    com.valoser.futacha.shared.state.HistoryOpenOutcome.Saved,
                    state.prependOrReplaceHistoryEntry(entry, state.askHistoryOpen(entry.threadId, entry.boardId, entry.boardUrl)),
                )
            }
            val second = sync()
            try {
                waitUntil("all back in the compatibility history") { compat.threads().containsAll(ids) }
            } finally {
                second.cancel()
            }
            assertTrue(failures.isEmpty(), failures.toString())
        }
    }

    /**
     * A deletion in としあき(仮) and a reopening in an AppState mode at the same millisecond: the open asked after the
     * deletion wins in both stores, whichever copy runs first (the visit is not newer than the deletion).
     */
    @Test fun aDeletionAndAReopenAtTheSameTimeEndTheSameInBoth() = withSync { compat, state, failures ->
        openInFutacha(state, "910", SingleMode.FIXTURE_NOW_MILLIS - 1_000)
        waitUntil("copied") { "910" in compat.threads() }
        val _ = dismissHistoryEntry(state, autoSavedThreadRepository = null, compatibilityStore = compat, entry = state.history.first().single()) // reason: the stores are checked
        // The other store deletes at its own clock (FIXTURE_NOW_MILLIS); the reopening's visit is that same time.
        openInFutacha(state, "910", SingleMode.FIXTURE_NOW_MILLIS)
        waitUntil("back in both") { "910" in state.threads() && "910" in compat.threads() }
        delay(300)
        assertTrue("910" in state.threads() && "910" in compat.threads(), "settled apart")
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test fun aThreadOpenedAgainInToshiakiComesBackInTheAppStateModesEvenWithAClockSetBack() = withSync { compat, state, _ ->
        openInFutacha(state, "600", now)
        waitUntil("copied") { "600" in compat.threads() }
        val _ = dismissHistoryEntry(state, autoSavedThreadRepository = null, compatibilityStore = compat, entry = state.history.first().single()) // reason: the stores are checked
        val old = visit("600", now - 60_000)
        // What ToshiakiApp does before recordHistoryVisit.
        state.forgetHistoryTombstonesNow(mergeCompatibilityHistory(emptyList(), listOf(old), state.boards.first()))
        compat.recordHistoryVisit(old)
        waitUntil("back in the AppState history") { "600" in state.threads() }
    }

    @Test fun restoredHistoryShowsInEveryModeEvenIfDeletedBefore() = withSync { compat, state, _ ->
        openInFutacha(state, "700", now)
        waitUntil("copied") { "700" in compat.threads() }
        val oldUrlForRestoredThread = compat.history.first().single().canonicalUrl
        val backup = compat.exportSettingsBackup()
        val _ = dismissHistoryEntry(state, autoSavedThreadRepository = null, compatibilityStore = compat, entry = state.history.first().single()) // reason: the stores are checked
        assertEquals(emptySet(), state.threads())
        // In としあき(仮) (no boards merged into AppState) the history still reaches it.
        withSharedBoardsRestore(
            compat, appStateStore = null, keep = { true }, historyStore = state,
            restoredHistoryUrls = { setOf(oldUrlForRestoredThread) }
        ) {
            compat.importSettingsBackup(backup, restoreUserSettings = true, restoreNgRules = false)
        }
        assertTrue("700" in compat.threads(), "restored in としあき(仮)")
        assertTrue("700" in state.threads(), "and at once in the AppState modes")
    }

    @Test fun theCopyStopsWritingOnceBothSidesAgree() = withSync { compat, state, failures ->
        openInFutacha(state, "800", now)
        compat.recordHistoryVisit(visit("801", now + 1))
        openInFutacha(state, "802", now + 2)
        waitUntil("settled") { state.threads() == setOf("800", "801", "802") && compat.threads() == setOf("800", "801", "802") }
        delay(500)
        val appStateWrites = AtomicInteger()
        val compatWrites = AtomicInteger()
        coroutineScope {
            val a = launch { state.history.drop(1).collect { appStateWrites.incrementAndGet() } }
            val c = launch { compat.history.drop(1).collect { compatWrites.incrementAndGet() } }
            delay(1_000)
            a.cancel(); c.cancel()
        }
        assertEquals(0, appStateWrites.get(), "no AppState write once agreed")
        assertEquals(0, compatWrites.get(), "no compatibility write once agreed")
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test fun toshiakisDeletionOfOneRowTakesEveryAppStateRowOfThatThread() = withStores(historyStore = historyStore()) { compat, state ->
        // The same thread under two board ids (the board's own and the address-derived one), as an old import left it.
        val url = mayUrl("900")
        state.importHistoryEntries(listOf(
            ThreadHistoryEntry("900", "b", "スレ900", "", "may", url, now, replyCount = 2),
            ThreadHistoryEntry("900", compatBoardKey("https://may.2chan.net/b/"), "スレ900", "", "may", url, now - 1, replyCount = 2)
        ))
        assertEquals(2, state.history.first().size)
        val rows = com.valoser.futacha.shared.ui.findModernHistoryEntriesFor(state.history.first(), url)
        assertEquals(2, rows.size)
        com.valoser.futacha.shared.ui.dismissHistoryEntries(state, autoSavedThreadRepository = null, compatibilityStore = compat, entries = rows)
        assertTrue(state.history.first().isEmpty(), "both rows go")
        val app = com.valoser.futacha.shared.ui.toshiaki.CompatAppSources.text()
        // One deletion uses the helper; the other (audit 2026-11-11 P2-M1) groups every AppState row of each thread in one pass.
        assertEquals(1, Regex("findModernHistoryEntriesFor\\(").findAll(app).count(), "the single-row deletion of としあき(仮)")
        assertTrue(".groupBy({ it.first }, { it.second })" in app && "found[entry.canonicalUrl].orEmpty()" in app, "the batch keeps every row of the thread")
    }
}

/**
 * 12-S3 (design part 2, 3-5): the cases above on the AppState store they always ran on (the old single preference);
 * SharedHistorySyncRoomTest runs them on the history tables.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class SharedHistorySyncTest : SharedHistorySyncCases() {
    override fun historyStore(): AppStateHistoryStore? = null

    /**
     * Killed right after one side committed a reopening (the open is saved, the copy to としあき(仮) never ran): the next
     * start's copy brings the row back there. The second AppStateStore is made over the same storage, as a new process
     * reads what the killed one wrote; nothing of the first one's memory is used. Both have the history files the app
     * always has (StorageModule gives the store a file system): the old single preference keeps no list of opens.
     */
    @Test fun aReopenCommittedJustBeforeAKillReachesToshiakiAtTheNextStart() = kotlinx.coroutines.runBlocking<Unit> {
        val root = java.nio.file.Files.createTempDirectory("futacha-history-kill").toFile()
        val storage = com.valoser.futacha.shared.state.FakePlatformStateStorage()
        val compat = com.valoser.futacha.shared.classic.androidCompatibilityStore(
            com.valoser.futacha.shared.util.JvmFileSystem(root), nowMillis = { SingleMode.FIXTURE_NOW_MILLIS },
        )
        val historyFiles = com.valoser.futacha.shared.util.JvmFileSystem(java.io.File(root, "app"))
        fun historyStore() = com.valoser.futacha.shared.state.AppStateHistoryFileStore(
            historyFiles, kotlinx.serialization.json.Json { ignoreUnknownKeys = true }, "kill-test",
        )
        val failures = CopyOnWriteArrayList<Throwable>()
        try {
            compat.initialize()
            compat.importModernBoards(SingleMode.boards.filter { SharedKeys.board(it).isOfficial })
            val first = AppStateStore(storage, historyStore())
            first.setBoards(SingleMode.boards)
            coroutineScope {
                val sync = launch(Dispatchers.Default) {
                    synchronizeSharedHistory(first, compat, importDebounceMillis = 50) { _, failure -> failures += failure }
                }
                openInFutacha(first, "920", SingleMode.FIXTURE_NOW_MILLIS - 1_000)
                waitUntil("copied") { "920" in compat.threads() }
                dismissHistoryEntry(first, autoSavedThreadRepository = null, compatibilityStore = compat, entry = first.history.first().single())
                waitUntil("deleted in both") { "920" !in compat.threads() && "920" !in first.threads() }
                sync.cancelAndJoin()
            }
            val row = first.readHistory().ifEmpty { null }
            assertEquals(null, row)
            // The reopening is committed (with a visit before the deletion: a clock set back), and the process dies before
            // any copy runs.
            openInFutacha(first, "920", SingleMode.FIXTURE_NOW_MILLIS - 60_000)
            assertTrue("920" in first.threads())
            assertTrue("920" !in compat.threads())
            first.close()
            val next = AppStateStore(storage, historyStore())
            try {
                assertTrue("920" in next.threads(), "the reopening was not kept")
                coroutineScope {
                    val sync = launch(Dispatchers.Default) {
                        synchronizeSharedHistory(next, compat, importDebounceMillis = 50) { _, failure -> failures += failure }
                    }
                    try {
                        waitUntil("back in the compatibility history after the restart") { "920" in compat.threads() }
                    } finally {
                        sync.cancel()
                    }
                }
            } finally {
                next.close()
            }
            assertTrue(failures.isEmpty(), failures.toString())
        } finally {
            compat.close()
            root.deleteRecursively()
        }
    }

    @Test fun onePassOverTwentyThousandRowsIsQuick() {
        val boards = SingleMode.boards
        val modern = (1..20_000).map { i ->
            ThreadHistoryEntry(
                threadId = "${1_000_000 + i}", boardId = "b", title = "スレ$i", titleImageUrl = "", boardName = "may",
                boardUrl = "https://may.2chan.net/b/res/${1_000_000 + i}.htm", lastVisitedEpochMillis = i.toLong(), replyCount = 5
            )
        }
        val compat = (1..200).map { i -> visit("${2_000_000 + i}", i.toLong()) }
        val keys = setOf(compatBoardKey("https://may.2chan.net/b/"))
        repeat(2) { // the first round warms the JIT
            val started = System.nanoTime()
            modernHistorySharedMetadata(modern)
            classicHistorySharedMetadata(compat)
            val merged = mergeCompatibilityHistory(modern, compat, boards)
            planModernHistoryImport(merged, compat, keys, { null }, historyLimit = 200, retain = { it.sortedByDescending(ClassicHistoryEntry::lastVisitedEpochMillis).take(200) })
            val millis = (System.nanoTime() - started) / 1_000_000
            assertEquals(20_200, merged.size)
            if (it == 1) assertTrue(millis < 3_000, "one pass took $millis ms")
        }
    }

    @Test fun everyOsRunsTheOneCopyAndTheOldOneWayImportsAreGone() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "shared/src").isDirectory }
        fun source(path: String) = File(root, path).readText()
        val bridge = source("shared/src/main/kotlin/state/shareddata/ProfileDataBridge.kt")
        assertTrue("synchronizeSharedHistory" in bridge && "mergeCompatibilityHistory" !in bridge, "Android: the one copy")
        val activity = source("app-android/src/main/java/com/valoser/futacha/MainActivity.kt")
        assertEquals(1, Regex("importModernHistory\\(").findAll(activity).count(), "Android: only the switch imports")
    }
}
