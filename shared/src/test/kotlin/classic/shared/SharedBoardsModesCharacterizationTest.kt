package com.valoser.futacha.shared.classic.shared

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicBuildDraft
import com.valoser.futacha.shared.classic.ClassicCatalogLayout
import com.valoser.futacha.shared.classic.ClassicCatalogPreference
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.state.shareddata.bridgeProfileBoardsAndHistory
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.classic.classicNgRuleId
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

/**
 * 12-S6 (docs/archive/v2-phase12-design-2.md §7-3): today's board behaviour, fixed before the boards move to one table.
 *
 * The four modes read two lists: ふたちゃ・ふたばー風・ふたったー風 the AppState boards (`boards_json`), としあき(仮) the
 * compatibility store's `compat_board`; [bridgeProfileBoardsAndHistory] (SharedBoards.kt) keeps them one list. Each case
 * starts from the lists after one pass (AppState: may, img and the bundled tutorial, which the Android store cannot hold;
 * the store: may, img), makes one change in one mode's own list (an addition, a deletion, a reorder, a rename), runs that
 * mode's pass, and then the pass of every mode in turn (switching through all four), and fixes both lists - the board
 * set, the order and the names every mode shows - after each.
 *
 * The second part fixes what goes when a board is deleted in each mode: its tabs, their reply drafts, its new-thread
 * draft, its compatibility history, its catalog setting and its board NG rule.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)open 
class SharedBoardsModesCharacterizationTest {
    private enum class Change { ADD, DELETE, REORDER, RENAME }

    private val jun = BoardSummary("jun", "jun", "", "https://jun.2chan.net/jun/futaba.php", "")
    private val junCanonical = canonicalizeBoardUrl("https://jun.2chan.net/jun/")!!
    private val mayKey = SharedKeys.board(may).compatBoardKey!!
    private val imgKey = SharedKeys.board(img).compatBoardKey!!
    private val junKey = compatBoardKey(junCanonical)
    private val mayCanonical = SharedKeys.board(may).canonicalBoardUrl!!
    private val imgCanonical = SharedKeys.board(img).canonicalBoardUrl!!

    // An AppState board as "id|name|url"; a store board as "key|name|canonical url", in the store's order.
    private fun app(board: BoardSummary, name: String = board.name) = "${board.id}|$name|${board.url}"
    private fun store(key: String, name: String, canonical: String) = "$key|$name|$canonical"
    private val mayStore = store(mayKey, may.name, mayCanonical)
    private val imgStore = store(imgKey, img.name, imgCanonical)
    private val junStore = store(junKey, jun.name, junCanonical)
    // A board added in としあき(仮) reaches the AppState as the store's board (ClassicBoard.toBoardSummary): its key as id.
    private val junFromStore = "$junKey|${jun.name}|https://jun.2chan.net/jun/"

    private data class Lists(val appState: List<String>, val compat: List<String>)

    private val start = Lists(listOf(app(may), app(img), app(tutorial)), listOf(mayStore, imgStore))

    private fun expected(profile: ExperienceProfile, change: Change): Lists = when (change) {
        Change.ADD -> if (profile.usesAppStateData) {
            Lists(start.appState + app(jun), listOf(mayStore, imgStore, junStore))
        } else {
            Lists(start.appState + junFromStore, listOf(mayStore, imgStore, junStore))
        }
        Change.DELETE -> Lists(listOf(app(may), app(tutorial)), listOf(mayStore))
        Change.REORDER -> Lists(listOf(app(img), app(may), app(tutorial)), listOf(imgStore, mayStore))
        Change.RENAME -> Lists(
            listOf(app(may), app(img, "画像"), app(tutorial)),
            listOf(mayStore, store(imgKey, "画像", imgCanonical))
        )
    }

    @Test fun futachaAdds() = change(ExperienceProfile.FUTACHA, Change.ADD)
    @Test fun futachaDeletes() = change(ExperienceProfile.FUTACHA, Change.DELETE)
    @Test fun futachaReorders() = change(ExperienceProfile.FUTACHA, Change.REORDER)
    @Test fun futachaRenames() = change(ExperienceProfile.FUTACHA, Change.RENAME)
    @Test fun toshiakiAdds() = change(ExperienceProfile.TOSHIAKI_COMPAT, Change.ADD)
    @Test fun toshiakiDeletes() = change(ExperienceProfile.TOSHIAKI_COMPAT, Change.DELETE)
    @Test fun toshiakiReorders() = change(ExperienceProfile.TOSHIAKI_COMPAT, Change.REORDER)
    @Test fun toshiakiRenames() = change(ExperienceProfile.TOSHIAKI_COMPAT, Change.RENAME)
    @Test fun futaberAdds() = change(ExperienceProfile.FUTABER, Change.ADD)
    @Test fun futaberDeletes() = change(ExperienceProfile.FUTABER, Change.DELETE)
    @Test fun futaberReorders() = change(ExperienceProfile.FUTABER, Change.REORDER)
    @Test fun futaberRenames() = change(ExperienceProfile.FUTABER, Change.RENAME)
    @Test fun ftutterAdds() = change(ExperienceProfile.FTUTTER, Change.ADD)
    @Test fun ftutterDeletes() = change(ExperienceProfile.FTUTTER, Change.DELETE)
    @Test fun ftutterReorders() = change(ExperienceProfile.FTUTTER, Change.REORDER)
    @Test fun ftutterRenames() = change(ExperienceProfile.FTUTTER, Change.RENAME)

    @Test fun futachaDeletionTakes() = deletion(ExperienceProfile.FUTACHA)
    @Test fun toshiakiDeletionTakes() = deletion(ExperienceProfile.TOSHIAKI_COMPAT)
    @Test fun futaberDeletionTakes() = deletion(ExperienceProfile.FUTABER)
    @Test fun ftutterDeletionTakes() = deletion(ExperienceProfile.FTUTTER)

    private fun change(profile: ExperienceProfile, change: Change) = withStores { state, compat ->
        settle(state, compat)
        when (change) {
            Change.ADD -> if (profile.usesAppStateData) {
                state.updateBoards { it + jun }
            } else {
                compat.upsertBoard(ClassicBoard(junKey, jun.name, junCanonical, "https://jun.2chan.net/jun/", compat.boards.first().size))
            }
            Change.DELETE -> if (profile.usesAppStateData) {
                state.updateBoards { current -> current.filterNot { it.id == img.id } }
            } else {
                compat.deleteBoard(imgKey)
            }
            Change.REORDER -> if (profile.usesAppStateData) {
                state.updateBoards { current -> listOf(current[1], current[0]) + current.drop(2) }
            } else {
                compat.reorderBoards(listOf(imgKey, mayKey))
            }
            Change.RENAME -> if (profile.usesAppStateData) {
                state.updateBoards { current -> current.map { if (it.id == img.id) it.copy(name = "画像") else it } }
            } else {
                compat.upsertBoard(compat.boards.first().single { it.key == imgKey }.copy(name = "画像"))
            }
        }
        val wanted = expected(profile, change)
        runSync(profile, state, compat, settleMillis = SETTLE_LIMIT_MILLIS) { lists(state, compat) == wanted }
        assertEquals(wanted, lists(state, compat), "$profile/$change: the lists after the mode's pass")
        // Then every mode in turn (a switch through all four): nothing moves.
        for (next in ExperienceProfile.entries) {
            runSync(next, state, compat, settleMillis = 150) { false }
            assertEquals(wanted, lists(state, compat), "$profile/$change: the lists after $next's pass")
        }
    }

    /**
     * img holds a tab (with its compatibility history and a reply draft), a new-thread draft, a catalog setting and a
     * board NG rule; may holds the same, which stays. img is deleted in [profile]'s own list.
     */
    private fun deletion(profile: ExperienceProfile) = withStores { state, compat ->
        settle(state, compat)
        for (board in listOf(img, may)) seedUnder(compat, board)
        assertEquals(setOf("tab", "reply draft", "new-thread draft", "history", "catalog setting", "NG rule"), what(compat, img))
        if (profile.usesAppStateData) {
            state.updateBoards { current -> current.filterNot { it.id == img.id } }
        } else {
            compat.deleteBoard(imgKey)
        }
        runSync(profile, state, compat, settleMillis = SETTLE_LIMIT_MILLIS) { imgKey !in compat.boards.first().map { it.key } && state.boards.first().none { it.id == img.id } }
        assertEquals(emptySet(), what(compat, img), "$profile: everything under the deleted board goes")
        assertEquals(setOf("tab", "reply draft", "new-thread draft", "history", "catalog setting", "NG rule"), what(compat, may), "$profile: the other board keeps its own")
        assertEquals(Lists(listOf(app(may), app(tutorial)), listOf(mayStore)), lists(state, compat))
    }

    private suspend fun seedUnder(compat: AndroidCompatibilityStore, board: BoardSummary) {
        val key = SharedKeys.board(board).compatBoardKey!!
        val tab = SingleMode.tab(board, "300", insertedAt = 10)
        val history = ClassicHistoryEntry(
            tab.canonicalUrl, tab.canonicalUrl, key, board.name, "300", "スレ300",
            contentUpdatedAtEpochMillis = 10, lastVisitedEpochMillis = 10
        )
        compat.openTab(tab, history)
        compat.saveDraft(ClassicReplyDraft(tab.key, comment = "返信の下書き", updatedAtEpochMillis = 20))
        compat.saveBuildDraft(ClassicBuildDraft(key, comment = "スレ立ての下書き", updatedAtEpochMillis = 30))
        compat.saveCatalogPreference(ClassicCatalogPreference(key, layout = ClassicCatalogLayout.LIST))
        compat.upsertNgRule(ClassicNgRule(classicNgRuleId(ClassicNgKind.CATALOG_WORD, key, "荒らし"), ClassicNgKind.CATALOG_WORD, key, "荒らし", 40))
    }

    private suspend fun what(compat: AndroidCompatibilityStore, board: BoardSummary): Set<String> = buildSet {
        val key = SharedKeys.board(board).compatBoardKey!!
        val tabs = compat.tabs.first().filter { it.boardKey == key }
        if (tabs.isNotEmpty()) add("tab")
        val tabKey = SingleMode.tab(board, "300", insertedAt = 10).key
        if (compat.loadDraft(tabKey) != null) add("reply draft")
        if (compat.loadBuildDraft(key) != null) add("new-thread draft")
        if (compat.history.first().any { it.boardKey == key }) add("history")
        if (compat.loadCatalogPreference(key).layout == ClassicCatalogLayout.LIST) add("catalog setting")
        if (compat.ngRules.first().any { it.scopeKey == key }) add("NG rule")
    }

    private suspend fun lists(state: AppStateStore, compat: AndroidCompatibilityStore) = Lists(
        state.boards.first().map(::app),
        compat.boards.first().sortedBy(ClassicBoard::sortOrder).map { store(it.key, it.name, it.canonicalUrl) }
    )

    /** The start: what one ふたちゃ pass leaves from the AppState boards on a fresh store. */
    private suspend fun CoroutineScope.settle(state: AppStateStore, compat: AndroidCompatibilityStore) {
        state.setBoards(listOf(may, img, tutorial))
        runSync(ExperienceProfile.FUTACHA, state, compat, settleMillis = SETTLE_LIMIT_MILLIS) { lists(state, compat) == start }
        assertEquals(start, lists(state, compat), "the start")
    }

    private fun withStores(block: suspend CoroutineScope.(AppStateStore, AndroidCompatibilityStore) -> Unit) = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-s6-boards").toFile()
        var routed: AndroidCompatibilityStore? = null
        val state = BoardRouteForTest.appStateStore { checkNotNull(routed) }
        val compat = androidCompatibilityStore(JvmFileSystem(root))
        try {
            compat.initialize()
            routed = compat
            BoardRouteForTest.started(state, compat)
            block(state, compat)
        } finally {
            state.close()
            root.deleteRecursively()
        }
    }

    /** As SharedRestoredBoardsTest.runSync: [profile]'s pass until [done], or for [settleMillis]. */
    private suspend fun CoroutineScope.runSync(
        profile: ExperienceProfile,
        state: AppStateStore,
        compat: AndroidCompatibilityStore,
        settleMillis: Long = 3_000,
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
