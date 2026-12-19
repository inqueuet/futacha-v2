package com.valoser.futacha.shared.ui.board.catalog

import com.valoser.futacha.shared.classic.CatalogDroppedTracking
import com.valoser.futacha.shared.classic.CatalogSaveAfterRead
import com.valoser.futacha.shared.classic.ClassicCatalogSnapshot
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * ふたちゃ keeps each accepted catalog as the board's newest generation, at a revision the store gives after the stored
 * one. Before 2026-12-15 the revision was the device time: with the clock set back (100, then 90, 91) every later catalog
 * was refused as older, unread, and the history and the reply marks stayed old until the clock caught up; two catalogs in
 * the same millisecond lost the second.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class FutachaCatalogGenerationTest {
    private val boardKey = compatBoardKey("https://may.2chan.net/b/")
    private val sort = ClassicCatalogSort.entries.first()

    private fun items(vararg replies: Pair<String, Int>) = replies.map { (id, count) ->
        CatalogItem(id, "https://may.2chan.net/b/res/$id.htm", "スレ$id", null, null, replyCount = count)
    }

    private fun withStore(block: suspend (AndroidCompatibilityStore) -> Unit) = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-catalog-generation").toFile()
        try {
            val store = androidCompatibilityStore(JvmFileSystem(root))
            store.initialize()
            store.importModernBoards(listOf(BoardSummary("b", "may", "", "https://may.2chan.net/b/", "")))
            block(store)
        } finally { root.deleteRecursively() }
    }

    private suspend fun ClassicStore.save(items: List<CatalogItem>, now: Long, onDeltas: (Map<String, Int>) -> Unit = {}) =
        saveFutachaCatalogGeneration(this, boardKey, sort, items, now, tracking = null, onReplyDeltas = onDeltas)

    @Test fun aClockSetBackStillKeepsEachNewCatalogAsTheNewest() = withStore { store ->
        assertEquals(FutachaCatalogGeneration.Saved(100), store.save(items("1" to 1), now = 100))
        var deltas = emptyMap<String, Int>()
        assertEquals(FutachaCatalogGeneration.Saved(101), store.save(items("1" to 4), now = 90) { deltas = it })
        assertEquals(mapOf("1" to 3), deltas, "the marks are against the stored generation")
        assertEquals(FutachaCatalogGeneration.Saved(102), store.save(items("1" to 6), now = 91))
        assertEquals(items("1" to 6), store.loadCatalogSnapshot(boardKey, sort)?.items, "the newest is the last accepted")
        assertEquals(items("1" to 4), store.loadCatalogSnapshot(boardKey, sort, generation = 1)?.items)
        assertEquals(91, store.loadCatalogSnapshot(boardKey, sort)?.fetchedAtEpochMillis, "the time only dates it")
    }

    @Test fun twoCatalogsInTheSameMillisecondAreBothKept() = withStore { store ->
        assertEquals(FutachaCatalogGeneration.Saved(50), store.save(items("1" to 1), now = 50))
        assertEquals(FutachaCatalogGeneration.Saved(51), store.save(items("1" to 2), now = 50))
        assertEquals(FutachaCatalogGeneration.Same, store.save(items("1" to 2), now = 50), "the same list writes nothing")
    }

    @Test fun aCatalogSavedMeanwhileIsReadAndTheMarksComputedAgainstIt() = withStore { store ->
        assertEquals(FutachaCatalogGeneration.Saved(10), store.save(items("1" to 1), now = 10))
        var raced = false
        val racing = object : ClassicStore by store {
            override suspend fun saveCatalogSnapshotAfter(
                readRevision: Long?, snapshot: ClassicCatalogSnapshot, dropped: CatalogDroppedTracking,
            ): CatalogSaveAfterRead {
                if (!raced) {
                    raced = true
                    // Another screen saves its catalog between this one's read and its save.
                    assertEquals(CatalogSaveAfterRead.Saved(11), store.saveCatalogSnapshotAfter(10, snapshot.copy(revision = 0, items = items("1" to 5)), dropped))
                }
                return store.saveCatalogSnapshotAfter(readRevision, snapshot, dropped)
            }
        }
        var deltas = emptyMap<String, Int>()
        assertEquals(FutachaCatalogGeneration.Saved(12), racing.save(items("1" to 7), now = 12) { deltas = it })
        assertEquals(mapOf("1" to 2), deltas, "the marks are against the catalog saved meanwhile")
        assertEquals(items("1" to 5), store.loadCatalogSnapshot(boardKey, sort, generation = 1)?.items, "both are kept, in order")
    }

    @Test fun theStoreRefusesASaveComputedFromAnotherGeneration() = withStore { store ->
        val snapshot = ClassicCatalogSnapshot(boardKey, sort, 5, 5, items("1" to 1))
        assertEquals(CatalogSaveAfterRead.Saved(5), store.saveCatalogSnapshotAfter(null, snapshot, CatalogDroppedTracking.Off))
        assertEquals(CatalogSaveAfterRead.Changed(5), store.saveCatalogSnapshotAfter(null, snapshot, CatalogDroppedTracking.Off))
        assertEquals(CatalogSaveAfterRead.Changed(5), store.saveCatalogSnapshotAfter(4, snapshot, CatalogDroppedTracking.Off))
        assertEquals(CatalogSaveAfterRead.Saved(6), store.saveCatalogSnapshotAfter(5, snapshot.copy(items = items("1" to 2)), CatalogDroppedTracking.Off))
    }
}
