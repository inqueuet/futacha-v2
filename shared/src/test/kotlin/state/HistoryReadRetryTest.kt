package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.model.ThreadHistoryEntry
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A history that could not be read at the start is read again on its own. It waited for the next change of the history,
 * so one failed read left every screen that shows it loading until the app was started again.
 */
class HistoryReadRetryTest {
    private val row = ThreadHistoryEntry(threadId = "1", boardId = "b", title = "t", titleImageUrl = "", boardName = "n",
        boardUrl = "https://may.2chan.net/b/", lastVisitedEpochMillis = 1L, replyCount = 0)

    /** Fails [failures] reads, then answers. Nothing here ever changes, so only a retry reads again. */
    private inner class FailingStore(private val failures: Int) : AppStateHistoryStore {
        @Volatile var reads = 0
        override val maxEntries: Int = 100
        override val changes = MutableStateFlow(0L)
        override fun tombstonePersistence(): AppStateHistoryTombstonePersistence = error("not used")
        override suspend fun readHistorySnapshot(
            clearLegacyHistoryJson: (suspend () -> Unit)?,
            readLegacyHistoryJson: suspend () -> String?
        ): List<ThreadHistoryEntry> {
            reads++
            if (reads <= failures) throw java.io.IOException("the disk did not answer")
            return listOf(row)
        }
        override suspend fun persistHistorySnapshot(history: List<ThreadHistoryEntry>) = error("not used")
    }

    @Test fun aFailedFirstReadIsTriedAgainWithoutAChange() = runBlocking {
        // Two events come at the start (the store's and the old preference's), so more failures than those.
        val store = FailingStore(failures = 3)
        val state = AppStateStore(FakePlatformStateStorage(), historyFileStore = store, historyTombstonePersistence = null)
        val read = async { state.history.first() }
        assertEquals(listOf("1"), withTimeout(20_000) { read.await() }.map { it.threadId })
        // One start event may still come once the read has answered.
        assertTrue(store.reads in 4..5, "${store.reads} reads")
    }

    @Test fun theWaitGrowsAndStaysBounded() {
        val waits = (1L..40L).map(::historyReadBackoffMillis)
        assertEquals(waits.sorted(), waits)
        assertTrue(waits.first() in 1..1_000 && waits.last() == 30_000L, waits.toString())
    }
}
