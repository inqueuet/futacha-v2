package com.valoser.futacha.shared.ui.board.catalog

import com.valoser.futacha.shared.classic.CatalogDroppedTracking
import com.valoser.futacha.shared.classic.ClassicCatalogDroppedClass
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.CatalogPageContent
import com.valoser.futacha.shared.model.PageParseWarning
import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.ui.LastingWork
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_DROPPED_TRACKING_STORAGE_KEY
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** ふたばー風 and ふたったー風 record the threads that left their catalogs in the list the other modes read. */
@RunWith(RobolectricTestRunner::class)
class LeftThreadsTest {
    private val board = BoardSummary("may", "may", "", "https://may.2chan.net/b/", "")

    private fun item(id: Int) = CatalogItem("$id", "https://may.2chan.net/b/res/$id.htm", "題$id", null, null, replyCount = 1)
    private fun page(ids: Iterable<Int>, warning: PageParseWarning = PageParseWarning()) = CatalogPageContent(ids.map(::item), parseWarning = warning)

    private class Site(var answer: suspend (Int) -> ThreadPresence = { ThreadPresence.ALIVE }) : BoardRepository by FakeBoardRepository() {
        val asked = mutableListOf<Int>()
        override suspend fun probeThread(threadUrl: String): ThreadPresence {
            val id = threadUrl.substringAfterLast('/').substringBefore('.').toInt()
            synchronized(asked) { asked += id }
            return answer(id)
        }
    }

    private fun withStore(tracking: Boolean = true, knownBoard: Boolean = true, block: suspend (ClassicStore, LeftThreadsBoard, Site) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("left-threads").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try {
            store.initialize()
            if (knownBoard) { val _ = store.importModernBoards(listOf(board)) }
            if (tracking) store.savePreference(TOSHIAKI_DROPPED_TRACKING_STORAGE_KEY, "ON")
            val site = Site()
            block(store, assertNotNull(leftThreadsBoardOf(board, store, site)), site)
        } finally { store.close(); val _ = root.deleteRecursively() }
    }

    /** Gives the catalogs to one recorder, one after another, and waits for the records. */
    private suspend fun LeftThreadsRecorder.read(target: LeftThreadsBoard, vararg catalogs: ReadCatalog) = coroutineScope {
        val work = LastingWork.onTheTestsScope(this)
        catalogs.forEach { onCatalog(work, target, it) }
    }

    private suspend fun ClassicStore.left(target: LeftThreadsBoard) =
        loadDroppedCatalogItems(target.boardKey).associate { it.item.id.toInt() to it.classification }

    private fun catalog(ids: Iterable<Int>, mode: CatalogMode = CatalogMode.Catalog, asked: Int = 300) = ReadCatalog(mode, asked, page(ids))

    @Test fun aThreadStillThereIsIsolatedAndOneGoneIsDeleted() = withStore { store, target, site ->
        site.answer = { if (it == 5) ThreadPresence.ALIVE else if (it == 6) ThreadPresence.GONE else ThreadPresence.UNKNOWN }
        LeftThreadsRecorder { 10L }.read(target, catalog(1..30), catalog((1..30) - setOf(5, 6, 7)))
        assertEquals(mapOf(5 to ClassicCatalogDroppedClass.ISOLATED, 6 to ClassicCatalogDroppedClass.DELETED), store.left(target), "7 said nothing")
        assertEquals("題5", store.loadDroppedCatalogItems(target.boardKey).first { it.item.id == "5" }.item.title)
    }

    @Test fun aThreadListedAgainLeavesTheRecord() = withStore { store, target, _ ->
        LeftThreadsRecorder().read(target, catalog(1..30), catalog((1..30) - 5), catalog(1..30))
        assertEquals(emptyMap(), store.left(target))
    }

    /** What the count cut off is not gone: only the order of the newest proves it, for threads newer than the last one. */
    @Test fun aThreadPastTheCountIsNotTakenAsGone() = withStore { store, target, site ->
        for (mode in listOf(CatalogMode.Catalog, CatalogMode.Many, CatalogMode.Old, CatalogMode.Few)) {
            LeftThreadsRecorder().read(target, catalog(1..30, mode, asked = 30), catalog((1..31) - 5, mode, asked = 30))
        }
        for (mode in listOf(CatalogMode.So, CatalogMode.Momentum, CatalogMode.WatchWords)) {
            LeftThreadsRecorder().read(target, catalog(1..30, mode), catalog((1..30) - 5, mode))
        }
        assertEquals(emptyMap(), store.left(target))
        assertEquals(emptyList<Int>(), site.asked)
        LeftThreadsRecorder().read(target, catalog((1..30).reversed(), CatalogMode.New, asked = 30), catalog(((2..32) - 10).reversed(), CatalogMode.New, asked = 30))
        assertEquals(mapOf(10 to ClassicCatalogDroppedClass.ISOLATED), store.left(target), "1 went past the count")
    }

    @Test fun aCatalogReadInPartOrInAnotherOrderSaysNothing() = withStore { store, target, _ ->
        for (warning in listOf(PageParseWarning(isTruncated = true), PageParseWarning(skippedItemCount = 1))) {
            LeftThreadsRecorder().read(target, catalog(1..30), ReadCatalog(CatalogMode.Catalog, 300, page((1..30) - 5, warning)))
        }
        LeftThreadsRecorder().read(target, catalog(1..30), catalog((1..30) - 5, asked = 500), catalog((1..30) - 5, CatalogMode.New))
        assertEquals(emptyMap(), store.left(target))
    }

    @Test fun nothingIsAskedOrRecordedWhileTheSettingIsOffOrTheBoardUnknown() {
        withStore(tracking = false) { store, target, site ->
            LeftThreadsRecorder().read(target, catalog(1..30), catalog((1..30) - 5))
            assertEquals(emptyMap(), store.left(target)); assertEquals(emptyList<Int>(), site.asked)
        }
        withStore(knownBoard = false) { store, target, _ ->
            LeftThreadsRecorder().read(target, catalog(1..30), catalog((1..30) - 5))
            assertEquals(emptyMap(), store.left(target))
        }
        withStore { store, target, site ->
            site.answer = { store.savePreference(TOSHIAKI_DROPPED_TRACKING_STORAGE_KEY, "OFF"); ThreadPresence.ALIVE }
            LeftThreadsRecorder().read(target, catalog(1..30), catalog((1..30) - 5))
            assertEquals(emptyMap(), store.left(target), "turned off while the site was asked")
        }
    }

    /** The probes of the older catalog end last: the newer one, which lists the thread again, still has the last word. */
    @Test fun anOlderCatalogNeverPutsBackAThreadListedAgain() = withStore { store, target, site ->
        val slow = CompletableDeferred<Unit>()
        site.answer = { slow.await(); ThreadPresence.ALIVE }
        coroutineScope {
            val recorder = LeftThreadsRecorder()
            val work = LastingWork.onTheTestsScope(this)
            listOf(catalog(1..30), catalog((1..30) - 5), catalog(1..30)).forEach { recorder.onCatalog(work, target, it) }
            while (synchronized(site.asked) { site.asked.isEmpty() }) kotlinx.coroutines.delay(5)
            val _ = slow.complete(Unit)
        }
        assertEquals(emptyMap(), store.left(target))
    }

    @Test fun aSiteThatFailsOrIsSilentRecordsNothingOfTheThread() = withStore { store, target, site ->
        site.answer = { error("down") }
        LeftThreadsRecorder().read(target, catalog(1..30), catalog((1..30) - 5))
        assertEquals(emptyMap(), store.left(target))
    }

    @Test fun onlyAFutabaBoardHasTheList() = withStore { store, _, site ->
        assertNull(leftThreadsBoardOf(board, null, site))
        assertNull(leftThreadsBoardOf(board.copy(url = "https://nijiurachan.net/b/aimg/"), store, site))
        assertNull(leftThreadsBoardOf(board.copy(url = "mock://board"), store, site))
    }

    /** The records of ふたちゃ's own save and of these modes are one list. */
    @Test fun theOtherModesReadTheSameList() = withStore { store, target, _ ->
        val sort = com.valoser.futacha.shared.classic.ClassicCatalogSort.CATALOG
        fun snapshot(at: Long, ids: Iterable<Int>) = com.valoser.futacha.shared.classic.ClassicCatalogSnapshot(target.boardKey, sort, at, at, ids.map(::item))
        val _ = store.saveCatalogSnapshot(snapshot(1, 1..30))
        val _ = store.saveCatalogSnapshot(snapshot(2, (1..30) - 7), CatalogDroppedTracking.On(300, emptySet()))
        LeftThreadsRecorder { 3L }.read(target, catalog((1..30) - 7), catalog((1..30) - setOf(7, 9)))
        assertEquals(setOf(7, 9), store.left(target).keys)
        assertTrue(store.left(target).values.all { it == ClassicCatalogDroppedClass.ISOLATED })
    }
}
