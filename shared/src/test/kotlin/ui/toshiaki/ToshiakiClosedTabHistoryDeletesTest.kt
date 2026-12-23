package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClosedTabBatch
import com.valoser.futacha.shared.classic.classicBackupExportPreferences
import com.valoser.futacha.shared.classic.classicBackupRestorePreferences
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.util.JvmFileSystem
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * 「タブを閉じたら履歴も消す」 deletes a closed tab's history only once the close is final: an undo deletes nothing, and the
 * notice's end, another close or the next start of the app makes it final.
 */
@RunWith(RobolectricTestRunner::class)
class ToshiakiClosedTabHistoryDeletesTest {
    private val boardKey = compatBoardKey("https://may.2chan.net/b/")
    private fun url(no: Int) = "https://may.2chan.net/b/res/$no.htm"
    private fun entry(no: Int, visited: Long = 50) = ClassicHistoryEntry(
        url(no), url(no), boardKey, "may", "$no", "title $no", contentUpdatedAtEpochMillis = visited, lastVisitedEpochMillis = visited)
    private fun batch(id: String, noticeEnd: Long = 100) =
        ClosedTabBatch(id = id, tabs = emptyList(), selectedTabKey = null, expiresAtEpochMillis = 10_000, noticeUntilEpochMillis = noticeEnd)

    private val deleted = mutableListOf<List<String>>()
    private val delete: suspend (List<ClassicHistoryEntry>) -> Unit = { rows -> deleted += rows.map { it.threadNo }.sorted() }

    private fun withStore(on: Boolean = true, block: suspend (ClassicStore) -> Unit) = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-closed-history").toFile()
        try {
            val store = androidCompatibilityStore(JvmFileSystem(root))
            store.initialize()
            store.importModernBoards(listOf(BoardSummary("b", "may", "", "https://may.2chan.net/b/", "")))
            store.savePreference(TOSHIAKI_TAB_CLOSE_DELETES_HISTORY_STORAGE_KEY, if (on) "ON" else "OFF")
            check(toshiakiTabCloseDeletesHistory(store.preferences.first()) == on)
            (1..3).forEach { store.upsertHistory(entry(it)) }
            block(store)
        } finally { root.deleteRecursively() }
    }

    private suspend fun left(store: ClassicStore) = store.preferences.first().keys.filter { it.startsWith("compat.closedTabHistory.") }

    @Test fun theNextStartDeletesWhatTheAppEndedBefore() = withStore { store ->
        ToshiakiClosedTabHistoryDeletes(store).awaitFinal(batch("close-1"), setOf(url(1), url(2)))
        assertEquals(emptyList(), deleted)
        // The app ended here: nothing but the store is left.
        ToshiakiClosedTabHistoryDeletes(store).deleteFinal(showing = null, delete)
        assertEquals(listOf(listOf("1", "2")), deleted)
        ToshiakiClosedTabHistoryDeletes(store).deleteFinal(showing = null, delete)
        assertEquals(1, deleted.size, "once")
        assertEquals(emptyList(), left(store))
    }

    @Test fun anUndoneCloseDeletesNothing() = withStore { store ->
        val deletes = ToshiakiClosedTabHistoryDeletes(store)
        deletes.awaitFinal(batch("close-1"), setOf(url(1)))
        deletes.undo("close-1")
        deletes.deleteFinal(showing = null, delete)
        assertEquals(emptyList(), deleted)
    }

    @Test fun aNewCloseMakesTheEarlierOneFinalAndKeepsItsOwn() = withStore { store ->
        val deletes = ToshiakiClosedTabHistoryDeletes(store)
        deletes.awaitFinal(batch("close-1"), setOf(url(1)))
        deletes.awaitFinal(batch("close-2"), setOf(url(2)))
        deletes.deleteFinal(showing = "close-2", delete)
        assertEquals(listOf(listOf("1")), deleted)
        deletes.deleteFinal(showing = null, delete)
        assertEquals(listOf(listOf("1"), listOf("2")), deleted)
    }

    /** Open again, or visited since (another mode, before this one started again): its history stays. */
    @Test fun aThreadUsedSinceKeepsItsHistory() = withStore { store ->
        ToshiakiClosedTabHistoryDeletes(store).awaitFinal(batch("close-1"), setOf(url(1), url(2), url(3)))
        val _ = store.updateHistoryIfPresent(url(1)) { it.copy(lastVisitedEpochMillis = 101) }
        store.openTab(ClassicTab(compatTabKey(url(2)), url(2), url(2), boardKey, "may", "2", "title 2",
            insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 2))
        ToshiakiClosedTabHistoryDeletes(store).deleteFinal(showing = null, delete)
        assertEquals(listOf(listOf("3")), deleted)
    }

    @Test fun aDeletionThatFailedIsDoneTheNextTime() = withStore { store ->
        val deletes = ToshiakiClosedTabHistoryDeletes(store)
        deletes.awaitFinal(batch("close-1"), setOf(url(1)))
        val _ = assertFailsWith<java.io.IOException> { deletes.deleteFinal(showing = null) { throw java.io.IOException("not now") } }
        deletes.deleteFinal(showing = null, delete)
        assertEquals(listOf(listOf("1")), deleted)
    }

    @Test fun offKeepsNothingAndTurnedOffMeanwhileDeletesNothing() {
        withStore(on = false) { store ->
            ToshiakiClosedTabHistoryDeletes(store).awaitFinal(batch("close-1"), setOf(url(1)))
            assertEquals(emptyList(), left(store))
        }
        withStore { store ->
            val deletes = ToshiakiClosedTabHistoryDeletes(store)
            deletes.awaitFinal(batch("close-1"), setOf(url(1)))
            store.savePreference(TOSHIAKI_TAB_CLOSE_DELETES_HISTORY_STORAGE_KEY, "OFF")
            deletes.deleteFinal(showing = null, delete)
            assertEquals(emptyList(), deleted)
            assertEquals(emptyList(), left(store))
        }
    }

    /** Very many tabs closed at once fit; no backup carries them to another device, and none brings them back. */
    @Test fun manyClosedTabsFitAndStayOnThisDevice() = withStore { store ->
        val urls = (1..2_000).mapTo(LinkedHashSet()) { url(1_000_000_000 + it) } + url(1)
        ToshiakiClosedTabHistoryDeletes(store).awaitFinal(batch("close-1"), urls)
        val kept = store.preferences.first()
        assertEquals(21, left(store).size)
        assertEquals(emptyList(), classicBackupExportPreferences(kept).keys.filter { "closedTabHistory" in it })
        assertEquals(emptyList(), classicBackupRestorePreferences(kept).keys.filter { "closedTabHistory" in it })
        ToshiakiClosedTabHistoryDeletes(store).deleteFinal(showing = null, delete)
        assertEquals(listOf(listOf("1")), deleted)
    }
}
