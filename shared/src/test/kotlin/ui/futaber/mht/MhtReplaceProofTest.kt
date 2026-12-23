package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.PostAttachment
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.ui.futaber.FutaberThreadRef
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A file is replaced only by one that holds every post, text, fact, file address and picture of it. A save that held as
 * many posts, and not the same ones, took the place of the only copy of a post the board had removed: the header's count
 * said nothing of which posts those were.
 */
class MhtReplaceProofTest {
    private val board = BoardSummary("may27", "test", "", "https://may.2chan.net/27/", "")
    private val ref = FutaberThreadRef("may27", "324989", "T", "", 1)
    private val picture = "https://may.2chan.net/27/src/1.png"
    private val thumb = "https://may.2chan.net/27/thumb/1s.jpg"

    /** What the board gives for each address; an address that is not here is a 404. */
    private var served = mapOf<String, ByteArray>()
    private val fake = FakeHttp(HttpStack.OkHttp) { request ->
        served[request.url.toString()]?.let { respond(it, 200, mapOf("Content-Type" to "image/png")) } ?: respond("", 404)
    }

    @AfterTest fun close() = fake.close()

    private fun post(n: Int, body: String = "本文$n<br>2行目", image: Boolean = n == 1) = Post(
        "${324988 + n}", n - 1, "名前$n", "題$n", "26/08/31(月)07:49:4$n", "ID:aaa$n", body,
        picture.takeIf { image }, thumb.takeIf { image }, mail = "sage"
    )

    private fun page(posts: List<Post>) = ThreadPage("324989", null, null, null, posts)

    private suspend fun FutaberMhtLibrary.saved(posts: List<Post>, now: Long, full: Boolean = true) =
        save(board, ref, page(posts), full, now).getOrThrow().entry

    /** Saves [first], then [second] (with what the board gives then); whether the second took the first one's place. */
    private fun replaces(
        first: List<Post>,
        second: List<Post>,
        servedFirst: Map<String, ByteArray> = mapOf(picture to byteArrayOf(1, 2, 3), thumb to byteArrayOf(4, 5)),
        servedSecond: Map<String, ByteArray> = servedFirst,
        change: (ByteArray) -> ByteArray = { it },
    ): Boolean = runBlocking {
        val fs = MhtTestFileSystem()
        val library = FutaberMhtLibrary(fs, fake.http)
        served = servedFirst
        val one = library.saved(first, 100L)
        val before = change(fs.readBytes(one.relativePath).getOrThrow())
        fs.writeBytes(one.relativePath, before).getOrThrow()
        served = servedSecond
        val two = library.saved(second, 200L)
        if (one.relativePath != two.relativePath) {
            assertContentEquals(before, fs.readBytes(one.relativePath).getOrThrow(), "the earlier file is as it was")
            assertEquals(2, library.list().size)
        } else {
            assertEquals(1, library.list().size)
        }
        one.relativePath == two.relativePath
    }

    @Test
    fun aPostTheBoardRemovedIsNotLostToANewPostOfTheSameCount() {
        assertTrue(!replaces(listOf(post(1), post(2), post(3)), listOf(post(1), post(3), post(4))))
    }

    /** Every fact of a post the board may take away or change, one at a time. */
    @Test
    fun whateverTheEarlierFileAloneHoldsKeepsIt() {
        val earlier = listOf(post(1), post(2), post(3))
        val changes = mapOf<String, (Post) -> Post>(
            "text emptied" to { it.copy(messageHtml = "") },
            "text replaced" to { it.copy(messageHtml = "スレッドを立てた人によって削除されました", isDeleted = true) },
            "text cut" to { it.copy(messageHtml = it.messageHtml.dropLast(1)) },
            "number" to { it.copy(id = "9${it.id}") },
            "time" to { it.copy(timestamp = "") },
            "poster" to { it.copy(posterId = null) },
            "name" to { it.copy(author = null) },
            "title" to { it.copy(subject = "別") },
            "mail" to { it.copy(mail = null) },
            "picture address" to { it.copy(imageUrl = null) },
            "thumbnail address" to { it.copy(thumbnailUrl = null) },
        )
        for ((what, change) in changes) {
            val now = listOf(change(post(1)), post(2), post(3), post(4), post(5))
            assertTrue(!replaces(earlier, now), "$what of a post is only in the earlier file")
            assertTrue(replaces(now.dropLast(1), now), "$what: a file that holds it all replaces")
        }
    }

    @Test
    fun eachFileOfAPostIsLookedFor() {
        val files = (1..3).map { PostAttachment("https://example.invalid/$it.png", "https://example.invalid/${it}s.png") }
        fun with(kept: List<PostAttachment>) = listOf(post(2).copy(attachments = kept))
        assertTrue(replaces(with(files), with(files)))
        for (gone in files) assertTrue(!replaces(with(files), with(files - gone)))
        assertTrue(!replaces(with(files), with(files.map { it.copy(thumbnailUrl = null) })))
    }

    /** What changes on a living post, and a notice put around its text, keep nothing the earlier file alone has. */
    @Test
    fun aLaterStateOfTheSamePostsReplaces() {
        val earlier = listOf(post(1), post(2))
        val later = listOf(
            post(1).copy(saidaneLabel = "そうだねx9", referencedCount = 4),
            post(2, body = "<font color=\"#ff0000\">書き込みをした人によって削除されました</font><br>" + post(2).messageHtml).copy(isDeleted = true),
            post(3),
        )
        assertTrue(replaces(earlier, later))
        assertTrue(replaces(earlier, earlier))
    }

    @Test
    fun anotherPictureUnderTheSameAddressKeepsTheEarlierFile() {
        val posts = listOf(post(1))
        val real = mapOf(picture to ByteArray(200_000) { (it * 7).toByte() }, thumb to byteArrayOf(4, 5))
        val other = real + (picture to real.getValue(picture).copyOf().also { it[150_000] = (it[150_000] + 1).toByte() })
        assertTrue(replaces(posts, posts, real))
        assertTrue(!replaces(posts, posts, real, other))
        assertTrue(!replaces(posts, posts, real, real - picture))
        assertTrue(replaces(posts, posts, real - picture, real))
    }

    /** Whatever cannot be told of an earlier file in full keeps it: its header is not asked how much there is. */
    @Test
    fun anEarlierFileNotUnderstoodInFullIsKept() {
        val posts = listOf(post(1), post(2))
        fun text(change: (String) -> String): (ByteArray) -> ByteArray = { change(it.decodeToString()).encodeToByteArray() }
        fun pageChange(change: (String) -> String): (ByteArray) -> ByteArray = { bytes ->
            val document = FutaberMhtReader.parse(bytes)
            val html = change(assertNotNull(document.htmlPart).text())
            val boundary = "B12"
            val url = "https://may.2chan.net/27/res/324989.htm"
            FutaberMhtWriter.header(boundary, "T", "Tue, 06 Oct 2026 11:04:00 +0000", url, listOf(
                "Thread" to "324989", "Board-Url" to board.url, "Posts" to "1", "Saved" to "100")) +
                FutaberMhtWriter.part(boundary, "text/html", url, html.encodeToByteArray(), "utf-8") + FutaberMhtWriter.end(boundary)
        }
        assertTrue(replaces(posts, posts, change = pageChange { it }), "the rebuilt page itself is understood")
        val changes = mapOf(
            "cut in a picture" to { bytes: ByteArray -> bytes.copyOf(bytes.size - 60) },
            "no closing line" to text { it.trimEnd().removeSuffix("--").trimEnd() },
            "a part without an address" to text { it.replaceFirst("Content-Location: $picture", "X-Other: 1") },
            "another page's markup" to pageChange { it.replace("<article", "<section") },
            "a post without a number" to pageChange { it.replaceFirst("data-no", "data-xx") },
            "a post without its end" to pageChange { it.replaceFirst("</article>", "") },
            "a list of files that is not one" to pageChange { it.replaceFirst("data-no", "data-files=\"[{]\" data-no") },
        )
        for ((what, change) in changes) assertTrue(!replaces(posts, posts, change = change), what)
        // The count of posts the header says is more or less than there are: nothing is taken from it.
        assertTrue(replaces(posts, posts, change = text { it.replaceFirst(Regex("(?i)(-Posts:) 2"), "$1 1") }))
        assertTrue(!replaces(posts + post(3), posts, change = text { it.replaceFirst(Regex("(?i)(-Posts:) 3"), "$1 1") }))
    }

    /**
     * Random saves of one thread, one after another: whatever any of them held is still in one of the files. The board
     * takes posts, texts and pictures away between them.
     */
    @Test
    fun nothingEverSavedIsLostOverManySaves() = runBlocking {
        for (seed in 1..40) {
            val random = Random(seed)
            val library = FutaberMhtLibrary(MhtTestFileSystem(), fake.http)
            val everSaved = HashSet<String>()
            repeat(6) { step ->
                served = buildMap { if (random.nextBoolean()) put(picture, byteArrayOf(1, 2)); if (random.nextBoolean()) put(thumb, byteArrayOf(3)) }
                val posts = (1..4).filter { random.nextInt(4) > 0 }.map { n ->
                    if (random.nextInt(4) == 0) post(n, body = "削除されました") else post(n)
                }.ifEmpty { listOf(post(1)) }
                val _ = library.saved(posts, 100L + step)
                posts.forEach { everSaved += "${it.id} ${it.messageHtml}" }
                val held = library.list().flatMap { library.open(it).getOrThrow().page.posts }.map { "${it.id} ${it.messageHtml}" }.toSet()
                assertEquals(emptySet(), everSaved - held, "seed $seed after save ${step + 1}")
            }
        }
    }

    /** The scan tells the same of a file however its bytes are handed over (the write and the read use other pieces). */
    @Test
    fun theScanDoesNotDependOnHowTheBytesCome() = runBlocking {
        val fs = MhtTestFileSystem()
        served = mapOf(picture to ByteArray(120_000) { (it * 31).toByte() }, thumb to ByteArray(57) { 9 })
        val bytes = fs.readBytes(FutaberMhtLibrary(fs, fake.http).saved(listOf(post(1), post(2)), 1L).relativePath).getOrThrow()
        fun scan(piece: Int): MhtContents? = MhtContentScan().run {
            var at = 0
            while (at < bytes.size) { val n = minOf(piece, bytes.size - at); take(bytes, at, n); at += n }
            finish()
        }
        val whole = assertNotNull(scan(bytes.size))
        assertEquals(setOf(picture, thumb), whole.parts.keys)
        for (piece in listOf(1, 7, 76, 77, 78, 4096, 65_535, 65_536, 65_537)) {
            val again = assertNotNull(scan(piece), "pieces of $piece")
            assertEquals(whole.parts, again.parts)
            assertEquals(whole.pageEnd, again.pageEnd)
        }
        // Up to the line that ends the page there is the whole page and nothing else.
        val start = bytes.copyOf(whole.pageEnd.toInt())
        assertEquals(1, FutaberMhtReader.parse(start).parts.size)
        assertEquals(2, FutaberMhtThreadHtml.parse(assertNotNull(FutaberMhtReader.parse(start).htmlPart).text()).size)
        for (cut in listOf(0, 1, 100, bytes.size / 2, bytes.size - 5)) {
            assertNull(MhtContentScan().run { take(bytes, 0, cut); finish() }, "cut at $cut")
        }
    }
}
