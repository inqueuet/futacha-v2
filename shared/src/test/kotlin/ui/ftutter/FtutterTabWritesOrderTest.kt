package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The tab bar's changes reach the store in the order asked, however long each takes: every change reads the tabs and
 * writes them again, so a close asked while an open was on its way, run beside it, found no tab and left it open.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class FtutterTabWritesOrderTest {
    private val may = BoardSummary("may-b", "二次元裏", "", "https://may.2chan.net/b/futaba.php", "")
    private val url = "https://may.2chan.net/b/res/99.htm"

    @Test fun aChangeAskedWhileAnotherIsOnItsWayRunsAfterIt() = runBlocking {
        val root = Files.createTempDirectory("ftutter-tab-order").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try {
            store.initialize()
            store.importModernBoards(listOf(may))
            val openStarted = CompletableDeferred<Unit>()
            val letOpenGoOn = CountDownLatch(1)
            var slowOnce = true
            // The open is held right after it began (it asks for the boards first), until the close was asked.
            val writer = FtutterStoreTabWriter(store, {
                if (slowOnce) {
                    slowOnce = false
                    openStarted.complete(Unit)
                    letOpenGoOn.await(5, TimeUnit.SECONDS)
                }
                listOf(may)
            }, { emptyList() }, { _, _ -> FtutterStoredWrite.Written }, {}, { 1_000L })
            val opening = async(Dispatchers.Default) { writer.open(url) }
            openStarted.await()
            val closing = async(Dispatchers.Default) { writer.close(listOf(url)) }
            Thread.sleep(200) // the close, run beside the open, would have ended by now
            letOpenGoOn.countDown()
            listOf(opening, closing).awaitAll()
            assertEquals(emptyList(), store.tabs.first().map { it.canonicalUrl })
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    /** The old rows of the settings, as the mode keeps them; [refusing] stands for a write that did not reach the disk. */
    private class Rows(tabs: List<String>, var refusing: Boolean = false) {
        val rows = mutableMapOf(FtutterKeys.TABS to tabs, FtutterKeys.PROTECTED to emptyList())
        fun edit(key: String, change: (List<String>) -> List<String>): FtutterStoredWrite {
            val next = change(rows[key].orEmpty())
            if (refusing) return FtutterStoredWrite.Failed
            rows[key] = next
            return FtutterStoredWrite.Written
        }
    }

    private fun urlOf(no: String) = "https://may.2chan.net/b/res/$no.htm"

    private fun withWriter(rows: Rows, check: suspend (FtutterStoreTabWriter, com.valoser.futacha.shared.classic.ClassicStore) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("ftutter-tab-rows").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root), nowMillis = { 1_000_000L }) // the closes use made-up times
        try {
            store.initialize()
            store.importModernBoards(listOf(may))
            var clock = 1_000L
            check(FtutterStoreTabWriter(store, { listOf(may) }, { emptyList() }, { key, change -> rows.edit(key, change) }, {}, { clock++ }), store)
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    /** Shared and unshared tabs closed in turn come back newest first, also after some were brought back. */
    @Test fun closedTabsComeBackNewestFirstWhateverWasBroughtBackBefore() {
        val old = "https://example.org/x/res/9.htm"
        withWriter(Rows(listOf(old))) { writer, _ ->
            listOf("1", "2").forEach { writer.open(urlOf(it)) }
            listOf(urlOf("1"), old, urlOf("2")).forEach { writer.close(listOf(it)) }
            assertEquals(listOf<String?>(urlOf("2"), old, urlOf("1"), null), (1..4).map { (writer.restore() as? FtutterTabRestore.Back)?.url })
        }
    }

    /** The old row still names a shared tab and does not take the change: the tab stays open instead of coming back later. */
    @Test fun aSharedTabWhoseOldRowIsNotSavedStaysOpen() {
        val rows = Rows(listOf(urlOf("2")))
        withWriter(rows) { writer, store ->
            writer.open(urlOf("2"))
            rows.rows[FtutterKeys.TABS] = listOf(urlOf("2"))
            rows.refusing = true
            writer.close(listOf(urlOf("2")))
            assertEquals(listOf(urlOf("2")), store.tabs.first().map { it.canonicalUrl })
            rows.refusing = false
            writer.close(listOf(urlOf("2")))
            assertEquals(emptyList(), store.tabs.first().map { it.canonicalUrl })
            assertEquals(emptyList(), rows.rows[FtutterKeys.TABS])
        }
    }
}
