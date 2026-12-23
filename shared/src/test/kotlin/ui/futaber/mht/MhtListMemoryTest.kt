package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.util.FileReadSource
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The list of many files, in a small heap and from a screen's thread. It held the thumbnail of every file: 2,000 files of
 * 40 KB each ran a 64 MB heap out before a row was drawn, and the headers were taken apart on whichever thread asked.
 */
class MhtListMemoryTest {
    @Test
    fun twoThousandFilesWithLargeThumbnailsAreListedAndShownInASmallHeap() {
        val dir = kotlin.io.path.createTempDirectory("mht-list").toFile()
        try {
            val folder = File(dir, FUTABER_MHT_DIRECTORY).apply { mkdirs() }
            val one = File(folder, "f0.mht").apply { writeBytes(file()) }
            // The same bytes under many names: the list reads each of them.
            for (n in 1 until FILES) Files.createLink(File(folder, "f$n.mht").toPath(), one.toPath())
            val java = File(System.getProperty("java.home"), "bin/java").path
            val process = ProcessBuilder(java, "-Xmx64m", "-cp", System.getProperty("java.class.path"), MhtListMemoryProbe::class.java.name, dir.path)
                .redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertTrue(process.waitFor(5, TimeUnit.MINUTES), "the probe finished")
            assertTrue("listed $FILES $FILES shown $FILES" in output, output.takeLast(2_000))
        } finally {
            dir.deleteRecursively()
        }
    }

    /** The reads and the headers are off the caller's thread, for the list as for a row's thumbnail. */
    @Test
    fun theCallersThreadNeitherReadsNorTakesHeadersApart() {
        val dir = kotlin.io.path.createTempDirectory("mht-list").toFile()
        val caller = Executors.newSingleThreadExecutor { Thread(it, "caller-thread") }
        try {
            File(dir, FUTABER_MHT_DIRECTORY).mkdirs()
            repeat(20) { File(dir, "$FUTABER_MHT_DIRECTORY/f$it.mht").writeBytes(file()) }
            val inner = JvmFileSystem(dir)
            val on = java.util.Collections.synchronizedSet(HashSet<String>())
            val fs = object : FileSystem by inner {
                override suspend fun <T> readByteStream(path: String, block: suspend (FileReadSource) -> T): Result<T> {
                    on += com.valoser.futacha.shared.util.currentThreadName()
                    return inner.readByteStream(path, block)
                }
            }
            val library = FutaberMhtLibrary(fs)
            runBlocking(caller.asCoroutineDispatcher()) {
                val threads = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
                val warm = library.list()
                assertEquals(20, warm.size)
                assertEquals(THUMB, library.thumbnail(warm.first())?.size)
                val before = threads.getThreadAllocatedBytes(Thread.currentThread().threadId())
                val list = library.list()
                assertEquals(THUMB, library.thumbnail(list.first())?.size)
                val made = threads.getThreadAllocatedBytes(Thread.currentThread().threadId()) - before
                assertTrue(made < 64 * 1024, "the caller's thread made $made bytes for 20 headers of 54 KB")
            }
            assertTrue(on.isNotEmpty() && on.none { it.startsWith("caller-thread") }, "read on $on")
        } finally {
            caller.shutdownNow()
            dir.deleteRecursively()
        }
    }

    internal companion object {
        const val FILES = 2_000
        const val THUMB = 40 * 1024

        /** A file with the largest thumbnail the app writes in its header. */
        fun file(): ByteArray {
            val url = "https://may.2chan.net/27/res/324989.htm"
            val html = FutaberMhtThreadHtml.build("題", url, "板", listOf(Post("324989", 0, null, null, "t", null, "x", null, null)))
            val thumb = java.util.Base64.getEncoder().encodeToString(ByteArray(THUMB) { (it * 31).toByte() })
            return FutaberMhtWriter.header("B1", "題", "Tue, 06 Oct 2026 11:04:00 +0000", url, listOf("Thread" to "324989", "Thumb-Data" to thumb)) +
                FutaberMhtWriter.part("B1", "text/html", url, html.encodeToByteArray(), "utf-8") + FutaberMhtWriter.end("B1")
        }
    }
}

/** The probe of [MhtListMemoryTest], in a JVM of its own: the list read twice and held, then every row's thumbnail shown. */
object MhtListMemoryProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        try {
            val library = FutaberMhtLibrary(JvmFileSystem(File(args[0])))
            runBlocking {
                val first = library.list()
                val second = library.list()
                val cache = FutaberMhtThumbnailUriCache()
                val shown = second.count { cache.uriOf(it, library::thumbnail) != null }
                check(cache.charsForTest() <= FUTABER_MHT_THUMBNAIL_URI_CACHE_CHARS)
                println("listed ${first.size} ${second.size} shown $shown")
            }
        } catch (oom: OutOfMemoryError) {
            println("OOM at " + oom.stackTrace.take(4).joinToString(" < ") { "${it.methodName}:${it.lineNumber}" })
        }
    }
}
