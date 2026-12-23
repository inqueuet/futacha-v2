package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.service.ThreadSaveService
import com.valoser.futacha.shared.service.ThreadSaveStorageOptions
import com.valoser.futacha.shared.testing.NeverCalled
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule

/**
 * The resume of a purge that was cut short, beside a save of one of the folders it left. The screen's auto-save writes
 * its folder under the storage lock and indexes it only after letting the lock go: a resume that ran in between saw no
 * index row and deleted the folder, and the save was indexed with nothing behind it. Checked on the files on disk.
 */
class SavedThreadPurgeResumeBesideASaveTest {
    @get:Rule val never = NeverCalled()

    private val json = Json { ignoreUnknownKeys = true }
    private val root = "autosaved_threads"
    private val marker = "private/.autosaved_threads.purge-cutoff"
    private val stable = buildThreadStorageId("b", "123")
    private val other = buildThreadStorageId("b", "456")
    private val unreadable = buildThreadStorageId("b", "789")

    /** A purge of [files] that recorded its leftovers and emptied the index, then could not delete the root. */
    private suspend fun aPurgeCutShort(files: InMemoryFileSystem) {
        val first = SavedThreadRepository(object : FileSystem by files {}, root)
        listOf("123" to stable, "456" to other).forEach { (threadId, storageId) ->
            files.writeString("$root/$storageId/metadata.json", json.encodeToString(SavedThreadMetadata.serializer(), metadata(threadId, storageId))).getOrThrow()
            files.writeString("$root/$storageId/media.bin", "old-$threadId").getOrThrow()
            first.addThreadToIndex(thread(threadId, storageId), startedAtMillis = Long.MAX_VALUE).getOrThrow()
        }
        // Written by a save of this process before the purge began: deleted with the rest.
        FoldersWrittenSincePurge.note(buildThreadStorageLockKey(other, root))
        files.writeString("$root/$unreadable/metadata.json", "{\"threadId\":").getOrThrow()
        files.writeString("$root/$unreadable/media.bin", "unknown").getOrThrow()
        val failing = object : FileSystem by files {
            override suspend fun deleteRecursively(path: String): Result<Unit> =
                if (path == root) Result.failure(java.io.IOException("storage failure")) else files.deleteRecursively(path)
        }
        assertTrue(SavedThreadRepository(failing, root).purgeAllStorage().isFailure)
        assertTrue(files.exists(marker), "the purge left its record")
    }

    @Test fun aSaveWrittenAndNotYetIndexedIsKeptByTheResume() = runBlocking {
        val files = InMemoryFileSystem()
        aPurgeCutShort(files)
        // The next start: the screen's auto-save of 123 writes its folder under the lock and lets the lock go.
        val process = object : FileSystem by files {}
        val next = SavedThreadRepository(process, root)
        var written: SavedThread? = null
        val saveStartedAt = kotlin.time.Clock.System.now().toEpochMilliseconds()
        ThreadStorageLockRegistry.withFolderOfAnAutoSave(buildThreadStorageLockKey(stable, root)) {
            ThreadSaveService(FakeHttp(HttpStack.OkHttp) { if (it.url.endsWith("/res/123.htm")) respondError(404) else never("no media to fetch: ${it.url}") }.http, process).saveThread(
                threadId = "123",
                boardId = "b",
                boardName = "二次元裏",
                boardUrl = "https://may.2chan.net/b/futaba.php",
                title = "new save",
                expiresAtLabel = null,
                posts = listOf(Post(id = "1", order = 1, author = null, subject = null, timestamp = "t", messageHtml = "new", imageUrl = null, thumbnailUrl = null)),
                isTruncated = false, baseDirectory = root,
                writeMetadata = true,
                storageOptions = ThreadSaveStorageOptions(
                    storageIdOverride = stable,
                    clearExistingOutput = false,
                    reuseExistingMedia = true,
                    pruneUnreferencedExistingMedia = true
                ),
                whenWritten = { written = it }
            ).getOrThrow()
        }
        // Held between letting the lock go and indexing: the resume runs now.
        val _ = next.loadThreadMetadata("1", "x") // reason: only starts the resume
        next.awaitInterruptedPurgeResume()

        val metadataNow = files.readString("$root/$stable/metadata.json").getOrNull()
        assertTrue(metadataNow != null && "new save" in metadataNow, "the save's folder was deleted by the resume: $metadataNow")
        assertTrue(!files.exists("$root/$other/media.bin"), "the resume deleted what the purge left")
        // A metadata.json that cannot be read is not known to be what the purge listed: left as it is, still hidden.
        assertEquals("unknown", files.readString("$root/$unreadable/media.bin").getOrNull(), "a folder with unreadable metadata was deleted")
        assertTrue(next.loadThreadMetadata("789", "b").isFailure)

        next.addThreadToIndex(requireNotNull(written), startedAtMillis = saveStartedAt).getOrThrow()
        assertEquals(listOf("123"), next.getAllThreads().map { it.threadId })
        assertTrue("new save" in next.loadThreadMetadata("123", "b").getOrThrow().title)
    }

    private fun metadata(threadId: String, storageId: String) = SavedThreadMetadata(
        threadId = threadId,
        boardId = "b",
        boardName = "二次元裏",
        boardUrl = "https://may.2chan.net/b/futaba.php",
        title = "old $threadId",
        storageId = storageId,
        savedAt = 100L,
        expiresAtLabel = null,
        posts = emptyList(),
        totalSize = 1L
    )

    private fun thread(threadId: String, storageId: String) = SavedThread(
        threadId = threadId,
        boardId = "b",
        boardName = "二次元裏",
        title = "old $threadId",
        storageId = storageId,
        thumbnailPath = null,
        savedAt = 100L,
        postCount = 0,
        imageCount = 0,
        videoCount = 0,
        totalSize = 1L,
        status = SaveStatus.COMPLETED
    )
}
