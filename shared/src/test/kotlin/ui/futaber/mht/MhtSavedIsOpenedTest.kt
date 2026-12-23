package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.PostAttachment
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.ui.futaber.FutaberThreadRef
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Whatever a save says it saved can be listed and opened, on both sides of every limit the reader has: a save of 5,000
 * pictures was told as saved and could not be opened ("too many parts").
 */
class MhtSavedIsOpenedTest {
    private val board = BoardSummary("may27", "test", "", "https://may.2chan.net/27/", "")
    private val fake = FakeHttp(HttpStack.OkHttp) { respond(byteArrayOf(1, 2, 3), 200, mapOf("Content-Type" to "image/png")) }
    private val root = kotlin.io.path.createTempDirectory("mht-limits").toFile()
    private val fs = JvmFileSystem(root)
    private val library = FutaberMhtLibrary(fs, fake.http)

    @AfterTest fun clean() {
        fake.close()
        root.deleteRecursively()
    }

    private fun post(n: Int, body: String = "x", thumb: String? = null) =
        Post("${324989 + n}", n, null, null, "t", null, body, null, thumb)

    private suspend fun save(posts: List<Post>, title: String = "T", id: String = "324989", board: BoardSummary = this.board) =
        library.save(board, FutaberThreadRef("may27", id, title, "", posts.size), ThreadPage(id, null, null, null, posts), false, 1L)

    @Test
    fun picturesOnBothSidesOfThePartsAFileMayHave() = runBlocking {
        for (pictures in listOf(FUTABER_MHT_MAX_PARTS - 2, FUTABER_MHT_MAX_PARTS - 1, FUTABER_MHT_MAX_PARTS, FUTABER_MHT_MAX_PARTS + 1)) {
            // Several files a post, so the number of posts is not what is limited here.
            val files = (0 until pictures).map { PostAttachment("https://example.invalid/$it.png", "https://example.invalid/${it}s.png") }
            val saved = save(files.chunked(10).mapIndexed { n, of -> post(n).copy(attachments = of) }).getOrThrow()
            val taken = minOf(pictures, FUTABER_MHT_MAX_PARTS - 1)
            assertEquals(taken, saved.pictureCount, "$pictures pictures")
            assertEquals(pictures - taken, saved.missingPictures, "$pictures pictures: the rest is told as missing")
            val document = FutaberMhtReader.parse(fs.readBytes(saved.entry.relativePath).getOrThrow())
            assertTrue(document.isComplete)
            assertEquals(taken + 1, document.parts.size)
            assertEquals(files.chunked(10).size, FutaberMhtThreadReader.read(document).page.posts.size)
            library.delete(saved.entry).getOrThrow()
        }
    }

    @Test
    fun postsOnBothSidesOfTheirLimit() = runBlocking {
        val most = save((0 until FUTABER_MHT_MAX_POSTS).map { post(it) }).getOrThrow()
        assertEquals(FUTABER_MHT_MAX_POSTS, library.open(most.entry).getOrThrow().page.posts.size)
        library.delete(most.entry).getOrThrow()
        assertTrue(save((0..FUTABER_MHT_MAX_POSTS).map { post(it) }).isFailure)
        assertEquals(emptyList(), library.list())
    }

    /** What the reader refuses is refused by the save, before a file is made. */
    @Test
    fun aThreadThatCouldNotBeOpenedIsNotSaved() = runBlocking {
        assertTrue(save(emptyList()).isFailure, "no post")
        assertTrue(save(listOf(post(0)), id = "../x").isFailure, "no thread's id")
        assertFalse(root.walk().any { it.isFile }, "nothing was written")
    }

    /**
     * A title of every length up to one the header cannot hold: the save is refused, or its file is listed with its title
     * and opened. The list read less of the header than the reader of the file did.
     */
    @Test
    fun aHeaderOfEverySizeIsListedOrRefused() = runBlocking {
        var saved = 0
        var refused = 0
        for (length in listOf(1, 1_000, 10_000, 20_000, 24_000, 28_000, 30_000, 34_000, 40_000, 60_000, 100_000)) {
            val title = "題".repeat(length)
            val result = save(listOf(post(0, thumb = "https://may.2chan.net/27/thumb/1s.jpg")), title = title)
            val listed = library.list()
            if (result.isFailure) {
                refused++
                assertEquals(emptyList(), listed)
                continue
            }
            saved++
            val entry = listed.single()
            assertTrue(entry.headerRead, "a title of $length characters")
            assertTrue(title.startsWith(entry.title) && entry.title.isNotEmpty())
            assertEquals("324989", entry.threadId)
            assertEquals(title, library.open(entry).getOrThrow().thread.title)
            library.delete(entry).getOrThrow()
        }
        assertTrue(saved > 0 && refused > 0, "$saved saved, $refused refused")
    }

    /** A file whose header is between what the list read before (160 KB) and what the reader takes (192 KB) is listed as any other. */
    @Test
    fun aFileTakenInWithALongHeaderIsListed() = runBlocking {
        val url = "https://may.2chan.net/27/res/324989.htm"
        for (padding in listOf(150, 165, 185)) {
            val html = FutaberMhtThreadHtml.build("題", url, "板", listOf(post(0)))
            val bytes = FutaberMhtWriter.header("B1", "題", "Tue, 06 Oct 2026 11:04:00 +0000", url, listOf("Thread" to "324989", "Other" to "x".repeat(padding * 1024))) +
                FutaberMhtWriter.part("B1", "text/html", url, html.encodeToByteArray(), "utf-8") + FutaberMhtWriter.end("B1")
            val taken = library.import(bytes, "long.mht", 1L).getOrThrow()
            val entry = library.list().single()
            assertEquals(taken.entry, entry)
            assertTrue(entry.headerRead, "$padding KB")
            assertNotNull(library.open(entry).getOrThrow())
            library.delete(entry).getOrThrow()
        }
    }
}
