package com.valoser.futacha.shared.state.room.history

import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.AppStateHistoryTombstonePersistence
import com.valoser.futacha.shared.state.PersistedHistoryTombstones
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Every write through the routed store moves [RoutedHistoryStore.changes], whatever happens to its caller: the readers
 * of the history read it again on that signal. Before 2026-12-15 the signal was moved after the write returned, so a
 * caller cancelled while the write's thread switch ended (the write done, its answer dropped) left the readers on the
 * old history.
 */
class RoutedHistorySignalTest {
    private class Store : AppStateHistoryStore {
        override val maxEntries = 100
        override val changes: StateFlow<Long> = MutableStateFlow(0L)
        val written = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var rows: List<ThreadHistoryEntry> = emptyList()

        override suspend fun readHistorySnapshot(
            clearLegacyHistoryJson: (suspend () -> Unit)?,
            readLegacyHistoryJson: suspend () -> String?,
        ) = rows

        override suspend fun persistHistorySnapshot(history: List<ThreadHistoryEntry>) = withContext(Dispatchers.IO) {
            rows = history
            written.complete(Unit)
            finish.await()
        }

        override fun tombstonePersistence() = object : AppStateHistoryTombstonePersistence {
            override suspend fun read() = PersistedHistoryTombstones()
            override suspend fun write(tombstones: PersistedHistoryTombstones) = Unit
            override suspend fun readOtherModeOpens() = com.valoser.futacha.shared.state.PersistedOtherModeOpens()
            override suspend fun writeOtherModeOpens(opens: com.valoser.futacha.shared.state.PersistedOtherModeOpens) = Unit
        }
    }

    @Test fun aWriteDoneWhileItsCallerWasCancelledStillTellsTheReaders() = runBlocking {
        val inner = Store()
        val routed = RoutedHistoryStore(100) { inner }
        val row = ThreadHistoryEntry("1", "b", "t", "", "board", "https://may.2chan.net/b/", lastVisitedEpochMillis = 1, replyCount = 0)
        val before = routed.changes.value
        val write = launch(Dispatchers.Default) { routed.persistHistorySnapshot(listOf(row)) }
        withTimeout(10_000) { inner.written.await() }
        write.cancel()
        inner.finish.complete(Unit)
        write.join()
        assertEquals(listOf(row), inner.rows, "the write reached the store")
        assertEquals(before + 1, routed.changes.value, "the readers are told")
    }
}
