package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.FileWriteSink
import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** A ZIP of a thread saved again never costs a media file only the earlier ZIP holds. */
class ImageZipReplaceTest {
    private val names = listOf("1.jpg", "2.png", "3.webm")
    private val zipName = "b_9_media.zip"

    private fun namesIn(bytes: ByteArray): Set<String> = ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        generateSequence { zip.nextEntry }.map { it.name }.toSet()
    }

    private val asked = mutableListOf<String>()

    private fun save(files: InMemoryFileSystem, listed: List<String>, onServer: Set<String>) = runBlocking {
        FakeHttp(HttpStack.OkHttp) { request ->
            val name = request.encodedPath.substringAfterLast('/')
            synchronized(asked) { asked += name }
            if (name in onServer) respond(name.encodeToByteArray(), status = 200) else respond(ByteArray(0), status = 404)
        }.use { client ->
            ImageZipSaveService(client.http, files).save(listed.map { "https://may.2chan.net/b/src/$it" }, "b", "9",
                baseDirectory = "manual", whenWritten = {})
        }
    }

    @Test fun nothingTheEarlierZipHoldsIsLostWhateverTheSecondSaveGets() {
        val subsets = (0 until 8).map { bits -> names.filterIndexed { index, _ -> bits shr index and 1 == 1 } }
        var besides = 0
        var replaced = 0
        // What the page still lists, and what the server still has.
        // Whether the app still knows what the earlier ZIP holds: then its pictures are taken from it, gone or not.
        for (known in listOf(false, true)) for (listed in subsets.filter { it.isNotEmpty() }) for (left in subsets) {
            val files = InMemoryFileSystem()
            save(files, names, names.toSet()).getOrThrow()
            if (!known) runBlocking { files.deleteRecursively(ZIP_RESUME_DIRECTORY).getOrThrow() }
            asked.clear()
            val second = save(files, listed, left.toSet())
            val where = "listed $listed, on the server $left, the earlier ZIP known: $known"
            if (known) assertEquals(emptyList(), asked.toList(), where)
            else assertEquals(1, left.filter { it in listed }.maxOfOrNull { name -> asked.count { it == name } } ?: 1, "each picture is downloaded once: $where: $asked")
            val now = runBlocking { files.readBytes("manual/$zipName").getOrThrow() }
            assertEquals(names.toSet(), namesIn(now), "the ZIP under the name still holds all: $where")
            val got = if (known) listed.toSet() else listed.intersect(left.toSet())
            assertEquals(got.isNotEmpty(), second.isSuccess, where)
            second.getOrNull()?.let { saved ->
                assertEquals(got.size to listed.size - got.size, saved.savedItems to saved.failedItems, where)
                val own = runBlocking { files.readBytes("manual/${saved.fileName}").getOrThrow() }
                assertEquals(got, namesIn(own).also { if (saved.fileName == zipName) replaced++ else besides++ }, where)
            }
        }
        assertEquals(1 + subsets.size, replaced, "only the saves that got all three")
        assertEquals(true, besides > 10, "$besides")
    }

    @Test fun aFileThatIsNoWholeZipOfOursIsNeverReplaced() {
        for (earlier in listOf("not a zip", "", "PK")) {
            val files = InMemoryFileSystem()
            runBlocking {
                files.createDirectory("manual").getOrThrow()
                files.writeBytes("manual/$zipName", earlier.encodeToByteArray()).getOrThrow()
            }
            val saved = save(files, names, names.toSet()).getOrThrow()
            assertEquals("b_9_media_2.zip", saved.fileName)
            assertContentEquals(earlier.encodeToByteArray(), runBlocking { files.readBytes("manual/$zipName").getOrThrow() })
        }
    }

    @Test fun theNamesOfALongListAreReadFromTheEndOfALongFile() = runBlocking {
        val out = java.io.ByteArrayOutputStream()
        val expected = (1..3_000).map { "$it-${"x".repeat(60)}.jpg" }
        java.util.zip.ZipOutputStream(out).use { zip ->
            expected.forEach { zip.putNextEntry(java.util.zip.ZipEntry(it)); zip.write(ByteArray(1_000) { i -> (i * 31).toByte() }); zip.closeEntry() }
        }
        val input = ByteArrayInputStream(out.toByteArray())
        val read = readZipEntries(object : com.valoser.futacha.shared.util.FileReadSource {
            override suspend fun read(bytes: ByteArray, offset: Int, length: Int): Int = input.read(bytes, offset, minOf(length, 7_777))
        })
        assertEquals(expected.toSet(), read?.keys)
        val held = ByteArray(1_000) { i -> (i * 31).toByte() }
        val content = ZipEntryContent(1_000, java.util.zip.CRC32().apply { update(held) }.value)
        assertEquals(setOf(content), read?.values?.toSet())
    }

    /** Two pictures of other addresses can both be `1.jpg`: a save of the one replaced the only copy of the other. */
    @Test fun aPictureOfTheSameNameWithOtherContentNeverTakesThePlaceOfTheEarlierOne() {
        val files = InMemoryFileSystem()
        fun saveAnswering(content: String, host: String) = runBlocking {
            FakeHttp(HttpStack.OkHttp) { respond(content.encodeToByteArray(), status = 200) }.use { client ->
                ImageZipSaveService(client.http, files).save(listOf("https://$host.2chan.net/b/src/1.jpg"), "b", "9",
                    baseDirectory = "manual", whenWritten = {}).getOrThrow()
            }
        }
        assertEquals(zipName, saveAnswering("AAAA", "may").fileName)
        val earlier = runBlocking { files.readBytes("manual/$zipName").getOrThrow() }
        assertEquals("b_9_media_2.zip", saveAnswering("BBBB", "img").fileName)
        assertContentEquals(earlier, runBlocking { files.readBytes("manual/$zipName").getOrThrow() })
        // The very same picture again replaces it: no second ZIP is made for nothing.
        assertEquals(zipName, saveAnswering("AAAA", "may").fileName)
    }

    /**
     * Another app puts its own file under the name after the earlier ZIP was read and judged: only the file that was
     * judged may go, so the other one stays, in a chosen folder too.
     */
    @Test fun aFileThatTookTheNameAfterTheEarlierZipWasReadIsKept() = runBlocking {
        val location = SaveLocation.TreeUri("content://tree/zip")
        val backing = com.valoser.futacha.shared.util.FaultyFileSystem()
        suspend fun zipOf(fs: FileSystem) = fs.writeZipKeepingEarlier(location, "t", emptySet()) { zip ->
            var given = false
            val _ = zip.writeEntry("1.jpg", 100, verify = { _, _ -> }) { buffer -> if (given) -1 else { given = true; buffer[0] = 7; 1 } }
        }
        assertEquals("t.zip", zipOf(backing).path)
        val theirs = "a file of another app".encodeToByteArray()
        var put = false
        val fs = object : FileSystem by backing {
            override suspend fun writeByteStream(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit): Result<Unit> {
                if (!put) { put = true; val _ = backing.anotherAppMakes(location, "t.zip", theirs) }
                return backing.writeByteStream(base, relativePath, block)
            }
        }
        val _ = runCatching { zipOf(fs) }
        assertEquals(true, put, "the other app never came in between")
        assertEquals(true, backing.snapshot().values.any { it == theirs.toList() }, "the other app's file is gone: ${backing.snapshot().keys}")
    }
}
