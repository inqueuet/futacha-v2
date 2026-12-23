package com.valoser.futacha.shared.util

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Writing to a document the person chose ([replaceChosenDocument]), at every operation it makes: failed there, cancelled
 * there, and the process killed there, a write cut off after 1 byte, half, or all but one byte of its piece. After a
 * kill, another app leaves the document in each of many states (seeded, including the start of either content and an
 * empty file); the next start is itself failed and killed at each of its operations, then run again.
 *
 * What must hold: the person's earlier content is never lost (it is in the document or rescued as a file of its own,
 * unless the document holds the whole new content they asked for); after a restart the document is never written, so
 * nothing anyone else wrote is undone; no document is ever deleted; a failure in this process puts the earlier content
 * back whole.
 *
 * Earlier versions: the export emptied the document before opening its source; the next start put the earlier content
 * back over an edit made meanwhile (and over one that happened to equal the start of the new content); an empty file
 * the person had just made was deleted; a put-back cut off at "OL" of "OLD" was taken as whole (a 64 KiB read ahead
 * looked like the end).
 */
class ChosenDocumentReplaceTest {
    private val sources = listOf("new".encodeToByteArray(), bytes(65_536, 3), bytes(65_537, 5), bytes(150_000, 7))

    private fun bytes(size: Int, seed: Int) = ByteArray(size) { ((it * 31 + seed) % 251).toByte() }

    /** A kind of document the picker hands back. */
    private data class Kind(val name: String, val bytes: ByteArray, val truncates: Boolean = true) {
        override fun toString() = name
    }

    private val kinds = listOf(
        Kind("the person's file", "OLD-CONTENT-12345".repeat(10_000).encodeToByteArray()),
        Kind("the person's 3-byte file", "OLD".encodeToByteArray()),
        Kind("an empty file (the person's just made, or the picker's)", ByteArray(0)),
        Kind("a file that cannot be emptied first", "LONGER-EARLIER-FILE".repeat(10).encodeToByteArray(), truncates = false),
        Kind("an empty file that cannot be emptied first", ByteArray(0), truncates = false),
    )

    private class Died : Error("the process was killed")

    /** The document and the app's copies, with one fault at one numbered operation. */
    private class World(kind: Kind) {
        var bytes: ByteArray? = kind.bytes.copyOf()
        val truncates = kind.truncates
        val kept = HashMap<String, ByteArray>()
        val records = LinkedHashMap<String, String>()
        val rescued = ArrayList<ByteArray>()
        var operations = 0
        var faultAt = -1
        var fault = ""

        /** How much of a piece a write cut off by the fault still puts in the document: 1 byte, half, all but one. */
        var cut = "half"
        var dead = false

        /** How old every record is, for the week a document that cannot be read is waited for. */
        var recordAge = 0L
        var faulted = false

        /** What another app writes to the document just as the fault comes (null: nothing), in this run. */
        var editAtFault: ByteArray? = null

        /** Whether a record was ever written: only from then on is the document this write's to answer for. */
        var everRecorded = false

        /** The document as it was once the fault came (and any edit with it): nothing may write it after. */
        var atFault: ByteArray? = null
        var job: Job? = null
        var onOperation: (String) -> Unit = {}

        /** What the document's app keeps of a write it reports as done (null: all of it). */
        var keepsOnly: ((ByteArray) -> ByteArray)? = null

        /** How many looks after the close still find the content of before (an app that shows a write a little later). */
        var showsLate = 0
        private var stale: ByteArray? = null

        /** True when this operation is the faulty one; it throws unless [beforeThrow] is to run first. */
        /** A second fault in the same run, by operation number (in the clean-up the first one started, too). */
        val more = HashMap<Int, String>()

        /** The faults that came in this run. */
        val met = HashSet<String>()

        fun op(name: String, beforeThrow: (() -> Unit)? = null) {
            if (dead) throw Died()
            operations++
            onOperation(name)
            val now = if (operations == faultAt) fault else more[operations] ?: return
            faulted = true
            met += now
            beforeThrow?.invoke()
            editAtFault?.let { if (bytes != null) bytes = it.copyOf() }
            atFault = bytes?.copyOf()
            when (now) {
                "die" -> { dead = true; throw Died() }
                // A cancel closes what is open: the operation under way fails, and the coroutine is cancelled.
                "cancel" -> { job?.cancel(); throw IOException("closed by the cancel at $name") }
                else -> throw IOException("failed at $name")
            }
        }

        fun restart() { dead = false; faultAt = -1; fault = "" }

        val document: ChosenDocument = opened(stopsAtACancel = true)

        /** The document through an opening of its own: a cancel of the write did not stop it. */
        val reopened: ChosenDocument = opened(stopsAtACancel = false)

        private fun opened(stopsAtACancel: Boolean): ChosenDocument = object : ChosenDocument {
            override fun openRead(): InputStream {
                // As the real one: its cancel signal has fired, and every later open through it is refused.
                if (stopsAtACancel && "cancel" in met) throw IOException("stopped by the cancel")
                op("openRead")
                val earlier = stale
                val all = if (earlier != null && showsLate > 0) { showsLate--; earlier } else bytes ?: throw IOException("the document is gone")
                return object : InputStream() {
                    val inner = ByteArrayInputStream(all)
                    override fun read() = inner.read()
                    override fun read(b: ByteArray, off: Int, len: Int): Int { op("read"); return inner.read(b, off, len) }
                }
            }
            override fun openWrite(): ChosenDocumentOutput {
                op("openWrite")
                if (bytes == null) throw IOException("the document is gone")
                if (showsLate > 0) stale = bytes?.copyOf()
                if (truncates) bytes = ByteArray(0)
                var at = 0
                fun put(b: ByteArray, off: Int, len: Int) {
                    val now = bytes ?: ByteArray(0)
                    bytes = now.copyOf(maxOf(now.size, at + len)).also { b.copyInto(it, at, off, off + len) }
                    at += len
                }
                return ChosenDocumentOutput(object : OutputStream() {
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        // Written straight into the document, as a provider does; a cut-off call leaves part of it.
                        op("write") {
                            val part = when (cut) { "one" -> minOf(1, len); "allButOne" -> maxOf(0, len - 1); else -> len / 2 }
                            put(b, off, part)
                        }
                        put(b, off, len)
                    }
                    override fun close() {
                        op("close")
                        keepsOnly?.let { kept -> bytes = bytes?.let(kept) }
                    }
                }, truncated = truncates)
            }
        }

        val keep = object : ChosenDocumentKeep {
            override fun keep(id: String, part: String, from: InputStream): Long {
                op("keep $part")
                if ("$id.$part" in kept) throw KeptNameTakenException("$id.$part") // as the real one: made only where none is
                // As the real file: made at once, and a copy cut off part way leaves what came before the failure.
                kept["$id.$part"] = ByteArray(0)
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val n = from.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    kept["$id.$part"] = out.toByteArray()
                }
                return out.size().toLong()
            }
            override fun openKept(id: String, part: String): InputStream { op("openKept"); return ByteArrayInputStream(kept.getValue("$id.$part")) }
            override fun holds(id: String, part: String): Boolean { op("holds"); return "$id.$part" in kept }
            override fun record(id: String, documentKey: String, displayName: String, addedGrant: Int) {
                op("record")
                records[id] = documentKey
                everRecorded = true
            }
            override fun records(): ChosenDocumentRecords {
                op("records")
                return ChosenDocumentRecords(records.map { ChosenDocumentRecord(it.key, it.value, "picture.png", recordAge, addedGrant = 3) }, emptyList())
            }
            override fun rescue(id: String) {
                op("rescue")
                rescued += kept.getValue("$id.$EARLIER")
            }
            override fun drop(id: String) { op("drop"); records.remove(id); kept.keys.removeAll { it.startsWith("$id.") } }
            override fun dropUnrecorded(claim: (String) -> Boolean, release: (String) -> Unit) {
                op("dropUnrecorded")
                for (id in kept.keys.map { it.substringBefore('.') }.toSet()) {
                    if (!claim(id)) continue
                    try {
                        if (id !in records.keys) kept.keys.removeAll { it.substringBefore('.') == id }
                    } finally {
                        release(id)
                    }
                }
            }
        }

        fun recover() = recoverChosenDocuments(keep, reopen = { reopened })

        fun copy(kind: Kind): World = World(kind).also {
            it.bytes = bytes?.copyOf()
            it.kept.putAll(kept)
            it.records.putAll(records)
            it.rescued.addAll(rescued)
        }
    }

    /** An id already holding another write's copies is left whole; the write takes a new one. */
    @Test fun aTakenIdIsNeverWrittenOverNorDroppedAndTheWriteTakesANewOne() = runBlocking {
        val world = World(Kind("the person's 3-byte file", byteArrayOf(1, 2, 3)))
        // Another document's write, recorded under the id this write's clock gives first.
        world.kept["kept-1.$EARLIER"] = byteArrayOf(7)
        world.kept["kept-1.$NEW"] = byteArrayOf(8)
        world.records["kept-1"] = "content://other"
        val ids = ArrayDeque(listOf("kept-1", "kept-1", "kept-2"))
        replaceChosenDocument(world.document, { world.reopened }, "content://doc", "picture.png", world.keep, source = { ByteArrayInputStream(byteArrayOf(4, 5)) }, addedGrant = 3,
            newId = { ids.removeFirst() })
        assertEquals(listOf(4, 5), world.bytes!!.map(Byte::toInt))
        assertEquals(listOf(7), world.kept.getValue("kept-1.$EARLIER").map(Byte::toInt), "the other write's earlier copy is as it was")
        assertEquals(listOf(8), world.kept.getValue("kept-1.$NEW").map(Byte::toInt))
        assertEquals("content://other", world.records["kept-1"], "and its record stays")
        assertTrue(ids.isEmpty(), "the write took a third id after two taken ones")
    }

    private fun run(world: World, from: ByteArray): Result<Unit> = runBlocking {
        // A supervisor: the write's own failure comes back through await, not by failing this test's scope.
        kotlinx.coroutines.supervisorScope { runIn(this, world, from) }
    }

    private suspend fun runIn(scope: kotlinx.coroutines.CoroutineScope, world: World, from: ByteArray): Result<Unit> {
        val task = scope.async(start = CoroutineStart.LAZY) {
            replaceChosenDocument(world.document, { world.reopened }, "content://doc", "picture.png", world.keep, source = { ByteArrayInputStream(from) }, addedGrant = 3)
        }
        world.job = task
        return try {
            task.start()
            Result.success(task.await())
        } catch (died: Died) {
            throw died
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
            Result.failure(failure)
        }
    }

    private fun canBeWritten(kind: Kind) = kind.truncates || kind.bytes.isEmpty()

    /** The person's earlier content is still theirs: in the document, rescued, or replaced by the whole new file. */
    private fun assertNothingLost(kind: Kind, from: ByteArray, world: World, where: String) {
        val now = world.bytes
        val inPlace = now != null && now.contentEquals(kind.bytes)
        val rescued = world.rescued.any { it.contentEquals(kind.bytes) }
        // Exactly the new file is what the person asked for, whoever wrote the last of it.
        val replacedWhole = now != null && now.contentEquals(from)
        if (kind.bytes.isNotEmpty() && !inPlace && !rescued && !replacedWhole) {
            fail("$where: the earlier content is neither in the document, rescued, nor replaced by the whole new file (${now?.size} bytes)")
        }
    }

    @Test
    fun whatThePersonHadIsNeverLostAtAnyOperation() {
        for (kind in kinds) for (from in sources) {
            val good = World(kind)
            val outcome = run(good, from)
            if (canBeWritten(kind)) {
                assertTrue(outcome.isSuccess, "$kind: a write with no fault succeeds: ${outcome.exceptionOrNull()}")
                assertContentEquals(from, good.bytes, "$kind: the new file is there")
            } else {
                assertTrue(outcome.isFailure, "$kind: a file of the person's that cannot be emptied first is not written over")
                assertContentEquals(kind.bytes, good.bytes, "$kind: and stays as it was")
            }
            assertTrue(good.records.isEmpty() && good.kept.isEmpty(), "$kind: nothing is left aside")
            val faulted = HashMap<String, Int>()
            val cases = buildList {
                for (fault in listOf("fail", "cancel", "die")) for (n in 1..good.operations) for (cut in listOf("one", "half", "allButOne")) {
                    add(Triple(fault, n, cut) to null)
                }
                // Another app writes the document just as this run fails: in this run too, the start of what was
                // written proves nothing (an edit to "NE" or to empty was overwritten with the earlier content).
                for (fault in listOf("fail", "cancel")) for (n in 1..good.operations) for (edit in editsInThisRun(from)) {
                    add(Triple(fault, n, "half") to edit)
                }
            }
            for ((case, edit) in cases) {
                val (fault, n, cut) = case
                val world = World(kind).apply { faultAt = n; this.fault = fault; this.cut = cut; editAtFault = edit }
                val where = "$kind, ${from.size} bytes, $fault at operation $n (cut: $cut)" +
                    (edit?.let { ", another app wrote ${it.size} bytes then" } ?: "")
                val result = try {
                    run(world, from)
                } catch (_: Died) {
                    null
                }
                if (!world.faulted) continue
                faulted.merge(fault, 1, Int::plus)
                if (result == null) {
                    afterADeath(kind, from, world, where, Random(where.hashCode()))
                    continue
                }
                // Every operation is part of the write, the removal of its record too: no fault is told as done.
                assertTrue(result.isFailure, "$where: told as done")
                // A failure or a cancel in this process: the same rule as after a restart. Never written after the
                // fault; the earlier content is there whole or rescued; nothing left aside.
                assertContentEquals(world.atFault, world.bytes, "$where: the document was written after the failure")
                // Before the record the document was never touched: what another app wrote then is that app's own.
                // (While a record still waits, the earlier content is still kept: checked once it is settled.)
                if (world.everRecorded && world.records.isEmpty()) assertNothingLost(kind, from, world, where)
                if (world.records.isNotEmpty()) {
                    // The settling's own read met the fault: the record waits for the next start, which settles it.
                    world.restart()
                    world.recover()
                    assertContentEquals(world.atFault, world.bytes, "$where, then the next start: the document was written")
                    assertNothingLost(kind, from, world, "$where, then the next start")
                }
                assertTrue(world.records.isEmpty() && world.kept.isEmpty(), "$where: nothing left aside")
            }
            for (fault in listOf("fail", "cancel", "die")) assertTrue((faulted[fault] ?: 0) > 0, "$kind: no $fault was injected")
        }
    }

    /**
     * Two faults in one write: a failure or a cancel at each operation, then a failure, a cancel or a kill at each
     * operation after it (the clean-up the first started: the settling, the rescue, the drop). The same rules hold as
     * with one: the document is never written after a fault, the earlier content is kept or rescued, and nothing is
     * left aside once the next start has run. Each pair must come in some run (zero is not a pass).
     */
    @Test
    fun twoFaultsInOneWriteLoseNothing() {
        val pairs = listOf("fail" to "fail", "fail" to "cancel", "fail" to "die", "cancel" to "fail", "cancel" to "die")
        for (kind in kinds) for (from in sources.take(2)) {
            val good = World(kind)
            val _ = run(good, from)
            val met = HashMap<Pair<String, String>, Int>()
            for ((first, second) in pairs) for (n in 1..good.operations) {
                val alone = World(kind).apply { faultAt = n; fault = first }
                try { val _ = run(alone, from) } catch (_: Died) { }
                if (!alone.faulted) continue
                for (m in n + 1..alone.operations + 1) {
                    val world = World(kind).apply { faultAt = n; fault = first; more[m] = second }
                    val where = "$kind, ${from.size} bytes, $first at operation $n and $second at $m"
                    val result = try {
                        run(world, from)
                    } catch (_: Died) {
                        null
                    }
                    if (first in world.met && second in world.met) met.merge(first to second, 1, Int::plus)
                    val atLastFault = world.atFault
                    if (result?.isSuccess == true) {
                        assertContentEquals(from, world.bytes, "$where: told as done, so the new file is there")
                    } else if (world.faulted) {
                        assertContentEquals(atLastFault, world.bytes, "$where: the document was written after the fault")
                    }
                    // The next start (after the kill, or to settle a record a fault left): never writes the document.
                    val before = world.bytes?.copyOf()
                    world.restart()
                    world.more.clear()
                    world.recover()
                    assertContentEquals(before, world.bytes, "$where, then the next start: the document was written")
                    if (world.everRecorded || result?.isSuccess == true) assertNothingLost(kind, from, world, "$where, then the next start")
                    assertTrue(world.records.isEmpty() && world.kept.isEmpty(), "$where, then the next start: something left aside")
                }
            }
            val unmet = pairs.filter { (met[it] ?: 0) == 0 }
            assertTrue(unmet.isEmpty(), "$kind, ${from.size} bytes: pairs no run met: $unmet")
        }
    }

    /** What another app may write while this run is writing: the start of the new file, empty, an edit. */
    private fun editsInThisRun(from: ByteArray): List<ByteArray> =
        listOf(from.copyOf(minOf(2, from.size)), ByteArray(0), "USER-EDIT".encodeToByteArray())

    /** What another app may leave in the document while this process is dead (seeded). */
    private fun outsideStates(kind: Kind, from: ByteArray, random: Random): List<Pair<String, ByteArray?>> = buildList {
        add("left alone" to null)
        add("edited" to "USER-EDIT".encodeToByteArray())
        add("emptied" to ByteArray(0))
        add("deleted" to null)
        add("made the earlier content again" to kind.bytes.copyOf())
        add("made the new content" to from.copyOf())
        if (from.size > 1) add("cut to the start of the new content" to from.copyOf(random.nextInt(1, from.size)))
        if (kind.bytes.size > 1) add("cut to the start of the earlier content" to kind.bytes.copyOf(kind.bytes.size - 1))
        if (kind.bytes.isNotEmpty()) add("same size, other bytes" to ByteArray(kind.bytes.size) { (kind.bytes[it] + 1).toByte() })
        add("random" to random.nextBytes(random.nextInt(0, 300)))
    }

    /** The process died: another app acts, and then the next start, itself failed and killed at each of its steps. */
    private fun afterADeath(kind: Kind, from: ByteArray, died: World, where: String, random: Random) {
        if (died.records.isEmpty()) {
            // Killed before the record (the document is written only after it): untouched, so what another app does to
            // it next is that app's, not a loss of ours. Killed after the record was dropped: the write was whole.
            val untouched = died.bytes.contentEquals(kind.bytes)
            val whole = canBeWritten(kind) && died.bytes.contentEquals(from)
            assertTrue(untouched || whole, "$where: no record, yet the document is neither as it was nor the whole new file")
            return
        }
        for ((what, content) in outsideStates(kind, from, random)) {
            val world = died.copy(kind)
            when (what) {
                "left alone" -> Unit
                "deleted" -> world.bytes = null
                else -> world.bytes = content
            }
            val before = world.bytes?.copyOf()
            val here = "$where, then another app $what"
            world.recover()
            // After a restart the document is never written: whatever anyone left is left.
            assertContentEquals(before, world.bytes, "$here: the next start wrote the document")
            if (what == "deleted") {
                // It cannot be read: the record and the copies wait (it may come back), then a week on it is rescued.
                val hasEarlier = kind.bytes.isNotEmpty()
                assertTrue(world.records.isNotEmpty() && (!hasEarlier || world.kept.keys.any { it.endsWith(".$EARLIER") }), "$here: waits")
                world.recordAge = CHOSEN_DOCUMENT_RECORD_KEEP_MILLIS + 1
                world.recover()
            }
            assertNothingLost(kind, from, world, here)
            assertTrue(world.records.isEmpty(), "$here: no record left")
        }
        // The next start itself, failed or killed at each of its steps, then again.
        val counting = died.copy(kind).apply { operations = 0; recover() }
        for (fault in listOf("fail", "die")) for (m in 1..counting.operations) {
            val world = died.copy(kind).apply { operations = 0; faultAt = m; this.fault = fault }
            val before = world.bytes?.copyOf()
            try {
                world.recover()
            } catch (_: Died) {
            } catch (_: IOException) {
                // The list of records did not read: the start fails (it is never "no records") and the next one tries again.
            }
            world.restart()
            world.recover()
            val here = "$where, then the next start with $fault at its operation $m, then another"
            assertContentEquals(before, world.bytes, "$here: the document was written")
            assertNothingLost(kind, from, world, here)
            assertTrue(world.records.isEmpty(), "$here: no record left")
        }
    }

    /**
     * Copies made before the record are removed at once when the write fails there (a full disk), and those a kill
     * leaves are removed at the next start even when no record is left at all.
     */
    @Test
    fun noCopyIsLeftBehindBeforeTheRecord() {
        val full = World(kinds.first())
        full.onOperation = { if (it == "keep $NEW") throw IOException("no space left") }
        assertTrue(run(full, sources.last()).isFailure)
        assertTrue(full.kept.isEmpty() && full.records.isEmpty(), "copies made before the failure: ${full.kept.keys}")
        assertContentEquals(kinds.first().bytes, full.bytes)

        val killed = World(kinds.first())
        killed.onOperation = { if (it == "keep $NEW") { killed.dead = true; throw Died() } }
        try { run(killed, sources.last()) } catch (_: Died) { }
        assertTrue(killed.kept.isNotEmpty() && killed.records.isEmpty(), "a kill leaves the copy made so far")
        killed.onOperation = {}
        killed.restart()
        killed.recover()
        assertTrue(killed.kept.isEmpty(), "swept at the next start with no record: ${killed.kept.keys}")
    }

    /** A source that cannot be opened changes nothing at all: the document is not even read. */
    @Test
    fun aSourceThatCannotBeReadTouchesNothing() = runBlocking<Unit> {
        val world = World(kinds.first())
        val result = runCatching {
            replaceChosenDocument(world.document, { world.reopened }, "content://doc", "picture.png", world.keep, source = { throw IOException("no such file") }, addedGrant = 3)
        }
        assertTrue(result.isFailure)
        assertEquals(0, world.operations)
        assertContentEquals(kinds.first().bytes, world.bytes)
    }

    /** An empty file the person made a moment ago, and a write that fails: it is still there, empty, never deleted. */
    @Test
    fun anEmptyFileMadeJustNowIsNeverDeleted() {
        val world = World(kinds.first { it.bytes.isEmpty() && it.truncates }).apply { faultAt = 10; fault = "fail" }
        assertTrue(run(world, sources.last()).isFailure)
        assertTrue(world.bytes != null, "the file is still there")
    }

    /** "OL" left of "OLD" by a cut-off put-back is not taken as whole: the next start rescues "OLD" and leaves "OL". */
    @Test
    fun theStartOfTheEarlierContentIsNotTakenAsAllOfIt() {
        val world = World(kinds.first { it.bytes.size == 3 })
        world.kept["old.$EARLIER"] = "OLD".encodeToByteArray()
        world.kept["old.$NEW"] = "NEW".encodeToByteArray()
        world.records["old"] = "content://doc"
        world.bytes = "OL".encodeToByteArray()
        world.recover()
        assertContentEquals("OL".encodeToByteArray(), world.bytes)
        assertEquals(listOf("OLD"), world.rescued.map { it.decodeToString() })
        assertTrue(world.records.isEmpty())
    }

    /** A rescue that fails keeps the record and both copies for the next start, which rescues it then. */
    @Test
    fun aRescueThatFailsIsTriedAgain() {
        // Killed in the middle of writing the new file (operation 31 is its second piece).
        val died = World(kinds.first()).apply { faultAt = 31; fault = "die" }
        try { run(died, sources.last()) } catch (_: Died) { }
        assertTrue(died.faulted && died.records.isNotEmpty(), "the write was killed with its record in place")
        died.restart()
        died.bytes = "USER-EDIT".encodeToByteArray()
        val failing = died.copy(kinds.first()).apply { operations = 0 }
        failing.onOperation = { if (it == "rescue") throw IOException("Downloads is full") }
        failing.recover()
        assertTrue(failing.records.isNotEmpty() && failing.rescued.isEmpty(), "the record waits")
        failing.onOperation = {}
        failing.recover()
        assertEquals(1, failing.rescued.size)
        assertContentEquals(kinds.first().bytes, failing.rescued.single())
        assertTrue(failing.records.isEmpty())
    }

    /**
     * The next start's check and a new write of the same document never overlap: the check leaves a document a write
     * is working on to that write (and its copies), and a second write of it is refused at once. Paused while the
     * copies are made (no record yet: they must not be swept as unrecorded) and once the record is there (the check
     * must not settle it under the write).
     */
    @Test
    fun aWriteAndANextStartCheckOfTheSameDocumentNeverOverlap() {
        for (pauseAt in listOf("keep $NEW", "openWrite")) checkOverlap(pauseAt)
    }

    private fun checkOverlap(pauseAt: String) = runBlocking<Unit> {
        val world = World(kinds.first())
        val reached = CompletableDeferred<Unit>()
        val go = java.util.concurrent.CountDownLatch(1)
        world.onOperation = { name -> if (name == pauseAt && !reached.isCompleted) { reached.complete(Unit); go.await() } }
        val writing = async(Dispatchers.IO) {
            replaceChosenDocument(world.document, { world.reopened }, "content://doc", "picture.png", world.keep, source = { ByteArrayInputStream(sources.last()) }, addedGrant = 3)
        }
        try {
            reached.await()
            world.onOperation = {}
            val before = world.bytes?.copyOf()
            val keptBefore = world.kept.keys.toSet()
            withContext(Dispatchers.IO) { world.recover() }
            assertContentEquals(before, world.bytes, "paused at $pauseAt: the check left the document to the write under way")
            assertEquals(keptBefore, world.kept.keys.toSet(), "paused at $pauseAt: and the copies it is making")
            assertFailsWith<ChosenDocumentBusyException> {
                replaceChosenDocument(world.document, { world.reopened }, "content://doc", "picture.png", world.keep, source = { ByteArrayInputStream(sources.first()) }, addedGrant = 3)
            }
        } finally {
            // Always let the write go on: a failed check must fail the test, not leave it waiting for ever.
            go.countDown()
        }
        writing.await()
        assertContentEquals(sources.last(), world.bytes, "paused at $pauseAt: the write under way finished")
        assertTrue(world.records.isEmpty() && world.kept.isEmpty())
    }

    /** A record owed from a killed write is settled (never by writing) before a new write of the same document. */
    @Test
    fun aNewWriteSettlesARecordOwedToItsDocumentFirst() {
        val world = World(kinds.first())
        world.kept["old.$EARLIER"] = "EVEN-OLDER".encodeToByteArray()
        world.kept["old.$NEW"] = kinds.first().bytes
        world.records["old"] = "content://doc"
        // The document holds exactly what that write was writing: it ends, and the new write keeps that content.
        assertTrue(run(world, sources.first()).isSuccess)
        assertContentEquals(sources.first(), world.bytes)
        assertTrue(world.records.isEmpty() && world.kept.isEmpty() && world.rescued.isEmpty())
    }

    /**
     * The document's app takes every byte, reports no failure, and kept nothing, a part, or other bytes: it is told as
     * failed, and the earlier content is rescued. It was told as saved, and the only copy of the earlier content dropped.
     */
    @Test
    fun anAppThatKeptLessThanItWasGivenNeverCostsTheEarlierContent() {
        val keeps = mapOf<String, (ByteArray) -> ByteArray>(
            "nothing" to { _ -> ByteArray(0) }, "half" to { b -> b.copyOf(b.size / 2) }, "all but a byte" to { b -> b.copyOf(b.size - 1) },
            "as many other bytes" to { b -> ByteArray(b.size) { (b[it] + 1).toByte() } }, "more than it was given" to { b -> b + byteArrayOf(1) },
        )
        for (kind in kinds.filter(::canBeWritten)) for (from in sources.take(2)) for ((what, keepsOnly) in keeps) {
            val world = World(kind).apply { this.keepsOnly = keepsOnly }
            val where = "$kind, ${from.size} bytes, kept $what"
            assertTrue(run(world, from).exceptionOrNull() is ChosenDocumentNotKeptException, "$where: told as done")
            assertNothingLost(kind, from, world, where)
            assertTrue(world.records.isEmpty() && world.kept.isEmpty(), "$where: left aside")
        }
    }

    /** An app that shows the new content only a little later is no failure. */
    @Test
    fun aContentThatShowsALittleLaterIsSaved() {
        for (late in 1 until READ_BACK_WAITS_MILLIS.size) {
            val world = World(kinds.first()).apply { showsLate = late }
            // The looks before the write are not counted: [World.showsLate] starts at the opening for writing.
            assertTrue(run(world, sources.first()).isSuccess, "shown at look ${late + 1}")
            assertContentEquals(sources.first(), world.bytes)
            assertTrue(world.rescued.isEmpty())
        }
    }
}
