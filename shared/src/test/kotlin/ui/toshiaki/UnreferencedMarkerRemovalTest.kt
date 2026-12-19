package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.classicCatalogLastFetchCountPreferenceKey
import com.valoser.futacha.shared.classic.classicOwnPostPreferencePrefix
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * としあき(仮)'s own-post marks of a thread nothing references any more are removed, and only those: the store checks the
 * references in the transaction that removes (a tab closed into the history, whose history row arrived more than the screen's
 * wait later, lost its marks), and the screen keeps a candidate until the store answered (a failed removal was forgotten, and
 * the marks stayed for good).
 */
@RunWith(RobolectricTestRunner::class)
class UnreferencedMarkerRemovalTest {
    private val board = ClassicBoard("may-b", "虹裏", "https://may.2chan.net/b/", "https://may.2chan.net/b/", 0)
    private val url = "https://may.2chan.net/b/res/100.htm"
    private val tabKey = compatTabKey(url)
    private val marker = "${classicOwnPostPreferencePrefix(tabKey)}101"
    private val tab = ClassicTab(
        key = tabKey, canonicalUrl = url, originalUrl = url, boardKey = board.key, boardName = board.name, threadNo = "100",
        title = "t", insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L
    )
    private val history = ClassicHistoryEntry(
        canonicalUrl = url, originalUrl = url, boardKey = board.key, boardName = board.name, threadNo = "100", title = "t",
        contentUpdatedAtEpochMillis = 1L
    )

    private fun <T> withStore(block: suspend (AndroidCompatibilityStore) -> T): T = runBlocking {
        val directory = Files.createTempDirectory("unreferenced-markers").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(directory))
        try {
            store.initialize()
            store.upsertBoard(board)
            block(store)
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun aThreadStillReferencedKeepsItsMarksAndOneReferencedByNothingLosesThem() = withStore { store ->
        store.savePreference(marker, "1")
        // Open, closed into the undo record, in the history: each keeps the marks though the screen saw the tab go.
        store.openTab(tab, history)
        assertEquals(emptySet(), store.removeUnreferencedMarkers(setOf(tabKey), emptySet()), "open")
        store.closeTabs(setOf(tabKey), nowEpochMillis = 1L)
        assertEquals(emptySet(), store.removeUnreferencedMarkers(setOf(tabKey), emptySet()), "closed, in the history and the undo record")
        assertEquals("1", store.preferences.first()[marker])
        store.deleteHistory(url)
        // The undo record expires (a day on).
        assertNull(store.loadPendingClosedTabs(nowEpochMillis = 7L * 24 * 60 * 60 * 1000))
        assertEquals(setOf(marker), store.removeUnreferencedMarkers(setOf(tabKey), emptySet()))
        assertNull(store.preferences.first()[marker])
    }

    @Test
    fun aBoardsCountGoesOnlyWithTheBoard() = withStore { store ->
        val kept = classicCatalogLastFetchCountPreferenceKey(board.key, "CATALOG")
        val gone = classicCatalogLastFetchCountPreferenceKey("may-old", "CATALOG")
        store.savePreferences(mapOf(kept to "80", gone to "120"))
        assertEquals(setOf(gone), store.removeUnreferencedMarkers(emptySet(), setOf(board.key, "may-old")))
        assertEquals("80", store.preferences.first()[kept])
    }

    /** A failed removal leaves the candidate, and the next look asks again; an answered one is not asked again. */
    @Test
    fun aFailedRemovalIsAskedAgainAtTheNextLook() = withStore { real ->
        real.savePreference(marker, "1")
        val asked = CopyOnWriteArrayList<Set<String>>()
        val store = object : ClassicStore by real {
            override suspend fun removeUnreferencedMarkers(tabKeys: Set<String>, boardKeys: Set<String>): Set<String> {
                asked += tabKeys
                if (asked.size == 1) error("disk full")
                return real.removeUnreferencedMarkers(tabKeys, boardKeys)
            }
        }
        val seen = ToshiakiSeenReferences()
        toshiakiRemoveDroppedMarkers(seen, store, listOf(tab), null, emptyList(), listOf(board))
        assertEquals(emptyList(), asked.toList(), "nothing went yet")
        toshiakiRemoveDroppedMarkers(seen, store, emptyList(), null, emptyList(), listOf(board))
        assertEquals("1", real.preferences.first()[marker], "the removal failed")
        // The next look (another change; the thread is not seen to go again) asks again.
        toshiakiRemoveDroppedMarkers(seen, store, emptyList(), null, emptyList(), listOf(board))
        assertEquals(listOf(setOf(tabKey), setOf(tabKey)), asked.toList())
        assertNull(real.preferences.first()[marker])
        toshiakiRemoveDroppedMarkers(seen, store, emptyList(), null, emptyList(), listOf(board))
        assertEquals(2, asked.size, "answered, not asked again")
    }

    @Test
    fun theCandidatesKeepWhatWasNotAnsweredAndLetGoWhatCameBack() {
        assertEquals(setOf("a", "b"), toshiakiDroppedCandidates(kept = setOf("a"), before = setOf("b", "c"), now = setOf("c")))
        assertEquals(setOf("b"), toshiakiDroppedCandidates(kept = setOf("a"), before = setOf("b"), now = setOf("a")))
        assertEquals(emptySet(), toshiakiDroppedCandidates(kept = emptySet(), before = emptySet(), now = setOf("a")))
    }
}
