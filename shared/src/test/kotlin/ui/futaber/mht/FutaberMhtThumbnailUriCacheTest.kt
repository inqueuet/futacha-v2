package com.valoser.futacha.shared.ui.futaber.mht

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FutaberMhtThumbnailUriCacheTest {
    private fun jpeg(seed: Int, size: Int = 64) =
        ByteArray(size) { ((it + seed) % 251).toByte() }.also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[2] = 0xFF.toByte() }

    private fun entry(fileName: String = "may-27-1.mht", version: String = "1") = FutaberMhtEntry(
        fileName = fileName, relativePath = "futaber_mht/$fileName", sizeBytes = 10, title = "t", boardName = "b",
        boardKey = null, boardUrl = null, threadId = "1", savedAtMillis = 1L, postCount = 1,
        withFullImages = false, version = version, headerRead = true
    )

    /** A file's own thumbnail, by its name and version; counts how often a file is read. */
    private inner class Files(val size: Int = 64) {
        var reads = 0
        val load: suspend (FutaberMhtEntry) -> ByteArray? = { reads++; bytesOf(it) }
        fun bytesOf(entry: FutaberMhtEntry) = jpeg((entry.fileName + entry.version).hashCode() and 0xff, size)
    }

    @Test
    fun theSameFileIsReadAndEncodedOnce() = runBlocking {
        val files = Files()
        val cache = FutaberMhtThumbnailUriCache()
        val first = cache.uriOf(entry(), files.load)
        assertEquals(first, cache.uriOf(entry(), files.load)) // a rebuilt entry of the same file
        assertEquals(1, files.reads)
        assertEquals(futaberMhtEncodeThumbnailUri(files.bytesOf(entry())), first)
        assertTrue(first!!.startsWith("data:image/jpeg;base64,"))
    }

    /** A file saved again, or deleted and another taken in under its name, never gets the earlier one's picture. */
    @Test
    fun anotherFileOfTheSameNameGetsItsOwnPicture() = runBlocking {
        val files = Files()
        val cache = FutaberMhtThumbnailUriCache()
        val one = cache.uriOf(entry(), files.load)
        assertNotEquals(one, cache.uriOf(entry(version = "2"), files.load))
        assertNotEquals(one, cache.uriOf(entry("other.mht"), files.load))
        assertEquals(3, files.reads)
    }

    /** What is kept is bounded by its size, whatever the number of files; the least recently shown go first. */
    @Test
    fun dropsTheLeastRecentlyUsedBeyondItsSize() = runBlocking {
        val files = Files(size = 3_000)
        val one = futaberMhtEncodeThumbnailUri(jpeg(1, 3_000)).length
        val cache = FutaberMhtThumbnailUriCache(maxChars = one * 10)
        val entries = (0 until 10).map { entry("f$it.mht") }
        entries.forEach { val _ = cache.uriOf(it, files.load) }
        assertEquals(10, cache.sizeForTest())
        val _ = cache.uriOf(entries[0], files.load) // used again, so the second one is now the oldest
        assertEquals(10, files.reads)
        val _ = cache.uriOf(entry("extra.mht"), files.load)
        assertEquals(10, cache.sizeForTest())
        assertTrue(cache.charsForTest() <= one * 10L)
        val _ = cache.uriOf(entries[0], files.load) // kept
        assertEquals(11, files.reads)
        val _ = cache.uriOf(entries[1], files.load) // dropped: read again
        assertEquals(12, files.reads)
    }

    @Test
    fun aPictureLargerThanTheWholeCacheIsShownAndNotKept() = runBlocking {
        val cache = FutaberMhtThumbnailUriCache(maxChars = 100)
        val files = Files(size = 3_000)
        assertEquals(futaberMhtEncodeThumbnailUri(files.bytesOf(entry())), cache.uriOf(entry(), files.load))
        assertEquals(0, cache.sizeForTest())
        assertEquals(0L, cache.charsForTest())
    }

    @Test
    fun aFileWithoutAThumbnailStaysNull() = runBlocking {
        val cache = FutaberMhtThumbnailUriCache()
        assertNull(cache.uriOf(entry()) { null })
        assertEquals(0, cache.sizeForTest())
        assertNull(futaberMhtThumbnailUri(entry("none.mht")) { null })
    }

    /** The file is read and the address made on a background thread, never on the caller's (a row drawn on the main thread called it). */
    @Test
    fun theAddressIsMadeOffTheCallersThread() = runBlocking {
        val caller = Thread.currentThread()
        val on = java.util.Collections.synchronizedList(ArrayList<Thread>())
        val probe = FutaberMhtThumbnailUriCache(encode = { on += Thread.currentThread(); "data:x" })
        assertEquals("data:x", futaberMhtThumbnailUri(entry(), probe) { on += Thread.currentThread(); jpeg(1) })
        assertEquals(2, on.size)
        assertTrue(caller !in on)
    }
}
