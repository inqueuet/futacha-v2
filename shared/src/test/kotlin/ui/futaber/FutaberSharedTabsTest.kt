package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import com.valoser.futacha.shared.classic.CLASSIC_SHARED_TAB_LIMIT_KEY
import com.valoser.futacha.shared.classic.ClassicSharedTabView
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.state.shareddata.runSharedDataMigrations
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys
import com.valoser.futacha.shared.classic.futaber.FUTABER_TAB_PROFILE
import com.valoser.futacha.shared.classic.futaber.futaberConsumedTabs
import com.valoser.futacha.shared.classic.futaber.FutaberTabKey
import com.valoser.futacha.shared.classic.futaber.futaberShownReplyCount

/**
 * Plan B8a: ふたばー風's strip is a view of the shared tabs (its marks, then the other modes' tabs, then the old row's
 * threads with no shared place); its old row `compat.futaber.tabs` is taken in once by the stage `tabs-futaber-v1`.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class FutaberSharedTabsTest {
    private val may = BoardSummary("may-b", "二次元裏", "", "https://may.2chan.net/b/futaba.php", "")
    private val tutorial = BoardSummary("t", "チュートリアル", "", "https://www.example.com/t/futaba.php", "")
    private val boards = listOf(may, tutorial)
    private val boardKey = compatBoardKey("https://may.2chan.net/b/")
    private fun url(id: String) = "https://may.2chan.net/b/res/$id.htm"
    private fun key(id: String) = FutaberTabKey("may-b", id)
    private fun tab(id: String, insertedAt: Long, replies: Int = 0, favorite: Boolean = false) =
        ClassicTab(compatTabKey(url(id)), url(id), url(id), boardKey, "二次元裏", id, "題$id", replyCount = replies,
            insertedAtEpochMillis = insertedAt, contentUpdatedAtEpochMillis = insertedAt, favorite = favorite)
    private fun entry(id: String, title: String, posts: Int) = ThreadHistoryEntry(
        threadId = id, boardId = "may-b", title = title, titleImageUrl = "", boardName = "二次元裏",
        boardUrl = url(id), lastVisitedEpochMillis = 1, replyCount = posts
    )

    private fun withStores(block: suspend (AndroidCompatibilityStore, AppStateStore) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("futaber-shared-tabs").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root), nowMillis = { 1_000_000L }) // the closes use made-up times (2_000L)
        val state = AppStateStore(FakePlatformStateStorage())
        try {
            store.initialize()
            store.importModernBoards(listOf(may))
            state.setBoards(boards)
            block(store, state)
        } finally { store.close(); root.deleteRecursively() }
    }

    private class Row(var keys: List<FutaberTabKey> = emptyList(), var refusing: Boolean = false)

    private fun writer(store: AndroidCompatibilityStore, row: Row, notices: MutableList<String> = mutableListOf(), now: () -> Long = { 1_000L }) =
        FutaberStoreTabWriter(store, { boards }, { emptyList() }, { transform -> val next = transform(row.keys); if (!row.refusing) row.keys = next; !row.refusing }, { notices += it }, now)

    @Test fun theStripShowsItsMarksThenTheOtherModesTabsOldestFirstThenTheOldRow() {
        val shared = listOf(tab("1", 1), tab("2", 2), tab("3", 3), tab("4", 4))
        val views = listOf(
            ClassicSharedTabView(compatTabKey(url("3")), FUTABER_TAB_PROFILE, 0, 1),
            ClassicSharedTabView(compatTabKey(url("1")), FUTABER_TAB_PROFILE, 1, 1),
            ClassicSharedTabView(compatTabKey(url("4")), "ftutter", 0, 1)
        )
        val row = listOf(FutaberTabKey("t", "9"), key("1"), key("8"), key("7"))
        val snapshot = futaberTabSnapshot(shared, views, row, consumed = setOf(compatTabKey(url("7"))), boards)
        assertEquals(
            listOf(key("3"), key("1"), key("2"), key("4"), FutaberTabKey("t", "9"), key("8")), snapshot.keys,
            "Q1: the other modes' tabs show; a thread taken in and closed since (7) does not come back"
        )
        assertEquals(setOf(key("1"), key("2"), key("3"), key("4")), snapshot.shared.keys)
    }

    /** Audit F1: a tab whose thread has no history row is shown from the shared tab (replies + 1 = posts). */
    @Test fun aTabWithoutAHistoryRowShowsFromTheSharedTab() {
        val views = futaberTabViews(listOf(key("1"), key("2")), listOf(entry("1", "一", 6)), shared = mapOf(key("2") to tab("2", 1, replies = 4)))
        assertEquals(listOf("一", "題2"), views.map { it.title })
        assertEquals(listOf(6, 5), views.map { it.replyCount })
        assertEquals(4, futaberShownReplyCount(views[1].replyCount))
    }

    @Test fun theStageTakesTheOldRowInOnceAndAClosedTabDoesNotComeBack() = withStores { store, state ->
        store.savePreference(FutaberPreferenceKeys.TABS, futaberTabsToStore(listOf(key("1"), FutaberTabKey("t", "9"), key("2")), boards))
        runSharedDataMigrations(state, store)
        assertEquals(listOf(url("1"), url("2")), store.tabs.first().sortedBy { it.threadNo }.map { it.canonicalUrl })
        assertEquals(listOf(compatTabKey(url("1")), compatTabKey(url("2"))), store.loadTabViews(FUTABER_TAB_PROFILE).map { it.tabKey })
        assertEquals(setOf(compatTabKey(url("1")), compatTabKey(url("2"))), futaberConsumedTabs(store.loadSharedData()))
        store.closeTabs(setOf(compatTabKey(url("1"))), 2_000L, closedBy = FUTABER_TAB_PROFILE)
        store.savePreference(FutaberPreferenceKeys.TABS, futaberTabsToStore(listOf(key("1"), FutaberTabKey("t", "9"), key("2"), key("3")), boards))
        runSharedDataMigrations(state, store)
        assertEquals(setOf("2", "3"), store.tabs.first().mapTo(HashSet()) { it.threadNo }, "only the new row key is taken in")
    }

    @Test fun manyOldTabsRaiseTheSharedLimitSoNoneIsTrimmed() = withStores { store, state ->
        store.savePreference(FutaberPreferenceKeys.TABS, futaberTabsToStore((1..250).map { key("$it") }, boards))
        runSharedDataMigrations(state, store)
        assertEquals("250", store.loadPreference(CLASSIC_SHARED_TAB_LIMIT_KEY))
        assertEquals(250, store.tabs.first().size)
    }

    /** Q3b: the 51st tab is added (this mode has no cap of its own any more). */
    @Test fun addingASharedTabMarksItAndTheFiftyFirstIsTaken() = withStores { store, _ ->
        val row = Row()
        val w = writer(store, row)
        var strip = emptyList<FutaberTabKey>()
        (1..51).forEach { id ->
            w.apply(strip, futaberToggleTab(strip, key("$id")))
            strip = futaberStoreTabSnapshot(store, boards, emptySet()).keys
        }
        assertEquals((1..51).map { key("$it") }, strip)
        assertEquals(51, store.loadTabViews(FUTABER_TAB_PROFILE).size)
        assertTrue(row.keys.isEmpty(), "a shared tab is not written to the old row")
    }

    @Test fun closingAnotherModesTabClosesItEverywhereAndRestoreBringsItBack() = withStores { store, _ ->
        store.openTab(tab("5", 5))
        val w = writer(store, Row())
        val strip = futaberStoreTabSnapshot(store, boards, emptySet()).keys
        assertEquals(listOf(key("5")), strip)
        w.apply(strip, emptyList())
        assertTrue(store.tabs.first().isEmpty())
        assertEquals(1, w.restorableCount())
        assertEquals(key("5"), w.restore())
        assertEquals(listOf("5"), store.tabs.first().map { it.threadNo })
        assertEquals(0, w.restorableCount())
    }

    @Test fun aThreadWithNoSharedPlaceStaysInTheRowAndComesBackAtItsPlace() = withStores { store, _ ->
        val other = FutaberTabKey("t", "9")
        val row = Row(listOf(FutaberTabKey("t", "8"), other))
        val w = writer(store, row)
        w.apply(row.keys, listOf(FutaberTabKey("t", "8")))
        assertEquals(listOf(FutaberTabKey("t", "8")), row.keys)
        assertEquals(other, w.restore())
        assertEquals(listOf(FutaberTabKey("t", "8"), other), row.keys)
        assertNull(w.restore())
    }

    /** A write the store does not take: the open tab is not "closed", and a closed one can be brought back again. */
    @Test fun aRowThatIsNotSavedChangesNeitherTheTabNorWhatCanBeBroughtBack() = withStores { store, _ ->
        val other = FutaberTabKey("t", "9")
        val row = Row(listOf(other), refusing = true)
        val w = writer(store, row)
        w.apply(row.keys, emptyList())
        assertEquals(listOf(other), row.keys)
        assertEquals(0, w.restorableCount())
        row.refusing = false
        w.apply(row.keys, emptyList())
        assertEquals(1, w.restorableCount())
        row.refusing = true
        repeat(2) { assertNull(w.restore()) }
        assertEquals(1, w.restorableCount(), "still there to bring back")
        row.refusing = false
        assertEquals(other, w.restore())
        assertEquals(listOf(other), row.keys)
        assertEquals(0, w.restorableCount())
    }

    /** The waited edit answers in every ending: changed, nothing to change, refused. */
    @Test fun aWaitedEditAnswersHoweverItEnds() = runBlocking {
        val replacing = com.valoser.futacha.shared.classic.StoredRewrite.replacing("x")
        assertEquals(true, futaberEditHolds({ _, edit, saved, _ -> val _ = edit(null); saved() }, "k") { replacing })
        assertEquals(false, futaberEditHolds({ _, edit, _, notSaved -> val _ = edit(null); notSaved() }, "k") { replacing })
        assertEquals(true, futaberEditHolds({ _, edit, _, _ -> val _ = edit(null) }, "k") { null })
    }

    /**
     * Plan B8b: nothing but this mode edits its old row now, so a row entry of a thread that gets a shared place leaves the
     * row when this mode opens or closes that tab (it would otherwise come back from the row once the tab is gone).
     */
    @Test fun aSharedTabsKeyLeavesTheOldRowWhenThisModeOpensOrClosesIt() = withStores { store, _ ->
        val row = Row(listOf(key("1"), key("2"), FutaberTabKey("t", "9")))
        val w = writer(store, row)
        w.apply(emptyList(), listOf(key("1")))
        assertEquals(listOf(key("2"), FutaberTabKey("t", "9")), row.keys, "opened as a shared tab: the row entry goes")
        store.openTab(tab("2", 2))
        w.apply(listOf(key("1"), key("2")), listOf(key("1")))
        assertEquals(listOf(FutaberTabKey("t", "9")), row.keys, "closed as a shared tab: the row entry goes too")
        assertEquals(listOf(compatTabKey(url("1"))), store.tabs.first().map { it.key })
        store.savePreference(FutaberPreferenceKeys.TABS, futaberTabsToStore(row.keys, boards))
        assertEquals(listOf(key("1"), FutaberTabKey("t", "9")), futaberStoreTabSnapshot(store, boards, emptySet()).keys)
    }

    @Test fun theStarredKeysAreTheSharedTabsWithAStar() {
        val starred = tab("1", 1, favorite = true)
        assertEquals(setOf(starred.key), futaberStarredTabKeys(listOf(starred, starred.copy(key = "other", favorite = false))))
    }

    /** Shared and unshared tabs closed in turn come back newest first, also after some were brought back. */
    @Test fun closedTabsComeBackNewestFirstWhateverWasBroughtBackBefore() = withStores { store, _ ->
        val old = FutaberTabKey("t", "9")
        val row = Row(listOf(old))
        var clock = 1_000L
        val w = writer(store, row) { clock++ }
        listOf("1", "2").forEach { store.openTab(tab(it, it.toLong())) }
        w.apply(listOf(key("1")), emptyList())
        w.apply(listOf(old), emptyList())
        w.apply(listOf(key("2")), emptyList())
        assertEquals(listOf<FutaberTabKey?>(key("2"), old, key("1"), null), (1..4).map { w.restore() })
    }

    /** The old row still names a shared tab and does not take the change: the tab stays open instead of coming back later. */
    @Test fun aSharedTabWhoseOldRowIsNotSavedStaysOpen() = withStores { store, _ ->
        store.openTab(tab("2", 2))
        val row = Row(listOf(key("2")), refusing = true)
        val w = writer(store, row)
        w.apply(listOf(key("2")), emptyList())
        assertEquals(listOf("2"), store.tabs.first().map { it.threadNo })
        assertEquals(0, w.restorableCount())
        row.refusing = false
        w.apply(listOf(key("2")), emptyList())
        assertTrue(store.tabs.first().isEmpty() && row.keys.isEmpty())
    }
}
