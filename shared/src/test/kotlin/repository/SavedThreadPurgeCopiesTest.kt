package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedPost
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.util.FileReadSource
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The deletion of one or several threads ([SavedThreadRepository.purgeThreadStorage],
 * [SavedThreadRepository.purgeThreadsStorage], and the background ones that look only at the names) removes the copies it
 * finds only once each is looked at under its lock: never another board's thread of the same number, never a folder a
 * save after the deletion wrote, never by an owner remembered from before; a copy whose owner cannot be read is left and
 * the deletion says so. Checked on the files.
 */
class SavedThreadPurgeCopiesTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val root = "autosaved_threads"

    private suspend fun FileSystem.putThread(storageId: String, threadId: String, boardId: String, savedAt: Long = 100L) {
        writeString("$root/$storageId/metadata.json", json.encodeToString(SavedThreadMetadata.serializer(), metadata(storageId, threadId, boardId, savedAt)))
            .getOrThrow()
        writeString("$root/$storageId/media.bin", "body of $threadId").getOrThrow()
    }

    private suspend fun FileSystem.has(storageId: String) = exists("$root/$storageId/media.bin")

    @Test fun aNumberOnlyFolderIsRemovedOnlyWhenItsMetadataNamesTheSameBoard() = runBlocking {
        val files = InMemoryFileSystem()
        val repo = SavedThreadRepository(files, root)
        // Also one saved with a time ahead of the clock (the clock set back since): a time proves no later save.
        for (savedAt in listOf(100L, kotlin.time.Clock.System.now().toEpochMilliseconds() + 3_600_000L)) {
            files.putThread("123", "123", "otherboard", savedAt = savedAt)
            repo.purgeThreadStorage("123", "b").getOrThrow()
            assertTrue(files.has("123"), "another board's thread of the same number was deleted (saved at $savedAt)")
        }

        files.putThread("456", "456", "b")
        repo.purgeThreadStorage("456", "b").getOrThrow()
        assertTrue(!files.has("456"), "the thread's own number-only folder stayed")
    }

    @Test fun aFolderOfAnOlderBuildThatNamesNoBoardIsLeftAndTold() = runBlocking {
        val files = InMemoryFileSystem()
        files.putThread("789", "789", "")
        val result = SavedThreadRepository(files, root).purgeThreadStorage("789", "b")
        assertTrue(result.isFailure, "a copy not known to be anyone's was passed over in silence")
        assertTrue(files.has("789"))
    }

    /** Saved again while the deletion looks for copies: indexed, or written and not yet indexed, it is kept. */
    @Test fun aSaveOfTheSameThreadDuringTheSearchForCopiesIsKept() = runBlocking {
        for (indexedYet in listOf(true, false)) {
            val files = InMemoryFileSystem()
            val current = buildThreadStorageId("b", "1")
            files.putThread(current, "1", "b")
            var saved = false
            lateinit var saver: SavedThreadRepository
            val fs = object : FileSystem by files {
                override suspend fun listFiles(directory: String): List<String> {
                    val listing = files.listFiles(directory)
                    if (directory.trimEnd('/') == root && !saved) {
                        saved = true
                        delay(5)
                        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
                        // An indexed save keeps it whatever its time says (here one from before a clock set back).
                        val savedAt = if (indexedYet) 50L else now
                        files.putThread(current, "1", "b", savedAt = savedAt)
                        if (indexedYet) saver.addThreadToIndex(thread(current, "1", savedAt), startedAtMillis = now).getOrThrow()
                        delay(5)
                    }
                    return listing
                }
            }
            val repo = SavedThreadRepository(fs, root)
            saver = SavedThreadRepository(files, root)
            repo.addThreadToIndex(thread(current, "1", 100L), startedAtMillis = 100L).getOrThrow()
            repo.purgeThreadStorage("1", "b").getOrThrow()
            assertTrue(saved, "the save ran during the search")
            assertTrue(files.has(current), "indexed=$indexedYet: the save made after the deletion was removed")
        }
    }

    /** A copy under another name whose metadata cannot be read once is still found; one that cannot be read at all is told. */
    @Test fun aCopyWhoseMetadataFailsToReadIsNotPassedOver() = runBlocking {
        for (failures in listOf(1, Int.MAX_VALUE)) {
            val files = InMemoryFileSystem()
            files.putThread("copy_x", "1", "b")
            var left = failures
            val fs = object : FileSystem by files {
                override suspend fun <T> readByteStream(path: String, block: suspend (FileReadSource) -> T): Result<T> {
                    if (path == "$root/copy_x/metadata.json" && left > 0) {
                        left--
                        return Result.failure(java.io.IOException("read failed"))
                    }
                    return files.readByteStream(path, block)
                }
            }
            val result = SavedThreadRepository(fs, root).purgeThreadStorage("1", "b")
            if (failures == 1) {
                assertTrue(result.isSuccess, "$result")
                assertTrue(!files.has("copy_x"), "a copy whose metadata failed to read once stayed")
            } else {
                assertTrue(result.isFailure, "a copy that could not be checked was reported as deleted")
                assertTrue(files.has("copy_x"))
            }
        }
    }

    /** A folder name taken by another thread after a scan learnt its owner: the owner read now decides. */
    @Test fun anOwnerLearntBeforeTheFolderWasTakenAgainDoesNotDecide() = runBlocking {
        val files = InMemoryFileSystem()
        val times = HashMap<String, Long>()
        var clock = 0L
        val fs = object : FileSystem by files {
            override suspend fun writeString(path: String, content: String): Result<Unit> {
                times[path.trimStart('/')] = ++clock
                return files.writeString(path, content)
            }
            override suspend fun lastModifiedMillis(path: String): Long? = times[path.trimStart('/')]
        }
        fs.putThread("archive_1", "2", "b")
        val repo = SavedThreadRepository(fs, root)
        // A scan learns that archive_1 holds thread 2.
        repo.purgeThreadStorage("3", "b").getOrThrow()
        assertTrue(files.has("archive_1"))
        // The folder now holds thread 1.
        fs.putThread("archive_1", "1", "b")
        repo.purgeThreadStorage("1", "b").getOrThrow()
        assertTrue(!files.has("archive_1"), "the owner remembered from before kept the deleted thread's copy")
    }

    /** Several threads at once find every copy a deletion of each of them finds. */
    @Test fun deletingSeveralFindsWhatDeletingEachFinds() = runBlocking {
        suspend fun setUp(files: InMemoryFileSystem) {
            files.putThread("copy_1", "1", "b")
            files.putThread("copy_2", "2", "b")
            files.putThread("2", "2", "b")
            files.putThread("2b", "2", "otherboard")
        }
        val each = InMemoryFileSystem().also { setUp(it) }
        SavedThreadRepository(each, root).let { repo ->
            repo.purgeThreadStorage("1", "b").getOrThrow()
            repo.purgeThreadStorage("2", "b").getOrThrow()
        }
        val together = InMemoryFileSystem().also { setUp(it) }
        SavedThreadRepository(together, root).purgeThreadsStorage(listOf("1" to "b", "2" to "b")).getOrThrow()
        assertEquals(each.allFilePaths().sorted(), together.allFilePaths().sorted())
        assertEquals(listOf("2b"), listOf("copy_1", "copy_2", "2", "2b").filter { together.has(it) })
    }

    private fun thread(storageId: String, threadId: String, savedAt: Long) = SavedThread(
        threadId = threadId, boardId = "b", boardName = "board", title = "t", storageId = storageId, thumbnailPath = null,
        savedAt = savedAt, postCount = 1, imageCount = 0, videoCount = 0, totalSize = 10L, status = SaveStatus.COMPLETED
    )

    private fun metadata(storageId: String, threadId: String, boardId: String, savedAt: Long) = SavedThreadMetadata(
        threadId = threadId,
        boardId = boardId,
        boardName = "board",
        boardUrl = "https://may.2chan.net/b/futaba.php",
        title = "t",
        storageId = storageId,
        savedAt = savedAt,
        expiresAtLabel = null,
        posts = listOf(
            SavedPost(
                id = "1", order = 1, author = null, subject = null, timestamp = "24/01/01(月)00:00:00",
                messageHtml = "body", originalImageUrl = null, localImagePath = null, originalVideoUrl = null,
                localVideoPath = null, originalThumbnailUrl = null, localThumbnailPath = null
            )
        ),
        totalSize = 10L
    )
}
