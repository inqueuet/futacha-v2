package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.ui.futaber.FutaberThreadRef
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * A thread is saved over a file only when that file's own header says it is the same thread of the same board: a file
 * of another thread under the name the save would use (taken in from outside so) is kept, and the save goes beside it.
 */
class MhtSaveNameTest {
    private val board = BoardSummary("may27", "test", "", "https://may.2chan.net/27/", "")

    private suspend fun FutaberMhtLibrary.saveThread(id: String, now: Long): FutaberMhtEntry {
        val ref = FutaberThreadRef("may27", id, "Thread $id", "", 1)
        val post = Post(id, 0, null, null, "test", null, "hello", null, null)
        return save(board, ref, ThreadPage(id, null, null, null, listOf(post)), false, now).getOrThrow().entry
    }

    @Test
    fun anotherThreadsFileUnderTheNameIsKept() = runBlocking<Unit> {
        val fake = FakeHttp(HttpStack.OkHttp) { respond("", 404) }
        try {
            val fs = MhtTestFileSystem()
            val library = FutaberMhtLibrary(fs, fake.http)
            val other = library.saveThread("123456", 100L)
            val original = fs.readBytes(other.relativePath).getOrThrow()
            library.delete(other).getOrThrow()
            val imported = library.import(original, FutaberMhtLibrary.fileNameFor(board.url, "324989"), 200L).getOrThrow().entry

            val saved = library.saveThread("324989", 300L)
            assertNotEquals(imported.relativePath, saved.relativePath)
            assertContentEquals(original, fs.readBytes(imported.relativePath).getOrThrow(), "the file taken in is as it was")
            assertEquals(setOf("123456", "324989"), library.list().map { it.threadId }.toSet())

            // Saving the same thread again replaces its own file (the one beside), not the other.
            val again = library.saveThread("324989", 400L)
            assertEquals(saved.relativePath, again.relativePath)
            assertContentEquals(original, fs.readBytes(imported.relativePath).getOrThrow())
            assertEquals(2, library.list().size)
        } finally {
            fake.close()
        }
    }

    @Test
    fun theSameThreadReplacesItsOwnFile() = runBlocking<Unit> {
        val fake = FakeHttp(HttpStack.OkHttp) { respond("", 404) }
        try {
            val library = FutaberMhtLibrary(MhtTestFileSystem(), fake.http)
            val first = library.saveThread("324989", 100L)
            val second = library.saveThread("324989", 200L)
            assertEquals(first.relativePath, second.relativePath)
            assertEquals(FutaberMhtLibrary.fileNameFor(board.url, "324989"), second.fileName)
            assertEquals(1, library.list().size)
        } finally {
            fake.close()
        }
    }

    /** An あいもげ thread (its id is no number, a post has several files) is opened again with every file it was saved with. */
    @Test
    fun aThreadWithAnIdThatIsNoNumberAndSeveralFilesAPostIsOpenedWhole() = runBlocking<Unit> {
        val fake = FakeHttp(HttpStack.OkHttp) { respond(byteArrayOf(1, 2, 3), 200, mapOf("Content-Type" to "image/png")) }
        try {
            val library = FutaberMhtLibrary(MhtTestFileSystem(), fake.http)
            val id = "0f8fad5b-d9cb-469f-a165-70867728950e"
            val files = (1..3).map { com.valoser.futacha.shared.model.PostAttachment("https://example.invalid/$it.png", "https://example.invalid/${it}s.png") }
            val post = Post("1", 0, null, null, "t", null, "本文", files[0].url, files[0].thumbnailUrl, attachments = files)
            val saved = library.save(board, FutaberThreadRef("may27", id, "T", "", 1), ThreadPage(id, null, null, null, listOf(post)), true, 1L).getOrThrow()
            assertEquals(6, saved.pictureCount)
            assertEquals(0, saved.missingPictures)
            val opened = library.open(saved.entry).getOrThrow()
            assertEquals(id, opened.thread.threadId)
            val shown = opened.page.posts.single()
            assertEquals(3, shown.attachments.size)
            assertEquals(6, (shown.attachments.map { it.url } + shown.attachments.map { it.thumbnailUrl }).distinct().size)
            check(shown.attachments.none { "example.invalid" in it.url }) { "shown from the file, not from the web: ${shown.attachments}" }
        } finally {
            fake.close()
        }
    }

    @Test
    fun aLongNameStaysWithinWhatAFileNameMayHave() {
        for (character in listOf("a", "あ", "é", "𠮷")) for (length in 1..200) {
            val name = FutaberMhtLibrary.sanitize(character.repeat(length))
            check(name.encodeToByteArray().size <= 150) { "$character x $length: ${name.length}" }
            assertEquals(name, name.encodeToByteArray().decodeToString(), "no character is cut")
        }
    }

    /**
     * Every pair of saves of one thread, over posts, the kind of save and which pictures the board still serves: nothing
     * the earlier file held is gone from the list after the second one, and one that holds it all takes its place.
     */
    @Test
    fun anEarlierFileThatHoldsMoreIsKept() = runBlocking<Unit> {
        val picture = "https://may.2chan.net/27/src/1.png"
        val thumb = "https://may.2chan.net/27/thumb/1s.jpg"
        data class Save(val posts: Int, val full: Boolean, val served: Set<String>)
        val saves = listOf(1, 2).flatMap { posts -> listOf(true, false).flatMap { full ->
            listOf(setOf(picture, thumb), setOf(thumb), emptySet()).map { Save(posts, full, it) }
        } }
        var kept = 0
        for (first in saves) for (second in saves) {
            var served = first.served
            val fake = FakeHttp(HttpStack.OkHttp) { request ->
                if (request.url.toString() in served) respond(byteArrayOf(1, 2, 3), 200, mapOf("Content-Type" to "image/png")) else respond("", 404)
            }
            try {
                val library = FutaberMhtLibrary(MhtTestFileSystem(), fake.http)
                suspend fun run(save: Save, now: Long): FutaberMhtSaveResult {
                    served = save.served
                    val posts = List(save.posts) { Post("${324989 + it}", it, null, null, "t", null, "本文", picture.takeIf { _ -> it == 0 }, thumb.takeIf { _ -> it == 0 }) }
                    return library.save(board, FutaberThreadRef("may27", "324989", "T", "", posts.size), ThreadPage("324989", null, null, null, posts), save.full, now).getOrThrow()
                }
                fun held(save: Save) = save.served.filterTo(mutableSetOf()) { save.full || it == thumb }
                val one = run(first, 100L)
                val two = run(second, 200L)
                val holdsAll = second.posts >= first.posts && held(second).containsAll(held(first))
                assertEquals(if (holdsAll) 1 else 2, library.list().size, "$first then $second")
                assertEquals(holdsAll, one.entry.relativePath == two.entry.relativePath, "$first then $second")
                if (!holdsAll) kept++
            } finally {
                fake.close()
            }
        }
        check(kept > 0) { "no save held less than the one before" }
    }

    /**
     * A lookup that wrongly answers "no file there" (a storage that cannot tell just now): neither a save nor a file
     * taken in goes over the file that is there, and nothing half written is left.
     */
    @Test
    fun aWrongNoFileAnswerNeverCostsAFile() = runBlocking<Unit> {
        val fake = FakeHttp(HttpStack.OkHttp) { respond("", 404) }
        try {
            val delegate = MhtTestFileSystem()
            var blind = false
            val fs = object : com.valoser.futacha.shared.util.FileSystem by delegate {
                override suspend fun exists(path: String): Boolean = !blind && delegate.exists(path)
                override suspend fun exists(base: com.valoser.futacha.shared.model.SaveLocation, relativePath: String): Boolean =
                    !blind && delegate.exists(base, relativePath)
            }
            val library = FutaberMhtLibrary(fs, fake.http)
            val other = library.saveThread("123456", 100L)
            val original = delegate.readBytes(other.relativePath).getOrThrow()
            library.delete(other).getOrThrow()
            val imported = library.import(original, FutaberMhtLibrary.fileNameFor(board.url, "324989"), 200L).getOrThrow().entry
            val importedBytes = delegate.readBytes(imported.relativePath).getOrThrow()

            blind = true
            val saved = library.saveThread("324989", 300L)
            val again = library.import(original, FutaberMhtLibrary.fileNameFor(board.url, "324989"), 400L).getOrThrow().entry
            blind = false
            assertContentEquals(importedBytes, delegate.readBytes(imported.relativePath).getOrThrow(), "the file there was written over")
            assertEquals(3, setOf(imported.relativePath, saved.relativePath, again.relativePath).size)
            assertEquals(3, library.list().size)
        } finally {
            fake.close()
        }
    }
}
