package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.repository.buildThreadStorageId
import com.valoser.futacha.shared.testing.NeverCalled
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every saved thread is deleted while one of them is being saved again into its folder, held at each write of the save.
 * The save held no lock, so the deletion removed its folder under it: the list then named a thread with nothing behind it.
 * Whatever the order, a thread the list names has its text, and one it does not name left no folder.
 */
class DeleteAllBesideASaveTest {
    @get:Rule val never = NeverCalled()
    private val root = "saved_threads"
    private val folder = buildThreadStorageId("b", "123")

    private suspend fun save(files: FileSystem, repository: SavedThreadRepository, title: String) =
        ThreadSaveService(FakeHttp(HttpStack.OkHttp) { if (it.url.endsWith("/res/123.htm")) respondError(404) else never("no media to fetch: ${it.url}") }.http, files).saveThread(
            threadId = "123", boardId = "b", boardName = "二次元裏", boardUrl = "https://may.2chan.net/b/futaba.php", title = title,
            expiresAtLabel = null,
            posts = listOf(Post(id = "1", order = 1, author = null, subject = null, timestamp = "t", messageHtml = title, imageUrl = null, thumbnailUrl = null)),
            isTruncated = false, baseDirectory = root, writeMetadata = true,
            storageOptions = ThreadSaveStorageOptions(storageIdOverride = folder, clearExistingOutput = false),
            whenWritten = { repository.addThreadToIndex(it, startedAtMillis = Long.MAX_VALUE).getOrThrow() }
        )

    /** The names of the thread's files (the copy kept of an earlier record is not one of the save's). */
    private fun madeIn(files: InMemoryFileSystem): Set<String> = files.allFilePaths().filter { "/$folder/" in it && !it.endsWith(".backup") }
        .map { it.substringAfter("/$folder/") }.toSet()

    @Test fun aThreadTheListNamesAlwaysHasItsText() = runBlocking {
        var heldAt = 0
        val whole = InMemoryFileSystem().let { save(it, SavedThreadRepository(it, root), "whole").getOrThrow(); madeIn(it) }
        assertTrue(whole.size > 1, "a saved thread is a record and its page: $whole")
        for (step in 0..40) {
            val stored = InMemoryFileSystem()
            save(stored, SavedThreadRepository(stored, root), "first").getOrThrow()
            var writes = 0
            var armed = true
            val reached = CompletableDeferred<Unit>()
            val goOn = CompletableDeferred<Unit>()
            suspend fun hold(path: String) {
                if (!armed || folder !in path || writes++ != step) return
                armed = false
                reached.complete(Unit)
                goOn.await()
            }
            val files = object : FileSystem by stored {
                override suspend fun createDirectory(path: String): Result<Unit> { hold(path); return stored.createDirectory(path) }
                override suspend fun writeString(path: String, content: String): Result<Unit> { hold(path); return stored.writeString(path, content) }
                override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> { hold(path); return stored.writeBytes(path, bytes) }
            }
            val repository = SavedThreadRepository(files, root)
            withTimeout(60_000) {
                val saving = async(Dispatchers.Default) { save(files, repository, "again") }
                val ended = async(Dispatchers.Default) { saving.join(); reached.complete(Unit) }
                reached.await()
                val held = !saving.isCompleted
                val deleting = async(Dispatchers.Default) { SavedThreadRepository(stored, root).deleteAllThreads() }
                // The deletion waits for the save, or (were it not to) ends here: 30 ms were too short for it on a busy machine.
                val _ = withTimeoutOrNull(1_000) { deleting.join() } // reason: both are looked at below
                goOn.complete(Unit)
                val _ = saving.await() // reason: a save refused beside the deletion is right; the files say the rest
                val _ = deleting.await()
                ended.await()
                if (held) heldAt++
            }
            val listed = SavedThreadRepository(stored, root).getAllThreads().map { it.threadId }
            val left = madeIn(stored)
            // Its page too, not its record alone: a record written after the deletion stood for a page the deletion took.
            assertEquals(if (listed.isEmpty()) emptySet() else whole, left, "held at write $step, listed: $listed")
            if (armed) break
        }
        assertTrue(heldAt > 0, "the save was held at none of its writes")
    }
}
