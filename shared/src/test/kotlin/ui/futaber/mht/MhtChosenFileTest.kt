package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.ui.futaber.FutaberThreadRef
import com.valoser.futacha.shared.util.FileReadSource
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A file chosen in the list, deleted, opened and saved again: what is done is done to that file, and pictures shown stay. */
class MhtChosenFileTest {
    private val board = BoardSummary("may27", "test", "", "https://may.2chan.net/27/", "")
    private var picture = byteArrayOf(1, 2, 3)
    private val fake = FakeHttp(HttpStack.OkHttp) { respond(picture, 200, mapOf("Content-Type" to "image/png")) }
    private val inner = MhtTestFileSystem()

    @AfterTest fun close() = fake.close()

    private fun library(fs: FileSystem = inner) = FutaberMhtLibrary(fs, fake.http)

    private suspend fun FutaberMhtLibrary.saved(posts: Int, now: Long, id: String = "324989"): FutaberMhtEntry {
        val list = (0 until posts).map { Post("${324989 + it}", it, null, null, "t", null, "x", null, "https://may.2chan.net/27/thumb/${it}s.jpg") }
        return save(board, FutaberThreadRef("may27", id, "T", "", posts), ThreadPage(id, null, null, null, list), false, now).getOrThrow().entry
    }

    private suspend fun folders(root: String = FUTABER_MHT_CACHE_DIRECTORY) = inner.listFiles(root).filter { !it.startsWith(".") }.toSet()

    /** Bytes of a file as they are on a device, where every file also has a time of change and an identity. */
    private class WithTimes(private val inner: FileSystem) : FileSystem by inner {
        override suspend fun lastModifiedMillis(path: String): Long? = 5L
    }

    /** The list was read, the thread was saved again, and the row was deleted: the new file, which nobody saw, was removed. */
    @Test
    fun aDeleteOfAFileThatWasReplacedMeanwhileIsRefused() = runBlocking {
        for (fs in listOf(inner, WithTimes(inner))) {
            val library = library(fs)
            val _ = library.saved(1, 1L)
            val chosen = library.list().single()
            val newer = library.saved(2, 2L)
            assertEquals(chosen.relativePath, newer.relativePath)
            val refused = library.delete(chosen)
            assertEquals(FUTABER_MHT_REPLACED_MESSAGE, refused.exceptionOrNull()?.message)
            assertEquals(2, library.open(library.list().single()).getOrThrow().page.posts.size)
            library.delete(library.list().single()).getOrThrow()
            assertEquals(emptyList(), library.list())
            // Gone already: a second delete of the row ends as a delete.
            library.delete(newer).getOrThrow()
        }
    }

    /** What a save answers and what the list says of the file are one and the same, so either can be deleted. */
    @Test
    fun theEntryOfASaveIsTheOneOfTheList() = runBlocking {
        val saved = library().saved(1, 1L)
        assertEquals(library().list().single(), saved)
        library().delete(saved).getOrThrow()
    }

    /** Every file is in the list, also one whose header cannot be read: it could not be seen, nor deleted. */
    @Test
    fun aFileThatCannotBeReadIsListedByItsName() = runBlocking {
        val good = library().saved(1, 1L)
        inner.writeBytes("$FUTABER_MHT_DIRECTORY/junk.mht", ByteArray(10) { 1 }).getOrThrow()
        inner.writeBytes("$FUTABER_MHT_DIRECTORY/empty.mht", ByteArray(0)).getOrThrow()
        inner.writeBytes("$FUTABER_MHT_DIRECTORY/busy.mht", inner.readBytes(good.relativePath).getOrThrow()).getOrThrow()
        val failing = object : FileSystem by inner {
            override suspend fun <T> readByteStream(path: String, block: suspend (FileReadSource) -> T): Result<T> =
                if (path.endsWith("busy.mht")) Result.failure(IOException("not now")) else inner.readByteStream(path, block)
        }
        val list = library(failing).list()
        assertEquals(setOf(good.fileName, "junk.mht", "empty.mht", "busy.mht"), list.map { it.fileName }.toSet())
        val unread = list.filter { !it.headerRead }
        assertEquals(setOf("junk", "empty", "busy"), unread.map { it.title }.toSet())
        unread.forEach { assertTrue("情報を読めませんでした" in futaberMhtDetail(it), futaberMhtDetail(it)) }
        assertFalse("情報を読めませんでした" in futaberMhtDetail(list.single { it.headerRead }))
        library(failing).delete(unread.single { it.title == "junk" }).getOrThrow()
        assertFalse(inner.exists("$FUTABER_MHT_DIRECTORY/junk.mht"))
        // Read a moment later, the file is known again, and the row that did not know it does not delete it unseen.
        assertEquals("T", library().list().single { it.fileName == "busy.mht" }.title)
    }

    /** The pictures of a file that is open stay as they were while its thread is saved again and opened again. */
    @Test
    fun picturesShownStayWhenTheThreadIsSavedAgain() = runBlocking {
        val library = library()
        val shown = library.open(library.saved(1, 1L)).getOrThrow().page.posts.first().thumbnailUrl!!
        val again = library.saved(2, 2L)
        assertContentEquals(picture, inner.readBytes(shown.removePrefix("/virtual/")).getOrThrow(), "after the save")
        val next = library.open(again).getOrThrow().page.posts.first().thumbnailUrl!!
        assertTrue(shown != next)
        assertContentEquals(picture, inner.readBytes(shown.removePrefix("/virtual/")).getOrThrow(), "after the new file was opened")
        assertEquals(2, folders().size)
        library.delete(again).getOrThrow()
        assertEquals(emptySet(), folders(), "a delete takes the pictures of every file that had the name")
    }

    /** A folder an earlier version of the app made (named by the file alone) goes with its file too; no other file's does. */
    @Test
    fun aDeleteTakesItsOwnFoldersOnly() = runBlocking {
        val library = library()
        val entry = library.saved(1, 1L)
        val stem = entry.fileName.removeSuffix(".mht")
        val mine = listOf(stem, "$stem-v2-12-34")
        val others = listOf("$stem-2", "$stem-2-v2-12-34", "${stem}1-v2-1-2", "$stem-v2-x")
        (mine + others).forEach { inner.writeString("$FUTABER_MHT_CACHE_DIRECTORY/$it/.extracted", "x").getOrThrow() }
        library.delete(entry).getOrThrow()
        assertEquals(others.toSet(), folders())
    }

    /** The file is gone once its removal is done: a picture folder that cannot be removed does not make it a failure. */
    @Test
    fun aPictureFolderLeftBehindDoesNotFailTheDelete() = runBlocking {
        val entry = library().saved(1, 1L)
        val _ = library().open(entry).getOrThrow()
        val refusing = object : FileSystem by inner {
            override suspend fun deleteRecursively(path: String): Result<Unit> = Result.failure(IOException("refused"))
        }
        library(refusing).delete(entry).getOrThrow()
        assertFalse(inner.exists(entry.relativePath))
    }

    /** A delete during an open, at every write the open makes: a page is never handed over whose pictures are gone. */
    @Test
    fun aDeleteWhileTheFileIsBeingOpened() = runBlocking {
        for (stop in listOf("createDirectory", "writeBytes", "writeString")) {
            val reached = CompletableDeferred<Unit>()
            val go = CompletableDeferred<Unit>()
            val slow = object : FileSystem by inner {
                suspend fun at(call: String, path: String) {
                    if (call == stop && path.startsWith(FUTABER_MHT_CACHE_DIRECTORY)) { reached.complete(Unit); go.await() }
                }
                override suspend fun createDirectory(path: String): Result<Unit> { at("createDirectory", path); return inner.createDirectory(path) }
                override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> { at("writeBytes", path); return inner.writeBytes(path, bytes) }
                override suspend fun writeString(path: String, content: String): Result<Unit> { at("writeString", path); return inner.writeString(path, content) }
            }
            val entry = library().saved(1, 1L)
            val opening = async(Dispatchers.Default) { library(slow).open(entry) }
            reached.await()
            val deleting = async(Dispatchers.Default) { library(slow).delete(entry) }
            // The file is gone, and the delete waits for the folder the open is writing.
            while (inner.exists(entry.relativePath)) delay(5)
            go.complete(Unit)
            deleting.await().getOrThrow()
            val opened = opening.await()
            val shown = opened.getOrNull()?.page?.posts.orEmpty().mapNotNull { it.thumbnailUrl }.filter { !it.startsWith("http") }
            shown.forEach { assertTrue(inner.exists(it), "opened at $stop with a picture that is gone") }
            assertTrue(opened.isFailure, "stopped at $stop")
            assertEquals(emptySet(), folders(), "nothing is left (stopped at $stop)")
        }
    }

    /**
     * The list of the files opened last cannot be read or written: no folder is removed for it. The folders of tabs hold
     * the only copies there are once their files are deleted; an unread list was taken for an empty one and they all went.
     */
    @Test
    fun aListOfRecentFilesThatCannotBeReadCostsNoPictures() = runBlocking {
        val entries = (1..5).map { library().saved(1, it.toLong(), id = "30000$it") }
        val tabs = FUTABER_MHT_TAB_MEDIA_DIRECTORY
        for (entry in entries.take(4)) { val _ = library().open(entry, keepForTab = true).getOrThrow() }
        assertEquals(4, folders(tabs).size)
        val before = folders(tabs)
        val unread = object : FileSystem by inner {
            override suspend fun <T> readByteStream(path: String, block: suspend (FileReadSource) -> T): Result<T> =
                if (path.endsWith("/.recent")) Result.failure(IOException("not now")) else inner.readByteStream(path, block)
        }
        val _ = library(unread).open(entries[4], keepForTab = true).getOrThrow()
        assertEquals(5, folders(tabs).size)
        assertTrue(folders(tabs).containsAll(before))
    }

    /** An open whose write of the list failed is not the first to go at the next one: it was opened last. */
    @Test
    fun aFolderTheListDoesNotNameIsNotTheFirstToGo() = runBlocking {
        val entries = (1..8).map { library().saved(1, it.toLong(), id = "30000$it") }
        for (entry in entries.take(6)) { val _ = library().open(entry).getOrThrow() }
        val unwritten = object : FileSystem by inner {
            override suspend fun writeString(path: String, content: String): Result<Unit> =
                if (path.endsWith("/.recent")) Result.failure(IOException("full")) else inner.writeString(path, content)
        }
        val shown = library(unwritten).open(entries[6]).getOrThrow().page.posts.first().thumbnailUrl!!
        val _ = library().open(entries[7]).getOrThrow()
        assertTrue(inner.exists(shown.removePrefix("/virtual/")), "the file opened just before keeps its pictures")
        assertEquals(6, folders().size)
    }

    /** A file cut short is taken in as it came, and it is said; a whole one is not said to be cut. */
    @Test
    fun aFileCutShortIsTakenInAndSaidToBe() = runBlocking<Unit> {
        val entry = library().saved(3, 1L)
        val bytes = inner.readBytes(entry.relativePath).getOrThrow()
        val whole = library().import(bytes, "whole.mht", 2L).getOrThrow()
        assertFalse(whole.isCutShort)
        assertEquals("MHTファイルを追加しました", futaberMhtImportedNotice(whole))
        val cut = library().import(bytes.copyOf(bytes.size - 120), "cut.mht", 2L).getOrThrow()
        assertTrue(cut.isCutShort)
        assertTrue("途中で切れている" in futaberMhtImportedNotice(cut))
        assertNotNull(library().open(cut.entry).getOrThrow())
    }
}
