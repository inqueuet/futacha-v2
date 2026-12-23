package com.valoser.futacha.shared.util

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The records and copies of a write to a document the person chose, on real files: the sweep of copies with no record
 * never takes those of a write in progress; a record reads back whole or is refused before the document is touched; a
 * list or a record that cannot be read is never taken for none; the grant bits a write added are recorded, and a record
 * of the version before says none; another app's edit after the earlier content was kept is never written over.
 */
@RunWith(RobolectricTestRunner::class)
class ChosenDocumentRecordsTest {
    private lateinit var directory: File
    private lateinit var real: FileChosenDocumentKeep
    private val rescued = mutableListOf<ByteArray>()

    /** The real copies, with the rescue caught here (no Downloads in a test). */
    private lateinit var keep: ChosenDocumentKeep

    @Before fun setUp() {
        directory = Files.createTempDirectory("chosen-keep").toFile()
        real = FileChosenDocumentKeep(ApplicationProvider.getApplicationContext(), directory)
        keep = object : ChosenDocumentKeep by real {
            override fun rescue(id: String) {
                rescued += real.openKept(id, EARLIER).use { it.readBytes() }
            }
        }
    }

    @After fun tearDown() {
        directory.setReadable(true, false)
        directory.setExecutable(true, false)
        directory.deleteRecursively()
    }

    /** A document in memory; [failWrite] makes its write fail after it was emptied. */
    private class Document(var bytes: ByteArray) : ChosenDocument {
        var failWrite = false
        override fun openRead(): InputStream = ByteArrayInputStream(bytes)
        override fun openWrite(): ChosenDocumentOutput {
            bytes = ByteArray(0)
            val out = ByteArrayOutputStream()
            return ChosenDocumentOutput(object : OutputStream() {
                override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (failWrite) throw IOException("the provider stopped")
                    out.write(b, off, len)
                    bytes = out.toByteArray()
                }
            }, truncated = true)
        }
    }

    /**
     * The sweep starts, then a write begins and makes its first copy while the sweep lists. The copies of the write stay,
     * and when the write then fails, the earlier content is rescued from them. (The sweep took the ids to keep before it
     * listed: the write's earlier copy went, and a failed write left an empty document with nothing rescued.)
     */
    @Test fun theSweepNeverTakesTheCopiesOfAWriteThatBeganWhileItListed() = runBlocking<Unit> {
        val earlier = "the person's file".encodeToByteArray()
        val document = Document(earlier.copyOf()).apply { failWrite = true }
        val sweepMayList = CountDownLatch(1)
        val sourceMayGoOn = CountDownLatch(1)
        val waitingSweep = object : ChosenDocumentKeep by keep {
            override fun dropUnrecorded(claim: (String) -> Boolean, release: (String) -> Unit) {
                check(sweepMayList.await(10, TimeUnit.SECONDS))
                keep.dropUnrecorded(claim, release)
            }
        }
        val sweep = async(Dispatchers.IO) { sweepUnrecordedChosenCopies(waitingSweep) }
        val source = object : InputStream() {
            val inner = ByteArrayInputStream("new".encodeToByteArray())
            override fun read(): Int = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                check(sourceMayGoOn.await(10, TimeUnit.SECONDS))
                return inner.read(b, off, len)
            }
        }
        val write = async(Dispatchers.IO) {
            runCatching { replaceChosenDocument(document, { document }, "content://doc", "file.txt", keep, source = { source }, addedGrant = 3) }
        }
        // The write's earlier copy is there and its new copy is being made: the sweep lists now.
        val deadline = System.currentTimeMillis() + 10_000
        while (directory.listFiles().orEmpty().none { it.name.endsWith(".$EARLIER.keep") }) {
            check(System.currentTimeMillis() < deadline) { "the write never made its copy" }
            Thread.sleep(5)
        }
        sweepMayList.countDown()
        sweep.await()
        assertTrue(directory.listFiles().orEmpty().any { it.name.endsWith(".$EARLIER.keep") }, "the sweep took the write's copy")
        sourceMayGoOn.countDown()
        assertTrue(write.await().isFailure)
        assertEquals(1, rescued.size, "the earlier content is rescued")
        assertContentEquals(earlier, rescued.single())
        assertTrue(keep.records().read.isEmpty())
    }

    /**
     * A record reads back exactly up to its limit; one byte past it, the write is refused before the document is
     * touched and nothing is left aside. Names of three-byte characters put the limit inside a character too.
     */
    @Test fun aRecordReadsBackWholeOrIsRefusedBeforeTheDocumentIsTouched() = runBlocking<Unit> {
        val head = "${FileChosenDocumentKeep.RECORD_HEADER}\n3\n".encodeToByteArray().size
        val key = "content://com.example/document/1"
        for (total in listOf(4095, 4096, 4097)) for (wide in listOf(false, true)) {
            val room = total - head - key.length - 1
            // ASCII, or three-byte characters with the rest in ASCII: the last character ends just at the limit or past it.
            val name = if (wide) "あ".repeat(room / 3) + "x".repeat(room % 3) else "x".repeat(room)
            assertEquals(total, "${FileChosenDocumentKeep.RECORD_HEADER}\n3\n$key\n$name".encodeToByteArray().size)
            val document = Document("earlier".encodeToByteArray())
            val result = runCatching { replaceChosenDocument(document, { document }, key, name, keep, source = { ByteArrayInputStream("new".encodeToByteArray()) }, addedGrant = 3) }
            if (total <= FileChosenDocumentKeep.MAX_RECORD_BYTES) {
                assertTrue(result.isSuccess, "$total bytes, wide=$wide: $result")
                assertContentEquals("new".encodeToByteArray(), document.bytes)
            } else {
                assertTrue(result.exceptionOrNull() is ChosenRecordTooLongException, "$total bytes, wide=$wide: $result")
                assertContentEquals("earlier".encodeToByteArray(), document.bytes, "$total bytes: the document was touched")
            }
            assertTrue(directory.listFiles().orEmpty().isEmpty(), "$total bytes, wide=$wide: left aside ${directory.list()?.toList()}")
            // And a record of that size written straight reads back as it was.
            if (total <= FileChosenDocumentKeep.MAX_RECORD_BYTES) {
                real.record("r", key, name, addedGrant = 3)
                val back = real.records().read.single()
                assertEquals(key, back.documentKey)
                assertEquals(name, back.displayName)
                assertEquals(3, back.addedGrant)
                real.drop("r")
            }
        }
        // A record cut or damaged (past the limit, or not text) is never read as another document.
        File(directory, "long.record").writeBytes(ByteArray(FileChosenDocumentKeep.MAX_RECORD_BYTES + 1) { 'a'.code.toByte() })
        File(directory, "bad.record").writeBytes(byteArrayOf(0xE3.toByte(), 0x81.toByte()))
        File(directory, "later.record").writeText("${FileChosenDocumentKeep.RECORD_HEADER_PREFIX}9\nwhat\nnot")
        val read = real.records()
        assertTrue(read.read.isEmpty(), "${read.read.map { it.documentKey }}")
        assertEquals(setOf("long", "bad", "later"), read.unreadable.filter { it.why == UnreadableWhy.NotOurForm }.map { it.id }.toSet())
    }

    /**
     * A list of records that cannot be read throws (never "none"); a record that cannot be read now is told apart and
     * never stops the others; while one cannot be read, a write's grant is kept and a new write waits.
     */
    @Test fun aRecordOrAListThatCannotBeReadIsNeverNone() = runBlocking<Unit> {
        real.record("a", "content://doc/a", "a.txt", addedGrant = 2)
        real.record("b", "content://doc/b", "b.txt", addedGrant = 3)
        val unreadable = File(directory, "b.record")
        check(unreadable.setReadable(false, false))
        if (unreadable.canRead()) return@runBlocking // a user that reads anyway (root): nothing to check
        val records = real.records()
        assertEquals(listOf("content://doc/a"), records.read.map { it.documentKey })
        assertEquals(listOf("b"), records.unreadable.filter { it.why == UnreadableWhy.NotReadNow }.map { it.id })
        assertTrue(grantStillNeeded(real, "content://doc/c"), "a record that cannot be read may name it")
        val document = Document("earlier".encodeToByteArray())
        assertTrue(runCatching { replaceChosenDocument(document, { document }, "content://doc/c", "c.txt", keep, source = { ByteArrayInputStream(byteArrayOf(1)) }, addedGrant = 3) }.isFailure)
        assertContentEquals("earlier".encodeToByteArray(), document.bytes)
        // The others are settled at a start all the same.
        val settled = mutableListOf<ChosenDocumentRecord>()
        File(directory, "a.$EARLIER.keep").writeText("x")
        File(directory, "a.$NEW.keep").writeText("y")
        recoverChosenDocuments(keep, reopen = { key -> if (key == "content://doc/a") Document("y".encodeToByteArray()) else null }) { settled += it }
        assertEquals(listOf("content://doc/a"), settled.map { it.documentKey })
        unreadable.setReadable(true, false)

        check(directory.setReadable(false, false) && directory.setExecutable(false, false))
        if (directory.listFiles() != null) return@runBlocking
        assertFailsWith<IOException> { real.records() }
        assertTrue(grantStillNeeded(real, "content://doc/a"))
        assertFailsWith<IOException> { recoverChosenDocuments(keep, reopen = { null }) }
    }

    /**
     * The grant bits a write added go in its record and come back as they were; a record of the version before (an
     * address, then a name) says none, so its grant is never given back.
     */
    @Test fun theBitsAWriteAddedAreRecordedAndAnEarlierRecordSaysNone() {
        for (added in 0..3) {
            real.record("w$added", "content://doc/$added", "f.txt", added)
        }
        File(directory, "old.record").writeText("content://doc/old\nold name\nwith a second line")
        val read = real.records().read.associateBy { it.id }
        for (added in 0..3) assertEquals(added, read.getValue("w$added").addedGrant)
        val old = read.getValue("old")
        assertEquals("content://doc/old", old.documentKey)
        assertEquals("old name\nwith a second line", old.displayName)
        assertNull(old.addedGrant)
    }

    /**
     * Another app edits the document after its earlier content was kept, before it is opened for writing: it is never
     * written, the write says so, and the earlier content is rescued (the one rule after any bad ending).
     */
    @Test fun anEditByAnotherAppBeforeTheWriteIsNeverWrittenOver() = runBlocking<Unit> {
        for (edit in listOf("", "earlie", "earlier!", "EARLIER", "other")) {
            rescued.clear()
            val document = Document("earlier".encodeToByteArray())
            val result = runCatching {
                replaceChosenDocument(document, { document }, "content://doc", "f.txt", keep, source = { ByteArrayInputStream("new".encodeToByteArray()) },
                    addedGrant = 3, step = { if (it == ChosenDocumentStep.RECORDED) document.bytes = edit.encodeToByteArray() })
            }
            assertTrue(result.exceptionOrNull() is ChosenDocumentChangedException, "edit '$edit': $result")
            assertEquals(edit, document.bytes.decodeToString(), "edit '$edit': written over")
            assertEquals(listOf("earlier"), rescued.map { it.decodeToString() }, "edit '$edit'")
            assertTrue(directory.listFiles().orEmpty().isEmpty(), "edit '$edit': left aside")
        }
    }

    /** A damaged record whose copy cannot be opened now keeps its copy, and the next start rescues it. */
    @Test fun aCopyThatCannotBeOpenedNowIsNotTakenForNoEarlierContent() {
        directory.mkdirs()
        java.io.File(directory, "bad.record").writeText("${FileChosenDocumentKeep.RECORD_HEADER_PREFIX}")
        java.io.File(directory, "bad.$EARLIER.keep").writeText("the person's file")
        var opens = 0
        val failsOnce = object : ChosenDocumentKeep by keep {
            override fun openKept(id: String, part: String): InputStream =
                if (opens++ == 0) throw IOException("no file could be opened now") else keep.openKept(id, part)
        }
        recoverChosenDocuments(failsOnce, reopen = { null })
        assertTrue(java.io.File(directory, "bad.$EARLIER.keep").exists(), "the only copy was dropped after one failed open")
        recoverChosenDocuments(failsOnce, reopen = { null })
        assertEquals(listOf("the person's file"), rescued.map { it.decodeToString() })
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }
}
