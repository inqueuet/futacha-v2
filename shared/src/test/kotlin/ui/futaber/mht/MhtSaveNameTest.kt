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
        val post = Post(id, 0, null, null, "test", null, "hello $now", null, null)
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
            val imported = library.import(original, FutaberMhtLibrary.fileNameFor(board.url, "324989"), 200L).getOrThrow()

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
            val imported = library.import(original, FutaberMhtLibrary.fileNameFor(board.url, "324989"), 200L).getOrThrow()
            val importedBytes = delegate.readBytes(imported.relativePath).getOrThrow()

            blind = true
            val saved = library.saveThread("324989", 300L)
            val again = library.import(original, FutaberMhtLibrary.fileNameFor(board.url, "324989"), 400L).getOrThrow()
            blind = false
            assertContentEquals(importedBytes, delegate.readBytes(imported.relativePath).getOrThrow(), "the file there was written over")
            assertEquals(3, setOf(imported.relativePath, saved.relativePath, again.relativePath).size)
            assertEquals(3, library.list().size)
        } finally {
            fake.close()
        }
    }
}
