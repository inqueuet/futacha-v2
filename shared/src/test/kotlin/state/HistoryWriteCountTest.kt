package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * How many times the history is written, and how much, for the bursts the app makes: the person scrolling one thread,
 * a refresh marking several threads, and changes asked while a slow write holds the disk. None makes more writes than
 * the history before 2026-12-15 did.
 */
class HistoryWriteCountTest {
    private fun row(id: String) = ThreadHistoryEntry(
        id, "b", "title-$id", "", "board", "https://may.2chan.net/b/", lastVisitedEpochMillis = 100, replyCount = 1,
    )

    private class Counting(val backing: AppStateHistoryStore) : AppStateHistoryStore by backing {
        @Volatile var writes = 0
        @Volatile var rowsWritten = 0L
        @Volatile var hold: CompletableDeferred<Unit>? = null
        val held = CompletableDeferred<Unit>()

        override suspend fun persistHistorySnapshot(history: List<ThreadHistoryEntry>) {
            hold?.let { gate -> hold = null; held.complete(Unit); gate.await() }
            writes++
            rowsWritten += history.size
            backing.persistHistorySnapshot(history)
        }
    }

    private suspend fun measure(name: String, block: suspend (AppStateStore, Counting) -> Unit): Pair<Int, Long> {
        val counting = Counting(AppStateHistoryFileStore(InMemoryFileSystem(), Json { ignoreUnknownKeys = true }, "count"))
        val store = AppStateStore(FakePlatformStateStorage(), counting)
        try {
            store.setHistory((1..200).map { row("$it") })
            counting.writes = 0
            counting.rowsWritten = 0
            block(store, counting)
        } finally {
            store.close()
        }
        println("history writes $name: ${counting.writes} writes, ${counting.rowsWritten} rows handed over")
        return counting.writes to counting.rowsWritten
    }

    @Test fun writesForTheBurstsTheAppMakes() = runBlocking {
        withTimeout(60_000) {
            val scroll = measure("scroll one thread 100 times") { store, _ ->
                repeat(100) { i ->
                    store.updateHistoryScrollPositionImmediately(
                        AppStateHistoryScrollUpdateRequest(
                            threadId = "1", index = i, offset = 0, boardId = "b", title = "title-1", titleImageUrl = "",
                            boardName = "board", boardUrl = "https://may.2chan.net/b/", replyCount = 1, forcePersist = true,
                        )
                    )
                }
            }
            val marks = measure("mark 20 threads one after another") { store, _ ->
                repeat(20) { i -> store.upsertHistoryEntry(row("${i + 1}").copy(replyCount = 9)) }
            }
            val held = measure("20 changes asked while a slow write holds the disk") { store, counting ->
                val gate = CompletableDeferred<Unit>()
                counting.hold = gate
                coroutineScopeOf(store, gate, counting)
            }
            // The history before 2026-12-15 made 99, 20 and 2 writes for these (measured with this test on that code):
            // never more.
            assertTrue(scroll.first <= 99, "scroll: ${scroll.first}")
            assertTrue(marks.first <= 20, "marks: ${marks.first}")
            assertTrue(held.first <= 2, "changes waiting behind a write: ${held.first}")
        }
    }

    private suspend fun coroutineScopeOf(store: AppStateStore, gate: CompletableDeferred<Unit>, counting: Counting) =
        kotlinx.coroutines.coroutineScope {
            val first = async { store.upsertHistoryEntry(row("1").copy(replyCount = 9)) }
            counting.held.await()
            val rest = (2..21).map { i -> async { store.upsertHistoryEntry(row("$i").copy(replyCount = 9)) } }
            delay(300)
            gate.complete(Unit)
            first.await()
            rest.awaitAll()
        }
}
