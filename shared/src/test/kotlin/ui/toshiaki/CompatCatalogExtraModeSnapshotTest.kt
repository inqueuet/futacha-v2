package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import com.valoser.futacha.shared.classic.ClassicCatalogSnapshot
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * としあき(仮)'s "そ順"/"監視" (A12 of the 2026-10-14 audit): a list fetched in an extra order is shown only. It must not
 * replace the board's snapshot of its own order, nor make the threads it leaves out "dropped" (nor probe them).
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CompatCatalogExtraModeSnapshotTest {
    private fun item(id: String, replies: Int = 1) =
        CatalogItem(id, "https://may.2chan.net/b/res/$id.htm", "スレ$id", null, null, replyCount = replies)

    private fun withStore(block: suspend (AndroidCompatibilityStore, String) -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("compat-extra-mode").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(directory))
        try {
            store.initialize()
            store.importModernBoards(listOf(BoardSummary("may-b", "may", "", "https://may.2chan.net/b/futaba.php", "")))
            block(store, store.boards.first().single().key)
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    private suspend fun commit(
        store: AndroidCompatibilityStore,
        boardKey: String,
        items: List<CatalogItem>,
        revision: Long,
        extraMode: ToshiakiCatalogExtraMode?,
        probed: MutableList<String>
    ): CatalogRefreshCommit = commitCompatCatalogRefresh(
        store = store,
        snapshot = ClassicCatalogSnapshot(boardKey, ClassicCatalogSort.CATALOG, revision, revision, items),
        extraMode = extraMode,
        previousSnapshot = store.loadCatalogSnapshot(boardKey, ClassicCatalogSort.CATALOG),
        trackDropped = true,
        requestedThreadCount = 300,
        probeMaxItems = 64,
        probeTimeoutMillis = 5_000L,
        probe = { probed += it.id; ThreadPresence.UNKNOWN }
    )

    @Test
    fun aWatchListDoesNotReplaceTheBoardsSnapshotNorDropTheOtherThreads() = withStore { store, key ->
        val normal = listOf(item("1"), item("2"), item("3"), item("4"))
        val probed = mutableListOf<String>()
        assertEquals(CatalogRefreshCommit.SAVED, commit(store, key, normal, 10L, extraMode = null, probed = probed))

        // "監視" keeps only the thread with a watched word.
        assertEquals(CatalogRefreshCommit.NOT_THE_BOARDS, commit(store, key, listOf(item("3")), 20L, ToshiakiCatalogExtraMode.WATCH, probed))
        assertEquals(CatalogRefreshCommit.NOT_THE_BOARDS, commit(store, key, listOf(item("4"), item("2")), 30L, ToshiakiCatalogExtraMode.SO, probed))

        assertEquals(normal.map { it.id }, store.loadCatalogSnapshot(key, ClassicCatalogSort.CATALOG)?.items?.map { it.id })
        assertTrue(store.loadDroppedCatalogItems(key).isEmpty())
        assertTrue(probed.isEmpty(), "no thread is probed for a list of an extra order: $probed")
    }

    /** The size is recorded as fetched only for a list that is stored: a failed save is told apart from an older one. */
    @Test
    fun aListThatCouldNotBeWrittenIsToldApartFromAnOlderOne() = withStore { store, key ->
        val probed = mutableListOf<String>()
        assertEquals(CatalogRefreshCommit.SAVED, commit(store, key, listOf(item("1")), 20L, null, probed))
        assertEquals(CatalogRefreshCommit.STALE, commit(store, key, listOf(item("2")), 10L, null, probed))
        val broken = object : com.valoser.futacha.shared.classic.ClassicStore by store {
            override suspend fun saveCatalogSnapshot(
                snapshot: ClassicCatalogSnapshot, dropped: com.valoser.futacha.shared.classic.CatalogDroppedTracking
            ): com.valoser.futacha.shared.classic.CatalogSnapshotSave = throw IllegalStateException("disk full")
        }
        assertEquals(CatalogRefreshCommit.FAILED, commitCompatCatalogRefresh(
            store = broken, snapshot = ClassicCatalogSnapshot(key, ClassicCatalogSort.CATALOG, 30L, 30L, listOf(item("3"))),
            extraMode = null, previousSnapshot = null, trackDropped = false, requestedThreadCount = 300,
            probeMaxItems = 64, probeTimeoutMillis = 5_000L, probe = { ThreadPresence.UNKNOWN },
        ))
        assertEquals(listOf("1"), store.loadCatalogSnapshot(key, ClassicCatalogSort.CATALOG)?.items?.map { it.id })
    }

    @Test
    fun theBoardsOwnOrderStillTracksTheThreadsThatLeftIt() = withStore { store, key ->
        val probed = mutableListOf<String>()
        assertEquals(CatalogRefreshCommit.SAVED, commit(store, key, listOf(item("1"), item("2"), item("3")), 10L, null, probed))
        assertEquals(CatalogRefreshCommit.SAVED, commit(store, key, listOf(item("1"), item("3")), 20L, null, probed))
        assertEquals(listOf("1", "3"), store.loadCatalogSnapshot(key, ClassicCatalogSort.CATALOG)?.items?.map { it.id })
        assertEquals(listOf("2"), probed)
        assertEquals(listOf("2"), store.loadDroppedCatalogItems(key).map { it.item.id })
    }

    /**
     * 70 threads leave the list at once (2..71, with 1 and 200 still there): the newest 64 are probed. Only a thread a
     * probe found gone is recorded as deleted; one past the 64th, or whose probe met a busy server, is not.
     */
    @Test
    fun onlyThreadsAProbeFoundGoneAreRecordedAsDeleted() {
        for (answer in listOf(ThreadPresence.GONE, ThreadPresence.UNKNOWN, ThreadPresence.ALIVE)) withStore { store, key ->
            val probed = mutableListOf<String>()
            val before = listOf(item("200")) + (71 downTo 2).map { item("$it") } + item("1")
            assertEquals(CatalogRefreshCommit.SAVED, commitCompatCatalogRefresh(
                store = store, snapshot = ClassicCatalogSnapshot(key, ClassicCatalogSort.CATALOG, 10L, 10L, before),
                extraMode = null, previousSnapshot = null, trackDropped = true, requestedThreadCount = 300,
                probeMaxItems = 64, probeTimeoutMillis = 5_000L, probe = { probed += it.id; answer },
            ))
            assertEquals(CatalogRefreshCommit.SAVED, commitCompatCatalogRefresh(
                store = store, snapshot = ClassicCatalogSnapshot(key, ClassicCatalogSort.CATALOG, 20L, 20L, listOf(item("200"), item("1"))),
                extraMode = null, previousSnapshot = store.loadCatalogSnapshot(key, ClassicCatalogSort.CATALOG), trackDropped = true,
                requestedThreadCount = 300, probeMaxItems = 64, probeTimeoutMillis = 5_000L, probe = { probed += it.id; answer },
            ))
            assertEquals((71 downTo 8).map { "$it" }, probed, "$answer: the newest 64 are probed")
            val classes = store.loadDroppedCatalogItems(key).associate { it.item.id to it.classification }
            assertEquals(70, classes.size, "$answer")
            val deleted = classes.filterValues { it == com.valoser.futacha.shared.classic.ClassicCatalogDroppedClass.DELETED }.keys
            val expected = if (answer == ThreadPresence.GONE) (71 downTo 8).map { "$it" }.toSet() else emptySet()
            assertEquals(expected, deleted, "$answer")
        }
    }

    @Test
    fun theNewRepliesOfAnExtraOrderAreCountedAgainstTheSameOrderShownBefore() {
        val snapshot = listOf(item("1", 5), item("2", 5))
        val shownWatch = listOf(item("2", 8))
        // The board's own order: always its snapshot, whatever is on screen.
        assertSame(snapshot, toshiakiCatalogReplyDeltaBaseline(null, ToshiakiCatalogExtraMode.WATCH, shownWatch, snapshot))
        // The same extra order again: the list shown before.
        assertSame(shownWatch, toshiakiCatalogReplyDeltaBaseline(ToshiakiCatalogExtraMode.WATCH, ToshiakiCatalogExtraMode.WATCH, shownWatch, snapshot))
        // Another extra order, or nothing shown yet: the snapshot (read only).
        assertSame(snapshot, toshiakiCatalogReplyDeltaBaseline(ToshiakiCatalogExtraMode.SO, ToshiakiCatalogExtraMode.WATCH, shownWatch, snapshot))
        assertSame(snapshot, toshiakiCatalogReplyDeltaBaseline(ToshiakiCatalogExtraMode.WATCH, null, snapshot, snapshot))
    }
}
