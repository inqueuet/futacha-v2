package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.repository.buildThreadStorageId
import com.valoser.futacha.shared.ui.board.buildManualThreadSaveStorageOptions
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.FileWriteSink
import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A save of a thread that was saved before never takes away what only the earlier save holds: every file the earlier
 * record names (and that is there) is named by the record that replaces it, whatever the new save asks for, whether the
 * server still has the files, whether the page came whole, and whether it goes to the same folder or to a new one.
 */
class ThreadSaveKeepsEarlierCopyTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val web = "https://may.2chan.net/b"
    private val posts = (1..3).map { n ->
        val name = if (n == 3) "3.mp4" else "$n.jpg"
        Post(n.toString(), order = n, author = null, subject = null, timestamp = "t", messageHtml = "body $n",
            imageUrl = "$web/src/$name", thumbnailUrl = "$web/thumb/${n}s.jpg")
    }

    private enum class Asks { EVERYTHING, THUMBNAILS, NO_PICTURES }

    private fun List<Post>.asking(asks: Asks) = map {
        it.copy(imageUrl = it.imageUrl.takeIf { asks == Asks.EVERYTHING }, thumbnailUrl = it.thumbnailUrl.takeIf { asks != Asks.NO_PICTURES })
    }

    private suspend fun save(
        fs: FileSystem, posts: List<Post>, options: ThreadSaveStorageOptions, serverHasFiles: Boolean = true,
        isTruncated: Boolean = false, requests: MutableList<String> = mutableListOf()
    ) = FakeHttp(HttpStack.OkHttp) { request ->
        synchronized(requests) { requests += request.encodedPath }
        if (serverHasFiles) respond("file ${request.encodedPath}") else respond("gone", 404)
    }.let { client ->
        try {
            ThreadSaveService(client.http, fs).saveThread("1", "b", "may/b", "$web/", "title", null, posts,
                isTruncated = isTruncated, baseDirectory = "saves", writeMetadata = true,
                rawHtmlOptions = RawHtmlSaveOptions(enable = false), storageOptions = options)
        } finally { client.close() }
    }

    private suspend fun FileSystem.record(folder: String): SavedThreadMetadata =
        json.decodeFromString(readString("saves/$folder/metadata.json").getOrThrow())

    private fun sameFolder() = ThreadSaveStorageOptions("own", clearExistingOutput = false, reuseExistingMedia = true, pruneUnreferencedExistingMedia = true)
    private fun nextGeneration() = ThreadSaveStorageOptions("next", clearExistingOutput = true, seedFromStorageId = "own")

    @Test fun nothingTheEarlierSaveHoldsIsLostByALaterOne() = runBlocking {
        var tried = 0
        for (asks in Asks.entries) for (serverHasFiles in listOf(true, false)) for (cut in listOf(true, false)) for (generation in listOf(true, false)) {
            val fs = InMemoryFileSystem()
            save(fs, posts, sameFolder()).getOrThrow()
            val earlier = fs.record("own").posts.associate { it.id to it.savedFilePaths().toSet() }
            assertTrue(earlier.values.all { it.size == 2 }, "the first save must hold every file: $earlier")
            val saved = save(fs, (if (cut) posts.take(2) else posts).asking(asks), if (generation) nextGeneration() else sameFolder(),
                serverHasFiles, isTruncated = cut).getOrThrow()
            val case = "$asks server=$serverHasFiles cut=$cut generation=$generation"
            val folder = if (generation) "next" else "own"
            val now = fs.record(folder)
            assertEquals(earlier, now.posts.associate { it.id to it.savedFilePaths().toSet() }, case)
            earlier.values.flatten().forEach { assertTrue(fs.exists("saves/$folder/$it"), "$case lost $it") }
            assertEquals(listOf("1", "2", "3"), now.posts.map { it.id }, case)
            assertEquals(3, saved.postCount, case)
            assertEquals(2 to 1, saved.imageCount to saved.videoCount, case)
            tried++
        }
        assertEquals(24, tried)
    }

    /** What the earlier record names and is gone (removed to make room) is not named again. */
    @Test fun aFileThatIsGoneIsNotNamedAgain() = runBlocking {
        val fs = InMemoryFileSystem()
        save(fs, posts, sameFolder()).getOrThrow()
        fs.delete("saves/own/b/src/1.jpg").getOrThrow()
        save(fs, posts.asking(Asks.NO_PICTURES), sameFolder()).getOrThrow()
        val first = fs.record("own").posts.first()
        assertEquals(listOf("b/thumb/1s.jpg"), first.savedFilePaths())
    }

    /** A new generation that cannot take the earlier one's file over fails, so the index goes on naming the earlier one. */
    @Test fun aGenerationThatCannotTakeAFileOverIsNotSaved() = runBlocking {
        val disk = InMemoryFileSystem()
        save(disk, posts, sameFolder()).getOrThrow()
        val full = object : FileSystem by disk {
            override suspend fun linkOrCopy(fromPath: String, toPath: String): Result<Unit> =
                if (toPath.endsWith("/src/1.jpg")) Result.failure(java.io.IOException("No space left")) else disk.linkOrCopy(fromPath, toPath)
        }
        val failure = assertNotNull(save(full, posts, nextGeneration(), serverHasFiles = false).exceptionOrNull())
        assertTrue(failure is EarlierSaveKeptException, "$failure")
        assertTrue(disk.exists("saves/own/b/src/1.jpg"))
        assertTrue(!disk.exists("saves/next/metadata.json"))
    }

    /** The folder a page save writes into is the one the list of saves names, also one an older version made. */
    @Test fun aPageSaveGoesIntoTheFolderTheListNames() = runBlocking {
        val fs = InMemoryFileSystem()
        assertEquals(buildThreadStorageId("b", "1"), buildManualThreadSaveStorageOptions(fs, "b", "1", null, "saves").storageIdOverride)
        val saved = save(fs, posts, ThreadSaveStorageOptions("made_by_an_older_version")).getOrThrow()
        SavedThreadRepository(fs, "saves").addThreadToIndex(saved, saved.savedAt).getOrThrow()
        val options = buildManualThreadSaveStorageOptions(fs, "b", "1", null, "saves")
        assertEquals("made_by_an_older_version", options.storageIdOverride)
        val again = save(fs, posts.asking(Asks.NO_PICTURES), options, serverHasFiles = false).getOrThrow()
        SavedThreadRepository(fs, "saves").addThreadToIndex(again, again.savedAt).getOrThrow()
        assertEquals(6, fs.record("made_by_an_older_version").posts.sumOf { it.savedFilePaths().size })
    }

    /** A destination that takes nothing more ends the save after a few files, instead of fetching every one of them. */
    @Test fun aFullDestinationStopsTheSave() = runBlocking {
        val disk = InMemoryFileSystem()
        val full = object : FileSystem by disk {
            override suspend fun writeIntoNewFile(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit): Result<Boolean> =
                if (relativePath.endsWith(".jpg")) runCatching {
                    block(object : FileWriteSink {
                        override suspend fun write(bytes: ByteArray, offset: Int, length: Int) = throw java.io.IOException("No space left on device")
                    })
                    true
                } else disk.writeIntoNewFile(base, relativePath, block)
        }
        val many = (1..60).map { n -> posts[0].copy(id = "$n", imageUrl = "$web/src/$n.jpg", thumbnailUrl = null) }
        val requests = mutableListOf<String>()
        val failure = assertNotNull(save(full, many, sameFolder(), requests = requests).exceptionOrNull())
        assertTrue(failure is MediaSaveDestinationException, "$failure")
        assertTrue(requests.distinct().size <= 2 * ThreadSaveService.DEFAULT_MAX_PARALLEL_DOWNLOADS, "${requests.distinct().size} files were fetched for a full disk")
    }

    /** An older save a killed clean-up left under the thread's own folder name does not hide the one the index names. */
    @Test fun theSaveTheIndexNamesIsOpenedBeforeALeftOne() = runBlocking {
        val fs = InMemoryFileSystem()
        save(fs, posts.take(1), ThreadSaveStorageOptions(buildThreadStorageId("b", "1"))).getOrThrow()
        val newer = save(fs, posts, ThreadSaveStorageOptions("newer")).getOrThrow()
        val repository = SavedThreadRepository(fs, "saves")
        repository.saveIndex(com.valoser.futacha.shared.model.SavedThreadIndex(listOf(newer), 1L, 1L)).getOrThrow()
        assertEquals(3, repository.loadThreadMetadata("1", "b").getOrThrow().posts.size)
    }
}
