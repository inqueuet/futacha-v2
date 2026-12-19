package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.state.room.savedthread.RoomSavedThreadIndexFixture
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock

/**
 * A save that began before the person deleted its thread, or all saved threads, is never indexed when it ends after
 * the delete, by every way of deleting, and its folder does not stay behind; a save begun after the delete is kept. The
 * delete recorded nothing for the index to check, so the save came back once it ended.
 */
abstract class SavedThreadDeleteBeforeSaveCases {
    private enum class Delete { THREAD, THREAD_AND_LOAD_THE_INDEX, ALL }

    private fun saved(threadId: String, savedAt: Long) = SavedThread(
        threadId = threadId, boardId = "b", boardName = "board", title = "title-$threadId",
        storageId = buildThreadStorageId("b", threadId), thumbnailPath = null, savedAt = savedAt, postCount = 1,
        imageCount = 0, videoCount = 0, totalSize = 10L, status = SaveStatus.COMPLETED,
    )

    private fun now() = Clock.System.now().toEpochMilliseconds()

    @Test fun aSaveBegunBeforeADeleteIsNeverIndexedAfterIt() = runBlocking {
        for (delete in Delete.entries) {
            val fileSystem = InMemoryFileSystem()
            val repository = SavedThreadRepository(fileSystem, baseDirectory = "saved_threads")
            val earlier = saved("1", savedAt = 100L)
            repository.addThreadToIndex(earlier, startedAtMillis = Long.MAX_VALUE).getOrThrow()
            fileSystem.writeString("saved_threads/${earlier.storageId}/metadata.json", "{}").getOrThrow()

            // The person saves the thread again (and, for a delete of all, a thread never saved before) ...
            val begun = now()
            val again = saved("1", savedAt = begun)
            val first = saved("2", savedAt = begun)
            delay(3)
            // ... and deletes it while the save runs.
            when (delete) {
                Delete.THREAD -> repository.deleteThread("1", "b").getOrThrow()
                Delete.THREAD_AND_LOAD_THE_INDEX -> repository.deleteThreadAndLoadIndex("1", "b").getOrThrow().let { }
                Delete.ALL -> repository.deleteAllThreads().getOrThrow()
            }
            // The save writes its files and ends.
            fileSystem.writeString("saved_threads/${again.storageId}/metadata.json", "{}").getOrThrow()
            val indexedAgain = repository.addThreadToIndex(again, startedAtMillis = begun)
            assertTrue(indexedAgain.isFailure, "$delete: the save begun before the delete was indexed")
            assertTrue(!fileSystem.exists("saved_threads/${again.storageId}"), "$delete: its folder stayed")
            if (delete == Delete.ALL) {
                fileSystem.writeString("saved_threads/${first.storageId}/metadata.json", "{}").getOrThrow()
                assertTrue(repository.addThreadToIndex(first, startedAtMillis = begun).isFailure, "$delete: a first save")
            }
            assertEquals(emptyList(), repository.getAllThreads(), "$delete")

            // A save the person begins after the delete is kept.
            delay(3)
            val after = now()
            val later = saved("1", savedAt = after)
            fileSystem.writeString("saved_threads/${later.storageId}/metadata.json", "{}").getOrThrow()
            repository.addThreadToIndex(later, startedAtMillis = after).getOrThrow()
            assertEquals(listOf("1"), repository.getAllThreads().map { it.threadId }, "$delete")
        }
    }

    @Test fun aDeleteOfOneThreadLeavesTheSavesOfOthers() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val repository = SavedThreadRepository(fileSystem, baseDirectory = "saved_threads")
        repository.addThreadToIndex(saved("1", savedAt = 100L), startedAtMillis = Long.MAX_VALUE).getOrThrow()
        val begun = now()
        delay(3)
        repository.deleteThread("1", "b").getOrThrow()
        val other = saved("2", savedAt = begun)
        fileSystem.writeString("saved_threads/${other.storageId}/metadata.json", "{}").getOrThrow()
        repository.addThreadToIndex(other, startedAtMillis = begun).getOrThrow()
        assertEquals(listOf("2"), repository.getAllThreads().map { it.threadId })
    }
}

class SavedThreadDeleteBeforeSaveTest : SavedThreadDeleteBeforeSaveCases()

/** The same cases on the auto-save index tables. */
@RunWith(RobolectricTestRunner::class)
class SavedThreadDeleteBeforeSaveRoomTest : SavedThreadDeleteBeforeSaveCases() {
    private val tables = RoomSavedThreadIndexFixture("saved-thread-delete-before-save-room")

    @BeforeTest fun useTables() = tables.install()

    @AfterTest fun closeTables() = tables.close()
}
