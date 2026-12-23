package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadIndex
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.repository.buildThreadStorageId
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * 12-S2 (design part 2, 4-6): the cases of [SavedThreadIndexLimitTest] that do not write or measure index.json itself.
 * They run on the index each subclass gives: index.json, or the auto-save index tables (SavedThreadIndexLimitRoomTest).
 */
abstract class SavedThreadIndexLimitCases {
    protected fun thread(threadId: String, savedAt: Long, title: String = "title-$threadId") = SavedThread(
        threadId = threadId,
        boardId = "b",
        boardName = "board",
        title = title,
        storageId = buildThreadStorageId("b", threadId),
        thumbnailPath = null,
        savedAt = savedAt,
        postCount = 1,
        imageCount = 0,
        videoCount = 0,
        totalSize = 10L,
        status = SaveStatus.COMPLETED
    )

    internal suspend fun InMemoryFileSystem.saveFolder(base: String, thread: SavedThread) {
        writeString("$base/${thread.storageId}/metadata.json", "{}").getOrThrow()
    }

    /** The title is the first line of the opening post, which can be longer than the list reads back. */
    @Test
    fun aSaveWhoseTitleIsVeryLongStaysInTheList() = runBlocking {
        val files = InMemoryFileSystem()
        val repository = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
        val long = thread("1", savedAt = 100L, title = "あ".repeat(9_000))
        files.saveFolder(AUTO_SAVE_DIRECTORY, long)
        repository.addThreadToIndex(long, startedAtMillis = Long.MAX_VALUE).getOrThrow()

        val listed = repository.getAllThreads()
        assertEquals(listOf("1"), listed.map { it.threadId })
        assertEquals("あ".repeat(8_192), listed.single().title)
    }

    /**
     * Every writer of the list, with a title and a board name longer than the list reads back: each entry stays, cut.
     * The snapshot add and the update wrote them whole, and the entry was dropped on the next read.
     */
    @Test
    fun everyWriterKeepsAVeryLongTitleInTheList() = runBlocking {
        val writers: Map<String, suspend (SavedThreadRepository, SavedThread) -> Unit> = mapOf(
            "addThreadToIndex" to { repository, thread -> repository.addThreadToIndex(thread, startedAtMillis = Long.MAX_VALUE).getOrThrow() },
            "addThreadSnapshotToIndexKeepingComplete" to { repository, thread ->
                repository.addThreadSnapshotToIndexKeepingComplete(thread, Long.MAX_VALUE, null, null, keepCompleteRevision = false).getOrThrow()
            },
            "updateThread" to { repository, thread ->
                repository.addThreadToIndex(thread.copy(title = "short"), startedAtMillis = Long.MAX_VALUE).getOrThrow()
                repository.updateThread(thread).getOrThrow()
            },
            "saveIndex" to { repository, thread ->
                repository.saveIndex(SavedThreadIndex(listOf(thread), thread.totalSize, thread.savedAt)).getOrThrow()
            },
        )
        writers.forEach { (writer, write) ->
            val files = InMemoryFileSystem()
            val repository = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
            val long = thread("1", savedAt = 100L, title = "あ".repeat(9_000)).copy(boardName = "い".repeat(9_000))
            files.saveFolder(AUTO_SAVE_DIRECTORY, long)
            write(repository, long)
            val listed = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY).getAllThreads()
            assertEquals(listOf("1"), listed.map { it.threadId }, writer)
            assertEquals("あ".repeat(8_192), listed.single().title, writer)
            assertEquals("い".repeat(8_192), listed.single().boardName, writer)
        }
    }

    @Test
    fun autoSaveIndexDropsItsOldestSavesAtTheEntryCap() = runBlocking {
        val files = InMemoryFileSystem()
        val repository = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
        repository.indexEntryLimit = 3
        val saved = (1..3).map { thread("$it", savedAt = it * 100L) }
        saved.forEach {
            files.saveFolder(AUTO_SAVE_DIRECTORY, it)
            repository.addThreadToIndex(it, startedAtMillis = Long.MAX_VALUE).getOrThrow()
        }

        val newest = thread("4", savedAt = 400L)
        files.saveFolder(AUTO_SAVE_DIRECTORY, newest)
        repository.addThreadToIndex(newest, startedAtMillis = Long.MAX_VALUE).getOrThrow()

        assertEquals(listOf("4", "3", "2"), repository.getAllThreads().map { it.threadId })
        assertFalse(files.exists("$AUTO_SAVE_DIRECTORY/${saved.first().storageId}"))
        assertTrue(files.exists("$AUTO_SAVE_DIRECTORY/${newest.storageId}"))
    }

}

class SavedThreadIndexLimitTest : SavedThreadIndexLimitCases() {
    @Test
    fun autoSaveIndexDropsItsOldestSavesToStayReadable() = runBlocking {
        val files = InMemoryFileSystem()
        val repository = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
        repository.addThreadToIndex(thread("1", savedAt = 100L, title = "a".repeat(300)), startedAtMillis = Long.MAX_VALUE).getOrThrow()
        repository.addThreadToIndex(thread("2", savedAt = 200L, title = "b".repeat(300)), startedAtMillis = Long.MAX_VALUE).getOrThrow()
        repository.indexByteLimit = files.getFileSize("$AUTO_SAVE_DIRECTORY/index.json") + 50L

        repository.addThreadToIndex(thread("3", savedAt = 300L, title = "c".repeat(300)), startedAtMillis = Long.MAX_VALUE).getOrThrow()

        assertEquals(listOf("3", "2"), repository.getAllThreads().map { it.threadId })
        assertTrue(files.getFileSize("$AUTO_SAVE_DIRECTORY/index.json") <= repository.indexByteLimit)
    }

    @Test
    fun manualIndexRefusesToGrowPastItsCapInsteadOfWritingAnUnreadableIndex() = runBlocking {
        val files = InMemoryFileSystem()
        val repository = SavedThreadRepository(files, baseDirectory = MANUAL_SAVE_DIRECTORY)
        repository.indexEntryLimit = 2
        repository.addThreadToIndex(thread("1", savedAt = 100L), startedAtMillis = Long.MAX_VALUE).getOrThrow()
        repository.addThreadToIndex(thread("2", savedAt = 200L), startedAtMillis = Long.MAX_VALUE).getOrThrow()

        val failure = repository.addThreadToIndex(thread("3", savedAt = 300L), startedAtMillis = Long.MAX_VALUE).exceptionOrNull()

        assertIs<SavedThreadIndexLimitException>(failure)
        assertEquals(listOf("2", "1"), repository.getAllThreads().map { it.threadId })
    }

    @Test
    fun indexWrittenWithTooManyEntriesIsReadNotTreatedAsCorrupt() = runBlocking {
        val files = InMemoryFileSystem()
        val threads = (1..5).map { thread("$it", savedAt = it * 100L) }
        files.writeString(
            "$AUTO_SAVE_DIRECTORY/index.json",
            Json.encodeToString(SavedThreadIndex.serializer(), SavedThreadIndex(threads, 50L, 1L))
        ).getOrThrow()
        val repository = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
        repository.indexEntryLimit = 3

        assertEquals(listOf("5", "4", "3"), repository.getAllThreads().map { it.threadId })
        repository.addThreadToIndex(thread("6", savedAt = 600L), startedAtMillis = Long.MAX_VALUE).getOrThrow()
        assertEquals(listOf("6", "5", "4"), repository.getAllThreads().map { it.threadId })
    }

    @Test
    fun autoSaveFoldersOfEntriesDroppedFromAnOversizedIndexAreDeleted() = runBlocking {
        val files = InMemoryFileSystem()
        val threads = (1..5).map { thread("$it", savedAt = it * 100L) }
        threads.forEach { files.saveFolder(AUTO_SAVE_DIRECTORY, it) }
        files.writeString(
            "$AUTO_SAVE_DIRECTORY/index.json",
            Json.encodeToString(SavedThreadIndex.serializer(), SavedThreadIndex(threads, 50L, 1L))
        ).getOrThrow()
        val repository = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
        repository.indexEntryLimit = 3

        assertEquals(listOf("5", "4", "3"), repository.getAllThreads().map { it.threadId })

        withTimeout(5_000L) {
            while (files.exists("$AUTO_SAVE_DIRECTORY/${threads[0].storageId}") ||
                files.exists("$AUTO_SAVE_DIRECTORY/${threads[1].storageId}")
            ) {
                delay(10L)
            }
        }
        threads.drop(2).forEach { kept ->
            assertTrue(files.exists("$AUTO_SAVE_DIRECTORY/${kept.storageId}/metadata.json"))
        }
    }

    /**
     * A folder is queued for its clean-up once in the process and leaves the queue when the clean-up ends: the queue was
     * a set of each repository that only grew, and a repository is made for every manual save.
     */
    @Test
    fun aDroppedFolderLeavesTheQueueOnceItsCleanUpEnds() = runBlocking {
        val files = InMemoryFileSystem()
        val threads = (1..5).map { thread("$it", savedAt = it * 100L) }
        threads.forEach { files.saveFolder(AUTO_SAVE_DIRECTORY, it) }
        files.writeString(
            "$AUTO_SAVE_DIRECTORY/index.json",
            Json.encodeToString(SavedThreadIndex.serializer(), SavedThreadIndex(threads, 50L, 1L))
        ).getOrThrow()
        val repository = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
        repository.indexEntryLimit = 3
        repository.getAllThreads()

        withTimeout(5_000L) {
            while (files.exists("$AUTO_SAVE_DIRECTORY/${threads[1].storageId}") || SavedThreadCleanups.queuedForTest() > 0) {
                delay(10L)
            }
        }
        assertEquals(0, SavedThreadCleanups.queuedForTest())
    }

    @Test
    fun manualFoldersOfEntriesDroppedFromAnOversizedIndexAreKept() = runBlocking {
        val files = InMemoryFileSystem()
        val threads = (1..3).map { thread("$it", savedAt = it * 100L) }
        threads.forEach { files.saveFolder(MANUAL_SAVE_DIRECTORY, it) }
        files.writeString(
            "$MANUAL_SAVE_DIRECTORY/index.json",
            Json.encodeToString(SavedThreadIndex.serializer(), SavedThreadIndex(threads, 30L, 1L))
        ).getOrThrow()
        val repository = SavedThreadRepository(files, baseDirectory = MANUAL_SAVE_DIRECTORY)
        repository.indexEntryLimit = 2

        assertEquals(listOf("3", "2"), repository.getAllThreads().map { it.threadId })
        delay(100L)

        // Still recoverable with recoverUnindexedThreads.
        assertTrue(files.exists("$MANUAL_SAVE_DIRECTORY/${threads[0].storageId}/metadata.json"))
    }
}
