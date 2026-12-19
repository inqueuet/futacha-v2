package com.valoser.futacha.shared.state.room.savedthread

import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.state.room.history.HistoryTestDatabase.Companion.offMain
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S2 (design part 2, 4-2 and 4-3): the auto-save index on the tables - every field of SavedThread has a column and
 * comes back, an add writes its own row and leaves the others' sort keys, the tables give the index index.json gives
 * step by step, the 32 MiB limit is counted on the index's JSON as before, and adds and deletes taking the index lock,
 * the purge Mutex and the transaction in that order never wait on each other.
 */
@RunWith(RobolectricTestRunner::class)
class RoomSavedThreadIndexTest {
    private val room = RoomSavedThreadIndexFixture("room-saved-thread-index-test").also { it.install() }

    @AfterTest fun close() = room.close()

    private fun thread(no: Int, savedAt: Long = 1_000L + no, title: String = "題$no") = SavedThread(
        threadId = no.toString(), boardId = "b", boardName = "虹裏", title = title, storageId = "b__$no",
        thumbnailPath = "b__$no/thumb.jpg", savedAt = savedAt, postCount = no, imageCount = 2, videoCount = 1,
        totalSize = 100L + no, status = SaveStatus.COMPLETED,
    )

    private fun rows() = offMain { checkNotNull(room.tablesOf(AUTO_SAVE_DIRECTORY)).dao.rows() }

    @Test fun everyFieldOfTheModelHasAColumn() {
        val descriptor = SavedThread.serializer().descriptor
        val fields = (0 until descriptor.elementsCount).map(descriptor::getElementName).toSet()
        assertEquals(fields, SAVED_THREAD_FIELD_COLUMNS.keys, "a field of SavedThread without a column (or a column for a field that went)")
        val columns = SavedThreadTables.createStatements.first()
        SAVED_THREAD_FIELD_COLUMNS.values.forEach { column -> assertTrue("`$column`" in columns, "$column is not in saved_thread") }
        // The fixture asks that the tables were used.
        runBlocking { SavedThreadRepository(InMemoryFileSystem(), AUTO_SAVE_DIRECTORY).loadIndex() }
    }

    @Test fun everyFieldRoundTrips() = runBlocking {
        val files = InMemoryFileSystem()
        val full = SavedThread(
            threadId = "123", boardId = "img", boardName = "虹裏", title = "題", storageId = "img__123",
            thumbnailPath = "img__123/t.jpg", savedAt = 1_700_000_000_123, postCount = 42, imageCount = 7, videoCount = 3,
            totalSize = 9_999L, status = SaveStatus.PARTIAL, incompleteMediaCount = 2, isHtmlMissing = true,
            autoSaveContinuationStalledAtMillis = 1_700_000_000_456, mediaSize = 8_000L, mediaEvicted = true,
        )
        SavedThreadRepository(files, AUTO_SAVE_DIRECTORY).addThreadToIndex(full, startedAtMillis = Long.MAX_VALUE).getOrThrow()
        assertEquals(listOf(full), rows().map { it.toSavedThread() })
        assertEquals(listOf(full), SavedThreadRepository(files, AUTO_SAVE_DIRECTORY).getAllThreads())
        assertTrue(!files.exists("$AUTO_SAVE_DIRECTORY/index.json"), "nothing is written to index.json on the tables")
    }

    @Test fun aSaveAtTheFrontWritesItsRowAndLeavesTheOtherSortKeys() = runBlocking {
        val repository = SavedThreadRepository(InMemoryFileSystem(), AUTO_SAVE_DIRECTORY)
        (1..5).forEach { repository.addThreadToIndex(thread(it), startedAtMillis = Long.MAX_VALUE).getOrThrow() }
        val before = rows().associate { it.resolvedStorageId to it.sortKey }
        repository.addThreadToIndex(thread(6), startedAtMillis = Long.MAX_VALUE).getOrThrow()
        val after = rows()
        assertEquals("b__6", after.first().resolvedStorageId)
        assertEquals(before, after.drop(1).associate { it.resolvedStorageId to it.sortKey })
        // Saved again, an older thread goes to the front by its own sort key alone.
        repository.addThreadToIndex(thread(2, savedAt = 9_000L), startedAtMillis = Long.MAX_VALUE).getOrThrow()
        val again = rows()
        assertEquals(listOf("b__2", "b__6", "b__5", "b__4", "b__3", "b__1"), again.map { it.resolvedStorageId })
        assertEquals(before - "b__2", again.drop(2).associate { it.resolvedStorageId to it.sortKey })
    }

    @Test fun theTablesGiveTheSameIndexAsTheFileStepByStep() = runBlocking {
        val onTables = SavedThreadRepository(InMemoryFileSystem(), AUTO_SAVE_DIRECTORY)
        val fileSystem = InMemoryFileSystem()
        val onFile = room.onIndexJson { SavedThreadRepository(fileSystem, AUTO_SAVE_DIRECTORY) }
        val steps: List<suspend (SavedThreadRepository) -> Unit> = listOf(
            { r -> (1..4).forEach { r.addThreadToIndex(thread(it), startedAtMillis = Long.MAX_VALUE).getOrThrow() } },
            { r -> r.addThreadToIndex(thread(2, savedAt = 5_000L, title = "改"), startedAtMillis = Long.MAX_VALUE).getOrThrow() },
            { r -> r.removeThreadFromIndex("3", "b").getOrThrow() },
            { r -> r.addThreadToIndex(thread(7, savedAt = 10L), startedAtMillis = Long.MAX_VALUE).getOrThrow() },
            { r -> r.deleteThread("1", "b").getOrThrow() },
            { r -> r.addThreadToIndex(thread(8), startedAtMillis = Long.MAX_VALUE).getOrThrow() },
        )
        steps.forEachIndexed { step, apply ->
            apply(onTables)
            apply(onFile)
            val tables = onTables.loadIndex()
            val file = onFile.loadIndex()
            assertEquals(file.threads, tables.threads, "after step $step")
            assertEquals(file.totalSize, tables.totalSize, "after step $step")
        }
        assertTrue(fileSystem.exists("$AUTO_SAVE_DIRECTORY/index.json"), "the second repository stayed on index.json")
    }

    @Test fun theByteLimitIsCountedOnTheIndexsJsonOnTheTablesToo() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val onFile = room.onIndexJson { SavedThreadRepository(fileSystem, AUTO_SAVE_DIRECTORY) }
        val onTables = SavedThreadRepository(InMemoryFileSystem(), AUTO_SAVE_DIRECTORY)
        listOf(onFile, onTables).forEach { r ->
            r.addThreadToIndex(thread(1, savedAt = 100L, title = "a".repeat(300)), startedAtMillis = Long.MAX_VALUE).getOrThrow()
            r.addThreadToIndex(thread(2, savedAt = 200L, title = "b".repeat(300)), startedAtMillis = Long.MAX_VALUE).getOrThrow()
        }
        val limit = fileSystem.getFileSize("$AUTO_SAVE_DIRECTORY/index.json") + 50L
        listOf(onFile, onTables).forEach { r ->
            r.indexByteLimit = limit
            r.addThreadToIndex(thread(3, savedAt = 300L, title = "c".repeat(300)), startedAtMillis = Long.MAX_VALUE).getOrThrow()
        }
        assertEquals(listOf("3", "2"), onFile.getAllThreads().map { it.threadId })
        assertEquals(listOf("3", "2"), onTables.getAllThreads().map { it.threadId })
    }

    @Test fun addsAndDeletesTakeTheLocksInOneOrderAndNeverWaitOnEachOther() = runBlocking {
        val files = InMemoryFileSystem()
        val adding = SavedThreadRepository(files, AUTO_SAVE_DIRECTORY)
        val deleting = SavedThreadRepository(files, AUTO_SAVE_DIRECTORY)
        withTimeout(30_000L) {
            (1..40).map { no ->
                listOf(
                    // An add racing the delete of the same thread may be refused (it began before the delete); any
                    // other failure fails the test.
                    async {
                        adding.addThreadToIndex(thread(no), startedAtMillis = Long.MAX_VALUE).onFailure { failure ->
                            check(failure.message?.startsWith("Discarded") == true) { failure }
                        }.let { }
                    },
                    async { deleting.deleteThread((no - 1).coerceAtLeast(1).toString(), "b") },
                )
            }.flatten().awaitAll()
        }
        val left = adding.loadIndex().threads.map { it.threadId }.toSet()
        assertEquals(left, rows().map { it.threadId }.toSet())
        assertNotNull(room.tablesOf(AUTO_SAVE_DIRECTORY))
        Unit
    }
}
