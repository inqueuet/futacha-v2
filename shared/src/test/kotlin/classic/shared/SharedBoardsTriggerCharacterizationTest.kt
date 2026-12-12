package com.valoser.futacha.shared.classic.shared

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.state.shareddata.bridgeProfileBoardsAndHistory
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.classic.shared.SingleMode.img
import com.valoser.futacha.shared.classic.shared.SingleMode.may
import com.valoser.futacha.shared.classic.shared.SingleMode.tutorial
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import com.valoser.futacha.shared.state.shareddata.withSharedBoardsRestore

/**
 * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §8-2): what today's synchronization does on the triggers the one-table store
 * must keep, fixed on today's code first. The board order and names follow the mode in use, not the store written: a
 * write to the other mode's list does not run a pass, and the next pass of the mode in use decides. Cases from the
 * design audit (B1, S1): one board imported into the store from an AppState mode, a settings backup restored in an
 * AppState mode, a pin written to the AppState list in としあき(仮), a deletion just before a mode switch, and a stale
 * copy of a deleted board written back.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class SharedBoardsTriggerCharacterizationTest {
    private val jun = BoardSummary("jun", "jun", "", "https://jun.2chan.net/jun/futaba.php", "")
    private val junCanonical = canonicalizeBoardUrl("https://jun.2chan.net/jun/")!!
    private val mayKey = SharedKeys.board(may).compatBoardKey!!
    private val imgKey = SharedKeys.board(img).compatBoardKey!!
    private val junKey = compatBoardKey(junCanonical)
    private val mayCanonical = SharedKeys.board(may).canonicalBoardUrl!!
    private val imgCanonical = SharedKeys.board(img).canonicalBoardUrl!!

    private fun app(board: BoardSummary, name: String = board.name) = "${board.id}|$name|${board.url}" + if (board.pinned) "|pinned" else ""
    private fun store(key: String, name: String, canonical: String) = "$key|$name|$canonical"
    private val mayStore = store(mayKey, may.name, mayCanonical)
    private val imgStore = store(imgKey, img.name, imgCanonical)
    private val junStore = store(junKey, jun.name, junCanonical)
    // importModernBoards keeps the address it was given as the original URL, which the pass gives the AppState.
    private val junFromStore = "$junKey|${jun.name}|${jun.url}"

    private data class Lists(val appState: List<String>, val compat: List<String>)
    private val start = Lists(listOf(app(may), app(img), app(tutorial)), listOf(mayStore, imgStore))

    /** ふたばー風 registers a board before writing a tab under it; the AppState list lacks it (a race, an import). */
    @Test fun oneBoardImportedIntoTheStoreInAnAppStateModeIsAppendedByItsNextPass() = withStores { state, compat ->
        settle(state, compat)
        compat.importModernBoards(listOf(jun))
        // importModernBoards gives it sort_order 0 (its index in the list given), as may has; the store orders equal
        // sort_orders by key.
        assertEquals(Lists(start.appState, listOf(mayStore, junStore, imgStore)), lists(state, compat),
            "before a pass: the store's list alone has it, at the position importModernBoards gives")
        runSync(ExperienceProfile.FUTABER, state, compat) { false }
        assertEquals(Lists(start.appState + junFromStore, listOf(mayStore, imgStore, junStore)), lists(state, compat),
            "the pass of the mode in use appends it to the AppState list and orders the store by the AppState list")
    }

    /** A settings backup restored in ふたちゃ: new boards are appended; the AppState names and order stay and win. */
    @Test fun aSettingsBackupRestoredInAnAppStateModeKeepsTheAppStateOrderAndNames() = withStores { state, compat ->
        settle(state, compat)
        val backup = compat.exportSettingsBackup()
        compat.importModernBoards(listOf(jun))
        state.updateBoards { listOf(it[1].copy(name = "画像"), it[0]) + it.drop(2) + jun }
        runSync(ExperienceProfile.FUTACHA, state, compat) { false }
        val before = Lists(listOf(app(img, "画像"), app(may), app(tutorial), app(jun)),
            listOf(store(imgKey, "画像", imgCanonical), mayStore, junStore))
        assertEquals(before, lists(state, compat), "before the restore")
        withSharedBoardsRestore(compat, state, keep = { _: Unit -> true }) {
            compat.importSettingsBackup(backup, restoreUserSettings = true, restoreNgRules = false)
            Unit
        }
        runSync(ExperienceProfile.FUTACHA, state, compat) { false }
        assertEquals(before, lists(state, compat), "after the restore and the next pass")
    }

    /** としあき(仮) pins a board in the AppState list; no pass runs on that, and the next pass keeps the pin. */
    @Test fun aPinWrittenToTheAppStateListInToshiakiStays() = withStores { state, compat ->
        settle(state, compat)
        runSync(ExperienceProfile.TOSHIAKI_COMPAT, state, compat) { false }
        state.updateBoards { current -> current.map { if (it.id == img.id) it.copy(pinned = true) else it } }
        runSync(ExperienceProfile.TOSHIAKI_COMPAT, state, compat) { false }
        assertEquals(Lists(listOf(app(may), app(img.copy(pinned = true)), app(tutorial)), start.compat), lists(state, compat))
    }

    /** A board deleted in ふたちゃ's list with no pass after it (the app closed, or a switch at once): the next mode takes it. */
    @Test fun aDeletionJustBeforeASwitchIsTakenByTheNextModesPass() = withStores { state, compat ->
        settle(state, compat)
        state.updateBoards { current -> current.filterNot { it.id == img.id } }
        runSync(ExperienceProfile.TOSHIAKI_COMPAT, state, compat) { false }
        assertEquals(Lists(listOf(app(may), app(tutorial)), listOf(mayStore)), lists(state, compat))
    }

    /** A stale copy of a deleted board written back into the store is deleted again (the tombstone). */
    @Test fun aStaleCopyOfADeletedBoardIsDeletedAgain() = withStores { state, compat ->
        settle(state, compat)
        state.updateBoards { current -> current.filterNot { it.id == img.id } }
        runSync(ExperienceProfile.FUTACHA, state, compat) { false }
        compat.importModernBoards(listOf(img))
        runSync(ExperienceProfile.FUTACHA, state, compat) { false }
        assertEquals(Lists(listOf(app(may), app(tutorial)), listOf(mayStore)), lists(state, compat))
        runSync(ExperienceProfile.TOSHIAKI_COMPAT, state, compat) { false }
        assertEquals(Lists(listOf(app(may), app(tutorial)), listOf(mayStore)), lists(state, compat))
    }

    /**
     * A pass whose AppState write fails (here: adding the store's own board would take the AppState list past its
     * 20,000 cap) leaves the person's own write in place; nothing of the pass reaches the AppState list. The AppState
     * store tells the person through lastStorageError (its own writes' channel). The pass itself stops there and logs
     * it through onFailure (only a log line): it no longer goes on to write its record as if the boards were synced,
     * which would have made the next pass take the store's board for one the person deleted.
     */
    @Test fun aFailedPassKeepsThePersonsWriteAndTellsTheFailure() = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-s6-cap").toFile()
        val state = AppStateStore(FakePlatformStateStorage())
        val compat = androidCompatibilityStore(JvmFileSystem(root))
        try {
            compat.initialize()
            val full = List(com.valoser.futacha.shared.model.MAX_REGISTERED_BOARDS) { index ->
                BoardSummary("x$index", "x$index", "", "https://www.example.com/x$index/futaba.php", "")
            }
            state.setBoards(full)
            compat.importModernBoards(listOf(jun))
            val failures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
            val sync = launch(Dispatchers.Default) {
                bridgeProfileBoardsAndHistory(state, compat, true) { _, failure -> failures += failure }
            }
            withTimeoutOrNull(5_000) { while (state.lastStorageError.value == null) delay(20) }
            state.updateBoards { current -> listOf(current[1], current[0]) + current.drop(2) }
            val reordered = withTimeoutOrNull(5_000) {
                while (state.boards.first().take(2).map { it.id } != listOf("x1", "x0")) delay(20)
                delay(300)
                true
            }
            sync.cancelAndJoin()
            assertEquals(true, reordered, "the reorder stays")
            val boards = state.boards.first()
            assertEquals(full.size, boards.size, "nothing of the failed pass is added")
            assertTrue(boards.none { it.url.contains("jun.2chan.net") })
            assertEquals("updateBoards", state.lastStorageError.value?.operation, "the failure is told")
            assertTrue(failures.isNotEmpty(), "the pass stopped and logged it")
            assertTrue(
                failures.all { it is IllegalStateException && it.message.orEmpty().startsWith("the board list was not saved") },
                "only the unsaved board list stopped it: $failures"
            )
            assertTrue(compat.boards.first().any { it.canonicalUrl.contains("jun.2chan.net") }, "the store's own board is not taken away")
        } finally {
            state.close()
            root.deleteRecursively()
        }
    }

    private suspend fun lists(state: AppStateStore, compat: AndroidCompatibilityStore) = Lists(
        state.boards.first().map { app(it) },
        compat.boards.first().sortedBy(ClassicBoard::sortOrder).map { store(it.key, it.name, it.canonicalUrl) }
    )

    private suspend fun CoroutineScope.settle(state: AppStateStore, compat: AndroidCompatibilityStore) {
        state.setBoards(listOf(may, img, tutorial))
        // A real end condition, so it waits for it (returning as soon as it holds), not for the fixed window the
        // "run for a while" passes use: under a full gate's load the first pass took longer than that window.
        runSync(ExperienceProfile.FUTACHA, state, compat, settleMillis = SETTLE_LIMIT_MILLIS) { lists(state, compat) == start }
        assertEquals(start, lists(state, compat), "the start")
    }

    private fun withStores(block: suspend CoroutineScope.(AppStateStore, AndroidCompatibilityStore) -> Unit) = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-s6-triggers").toFile()
        val state = AppStateStore(FakePlatformStateStorage())
        val compat = androidCompatibilityStore(JvmFileSystem(root))
        try {
            compat.initialize()
            block(state, compat)
        } finally {
            state.close()
            root.deleteRecursively()
        }
    }

    /** As SharedBoardsModesCharacterizationTest.runSync: [profile]'s bridge until [done], or for [settleMillis]. */
    private suspend fun CoroutineScope.runSync(
        profile: ExperienceProfile,
        state: AppStateStore,
        compat: AndroidCompatibilityStore,
        settleMillis: Long = 600,
        done: suspend () -> Boolean
    ): Boolean {
        val failures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val sync = launch(Dispatchers.Default) {
            bridgeProfileBoardsAndHistory(state, compat, profile.usesAppStateData) { _, failure -> failures += failure }
        }
        val reached = withTimeoutOrNull(settleMillis) {
            while (!done()) delay(20)
            delay(100)
            true
        } ?: false
        sync.cancelAndJoin()
        assertTrue(failures.isEmpty(), "$profile: the synchronization failed: $failures")
        return reached
    }
}

/** A pass that waits for a real end condition returns as soon as it holds; this only bounds a pass that never gets
 * there (the fixed window of the "run for a while" passes was too short under a full gate's load). */
private const val SETTLE_LIMIT_MILLIS = 15_000L
