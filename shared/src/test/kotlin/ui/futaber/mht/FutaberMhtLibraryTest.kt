package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.ui.futaber.FutaberThreadRef
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FutaberMhtLibraryTest {
    private val board = BoardSummary("may27", "ねこ", "", "https://may.2chan.net/27/", "")
    private val ref = FutaberThreadRef("may27", "324989", "うちの子です チョビたん：1歳", "", 2)
    private val thumb = ByteArray(300) { (it % 251).toByte() } .also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[2] = 0xFF.toByte() }
    private val full = ByteArray(900) { (it % 241).toByte() } .also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[2] = 0xFF.toByte() }
    private val page = ThreadPage(
        threadId = "324989", boardTitle = null, expiresAtLabel = null, deletedNotice = null,
        posts = listOf(
            Post("324989", 0, null, "題", "26/08/31(月)07:49:43", "ID:aaa", "本文<br>2行目", "https://may.2chan.net/27/src/1.jpg", "https://may.2chan.net/27/thumb/1s.jpg"),
            Post("325000", 1, null, null, "26/09/01(火)08:00:00", null, "返信", null, null)
        )
    )
    private val requested = java.util.Collections.synchronizedList(mutableListOf<String>())

    private fun client(failFull: Boolean = false) = FakeHttp(HttpStack.OkHttp) { request ->
        val url = request.url
        requested += url
        when {
            url.endsWith("/thumb/1s.jpg") -> respond(thumb, 200, mapOf("Content-Type" to "image/jpeg"))
            url.endsWith("/src/1.jpg") && !failFull -> respond(full, 200, mapOf("Content-Type" to "image/jpeg"))
            else -> respond("", 404)
        }
    }

    @Test
    fun theFileNameKeepsTwoBoardsOfOneHostApart() {
        assertEquals("may_2chan_net-27-324989.mht", FutaberMhtLibrary.fileNameFor(board, "324989"))
        val other = board.copy(url = "https://may.2chan.net/b/")
        assertEquals("may_2chan_net-b-324989.mht", FutaberMhtLibrary.fileNameFor(other, "324989"))
        // Two hosts that share a first label no longer share a name.
        val elsewhere = board.copy(url = "https://may.example.org/27/")
        assertEquals("may_example_org-27-324989.mht", FutaberMhtLibrary.fileNameFor(elsewhere, "324989"))
        // The name before the host was used whole is still known, to find the files saved so.
        assertEquals("may-27-324989.mht", FutaberMhtLibrary.legacyFileNameFor(board.url, "324989"))
        assertEquals("may-27-324989.mht", FutaberMhtLibrary.legacyFileNameFor(elsewhere.url, "324989"))
    }

    @Test
    fun picturesAreThumbnailsFirstWithFullSizeOnlyWhenAskedAndNoAddressTwice() {
        val posts = page.posts + page.posts[0].copy(id = "9")
        assertEquals(listOf("https://may.2chan.net/27/thumb/1s.jpg"), FutaberMhtLibrary.pictureAddresses(posts, fullImages = false))
        assertEquals(
            listOf("https://may.2chan.net/27/thumb/1s.jpg", "https://may.2chan.net/27/src/1.jpg"),
            FutaberMhtLibrary.pictureAddresses(posts, fullImages = true)
        )
    }

    @Test
    fun aSavedThreadIsListedOpenedSharedAndDeleted() = runBlocking {
        val fs = MhtTestFileSystem()
        val library = FutaberMhtLibrary(fs, client().http)
        val saved = library.save(board, ref, page, fullImages = true, nowMillis = 1_790_000_000_000L).getOrThrow()
        assertEquals("may_2chan_net-27-324989.mht", saved.entry.fileName)
        assertEquals(2, saved.pictureCount)
        assertEquals(0, saved.missingPictures)

        val list = library.list()
        assertEquals(1, list.size)
        val entry = list.single()
        assertEquals("うちの子です チョビたん：1歳", entry.title)
        assertEquals("ねこ", entry.boardName)
        assertEquals("324989", entry.threadId)
        assertEquals(2, entry.postCount)
        assertTrue(entry.withFullImages)
        assertEquals(1_790_000_000_000L, entry.savedAtMillis)
        assertContentEquals(thumb, library.thumbnail(entry))
        assertTrue(entry.sizeBytes > 1000)

        val opened = library.open(entry).getOrThrow()
        assertEquals(2, opened.page.posts.size)
        assertEquals("本文<br>2行目", opened.page.posts[0].messageHtml)
        // The pictures now point at copies on this device, and the bytes are the ones that were saved.
        val thumbPath = assertNotNull(opened.page.posts[0].thumbnailUrl)
        val fullPath = assertNotNull(opened.page.posts[0].imageUrl)
        assertFalse(thumbPath.startsWith("http"))
        // (The in-memory file system keeps relative paths; the absolute path is its "/virtual" form of them.)
        fun relative(path: String) = path.substringAfter("/virtual/")
        assertContentEquals(thumb, fs.readBytes(relative(thumbPath)).getOrThrow())
        assertContentEquals(full, fs.readBytes(relative(fullPath)).getOrThrow())

        assertTrue(library.absolutePath(entry).endsWith("futaber_mht/may_2chan_net-27-324989.mht"))

        library.delete(entry).getOrThrow()
        assertEquals(emptyList(), library.list())
        assertFalse(fs.exists(relative(thumbPath)))
    }

    @Test
    fun aPictureThatCannotBeFetchedIsLeftOutAndCountedButTheFileIsStillWritten() = runBlocking {
        val library = FutaberMhtLibrary(MhtTestFileSystem(), client(failFull = true).http)
        val saved = library.save(board, ref, page, fullImages = true, nowMillis = 5L).getOrThrow()
        assertEquals(1, saved.pictureCount)
        assertEquals(1, saved.missingPictures)
        val opened = library.open(saved.entry).getOrThrow()
        // The full-size address stays as it was, since the file has no copy of it.
        assertEquals("https://may.2chan.net/27/src/1.jpg", opened.page.posts[0].imageUrl)
    }

    @Test
    fun thumbnailsOnlyDoesNotFetchTheFullSizePictures() = runBlocking {
        requested.clear()
        val library = FutaberMhtLibrary(MhtTestFileSystem(), client().http)
        val saved = library.save(board, ref, page, fullImages = false, nowMillis = 5L).getOrThrow()
        assertEquals(1, saved.pictureCount)
        assertFalse(requested.any { it.endsWith("/src/1.jpg") })
        assertFalse(library.list().single().withFullImages)
    }

    @Test
    fun aFileFromOutsideIsTakenInOnlyWhenItIsAThreadPage() = runBlocking {
        val fs = MhtTestFileSystem()
        val writer = FutaberMhtLibrary(fs, client().http)
        val saved = writer.save(board, ref, page, fullImages = false, nowMillis = 7L).getOrThrow()
        val bytes = fs.readBytes(saved.entry.relativePath).getOrThrow()

        val other = FutaberMhtLibrary(MhtTestFileSystem())
        val imported = other.import(bytes, "shared copy.mht", nowMillis = 9L).getOrThrow().entry
        assertEquals("shared_copy.mht", imported.fileName)
        assertEquals("うちの子です チョビたん：1歳", imported.title)
        assertEquals(1, other.list().size)
        // A second file of the same name does not overwrite the first.
        assertEquals("shared_copy-2.mht", other.import(bytes, "shared copy.mht", nowMillis = 9L).getOrThrow().entry.fileName)

        val refused = other.import("not an mht".encodeToByteArray(), "x.mht", nowMillis = 9L)
        assertTrue(refused.isFailure)
        assertEquals(2, other.list().size)
    }

    @Test
    fun theDateHeaderIsInTheFormMhtReadersExpect() {
        assertEquals("Thu, 01 Jan 1970 00:00:00 +0000", FutaberMhtLibrary.rfc1123(0L))
        assertEquals("Tue, 06 Oct 2026 11:04:00 +0000", FutaberMhtLibrary.rfc1123(1_791_284_640_000L))
    }

    // Audit 14: opening a file that is already open used to empty its picture folder while the first open showed them.
    @Test
    fun openingTheSameFileAgainKeepsThePicturesTheFirstOpenShows() = runBlocking {
        val fs = MhtTestFileSystem()
        val library = FutaberMhtLibrary(fs, client().http)
        val entry = library.save(board, ref, page, fullImages = true, nowMillis = 9L).getOrThrow().entry
        fun relative(path: String) = path.substringAfter("/virtual/")

        val first = library.open(entry).getOrThrow()
        val firstThumb = relative(assertNotNull(first.page.posts[0].thumbnailUrl))
        val deletions = java.util.Collections.synchronizedList(mutableListOf<String>())
        val watching = object : com.valoser.futacha.shared.util.FileSystem by fs {
            override suspend fun deleteRecursively(path: String): Result<Unit> {
                deletions += path
                return fs.deleteRecursively(path)
            }
        }
        val second = FutaberMhtLibrary(watching, client().http).open(entry).getOrThrow()

        assertEquals(first.page.posts[0].thumbnailUrl, second.page.posts[0].thumbnailUrl)
        assertTrue(deletions.none { it == firstThumb.substringBeforeLast('/') }, "the shared folder was emptied: $deletions")
        assertContentEquals(thumb, fs.readBytes(firstThumb).getOrThrow())
    }

    // Audit 14, the failure path (Phase 11 audit B3): a second open that is cancelled, or fails, while it only checks
    // the pictures that are already there used to delete the folder the first open is showing.
    @Test
    fun aSecondOpenThatIsCancelledOrFailsLeavesThePicturesTheFirstOpenShows() = runBlocking {
        val fs = MhtTestFileSystem()
        val entry = FutaberMhtLibrary(fs, client().http).save(board, ref, page, fullImages = true, nowMillis = 9L).getOrThrow().entry
        fun relative(path: String) = path.substringAfter("/virtual/")
        val first = FutaberMhtLibrary(fs, client().http).open(entry).getOrThrow()
        val firstThumb = relative(assertNotNull(first.page.posts[0].thumbnailUrl))

        for (failure in listOf<Throwable>(kotlinx.coroutines.CancellationException("left the screen"), java.io.IOException("disk"))) {
            val failing = object : com.valoser.futacha.shared.util.FileSystem by fs {
                // The marker is read first (the folder is reusable); the first picture's check then fails.
                override suspend fun exists(path: String): Boolean {
                    if (path.startsWith(firstThumb.substringBeforeLast('/') + "/") && path.substringAfterLast('/').first().isDigit()) throw failure
                    return fs.exists(path)
                }
            }
            val second = runCatching { FutaberMhtLibrary(failing, client().http).open(entry).getOrThrow() }
            assertTrue(second.isFailure, "the second open was meant to fail with $failure")
            assertContentEquals(thumb, fs.readBytes(firstThumb).getOrThrow(), "pictures gone after $failure")
        }
    }

    // Phase 11 audit: the trim of older picture folders ran outside the lock, so opens of different files at once could
    // trim a folder another open had just written, or lose an update of the list of recent files.
    @Test
    fun opensOfManyFilesAtOnceKeepThePicturesOfEveryFileInTheRecentList() = runBlocking {
        val fs = MhtTestFileSystem()
        val library = FutaberMhtLibrary(fs, client().http)
        val entries = (1..10).map { number ->
            library.save(board, ref.copy(threadId = (324989 + number).toString()), page, fullImages = false, nowMillis = number.toLong())
                .getOrThrow().entry
        }
        fun relative(path: String) = path.substringAfter("/virtual/")
        repeat(5) {
            val opened = entries.map { entry ->
                async(kotlinx.coroutines.Dispatchers.Default) { entry to FutaberMhtLibrary(fs, client().http).open(entry).getOrThrow() }
            }.map { it.await() }
            val recent = fs.readString("$FUTABER_MHT_CACHE_DIRECTORY/.recent").getOrThrow().lines().filter { it.isNotBlank() }
            // The viewer keeps the pictures of the last six files.
            assertEquals(6, recent.size, recent.toString())
            assertEquals(recent.toSet(), fs.listFiles(FUTABER_MHT_CACHE_DIRECTORY)
                .map { it.trimEnd('/').substringAfterLast('/') }.filter { !it.startsWith(".") }.toSet())
            opened.filter { (entry, _) -> recent.any { it.startsWith(entry.fileName.removeSuffix(".mht") + "-v2-") } }.forEach { (entry, result) ->
                val shown = relative(assertNotNull(result.page.posts[0].thumbnailUrl, entry.fileName))
                assertContentEquals(thumb, fs.readBytes(shown).getOrThrow(), entry.fileName)
            }
        }
    }

    @Test
    fun twoOpensOfTheSameFileAtOnceBothEndWithTheirPictures() = runBlocking {
        val fs = MhtTestFileSystem()
        val library = FutaberMhtLibrary(fs, client().http)
        val entry = library.save(board, ref, page, fullImages = true, nowMillis = 9L).getOrThrow().entry
        fun relative(path: String) = path.substringAfter("/virtual/")

        val opens = (1..4).map {
            async(kotlinx.coroutines.Dispatchers.Default) { library.open(entry).getOrThrow() }
        }.map { it.await() }

        opens.forEach { opened ->
            assertContentEquals(thumb, fs.readBytes(relative(assertNotNull(opened.page.posts[0].thumbnailUrl))).getOrThrow())
            assertContentEquals(full, fs.readBytes(relative(assertNotNull(opened.page.posts[0].imageUrl))).getOrThrow())
        }
    }
}
