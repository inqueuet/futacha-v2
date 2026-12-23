package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Saves of one name across a killed process: what a later save wrote, and what another app put there while the app was
 * dead, stay after any number of starts. The single-save sweeps (SaveFaultSweepTest, SaveInterferenceSweepTest,
 * CombinedFaultSweepTest) never saved the name a second time after the kill, and never put another app's file under
 * the usual name: a start finishing the killed save removed the later save's file, or the other app's, as the earlier
 * one, and put the killed save's content back.
 */
class ReplaceAcrossKillsSweepTest {
    private val folder = SaveLocation.TreeUri("content://tree/kills")
    private val old = "old".encodeToByteArray()
    private val first = "aaa".encodeToByteArray()
    private val second = "bbb".encodeToByteArray()

    /** A storage that cannot rename: the new file is copied into the name. */
    private fun noRename(disk: FaultyFileSystem) = object : FileSystem by disk {
        override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String) =
            Result.success<RenameOutcome>(RenameOutcome.Unsupported)
    }

    private fun on(fs: FaultyFileSystem, renames: Boolean): FileSystem = if (renames) fs else noRename(fs)

    /** Kills the first save of [first] at step [kill]; null when the save ended before that step. */
    private fun killedFirstSave(hadOld: Boolean, renames: Boolean, kill: Int): FaultyFileSystem? = runBlocking {
        val fs = FaultyFileSystem()
        if (hadOld) fs.anotherAppMakes(folder, "d/x", old)
        fs.dieAt = kill
        try {
            val _ = on(fs, renames).replaceFile(folder, "d/x", first)
        } catch (_: ProcessDied) {
        }
        if (!fs.dead) null else fs.also { it.restart() }
    }

    private suspend fun FileSystem.read(): ByteArray? = readBytesWithin(folder, "d/x", 1_000).getOrNull()

    /**
     * The later save, made after the killed one with a fault at each of its steps, is what every later start reads; or
     * it fails, and a read gives what it gave before, or fails.
     */
    @Test fun aLaterSaveIsKeptHoweverTheEarlierOneWasKilled() = runBlocking {
        var killed = 0
        var besideARemoval = 0
        var keptWithoutFault = 0
        var keptWithFault = 0
        var refused = 0
        for (renames in listOf(true, false)) for (hadOld in listOf(true, false)) for (kill in 1..80) {
            if (killedFirstSave(hadOld, renames, kill) == null) break
            killed++
            for (fault in listOf<Int?>(null) + (1..60)) {
                val fs = killedFirstSave(hadOld, renames, kill)!!
                val readBefore = on(fs, renames).read()?.toList()
                val earlier = fs.writeJournalEntries()
                val earlierRecords = earlier.map { it.path }.toSet()
                // Only the removal of a cut hidden file is left of these: they never give the name anything, and may stay.
                val onlyToRemove = earlier.filter { readRecordOf(it.entry) is ReadRecord.CutHidden }.map { it.path }.toSet()
                fs.resetCounting(failAt = fault)
                val saved = on(fs, renames).replaceFile(folder, "d/x", second)
                val failedAt = fs.failed
                // A fault past the save's last step made nothing fail: the run without a fault already tried it.
                if (fault != null && failedAt == null) continue
                val log = fs.log.toList()
                fs.resetCounting()
                val where = "renames=$renames, old=$hadOld, the first save killed at $kill, the second failing at $failedAt"
                // The second save writes its own record only once the earlier one is gone: two records for one name
                // (the earlier whole, the later one) made reads fail as ambiguous, and which was newer was not known.
                val ownRecord = log.indexOfFirst { step ->
                    Regex("""^\d+ writeBytes ($WRITE_JOURNAL_DIRECTORY/\S+)""").find(step)?.groupValues?.get(1)?.let { it !in earlierRecords } == true
                }
                if (ownRecord >= 0) for (record in earlierRecords - onlyToRemove) {
                    val removed = log.indexOfFirst { it.endsWith(" delete $record") }
                    if (removed !in 0 until ownRecord) fail("$where: the save wrote its record while $record was there: $log")
                }
                if (saved.isFailure) {
                    refused++
                    val now = on(fs, renames).read()?.toList()
                    if (now != null && now != readBefore && now != second.toList()) fail("after a failed second save ($where): $now")
                    continue
                }
                if (failedAt == null) keptWithoutFault++ else keptWithFault++
                if (fs.writeJournalEntries().any { it.path in onlyToRemove }) besideARemoval++
                assertEquals(second.toList(), on(fs, renames).read()?.toList(), "read right after the second save ($where)")
                repeat(2) { start ->
                    fs.restart()
                    on(fs, renames).finishInterruptedWrites()
                    assertEquals(second.toList(), on(fs, renames).read()?.toList(), "read after start ${start + 1} ($where)")
                }
                assertEquals(emptyList(), fs.writeJournalEntries().map { it.path }, "a record is left after the starts ($where)")
                assertEquals(emptyList(), fs.snapshot().keys.filter { ".partial-" in it }, "a hidden file is left after the starts ($where)")
            }
        }
        assertTrue(killed > 0 && besideARemoval > 0 && keptWithoutFault > 0 && keptWithFault > 0 && refused > 0,
            "the sweep tried nothing: $killed $besideARemoval $keptWithoutFault $keptWithFault $refused")
    }

    /**
     * Another app's file under the name, made while the app was dead, is never removed or written over by the starts
     * that finish the killed save, whatever it holds (the earlier content, the killed save's, nothing, other bytes),
     * and nothing whole of the killed save is lost.
     */
    @Test fun anotherAppsFileMadeWhileTheAppWasDeadIsKept() = runBlocking {
        val theirs = listOf(old, first, ByteArray(0), "zzz".encodeToByteArray(), "aaa and more".encodeToByteArray())
        var tried = 0
        for (renames in listOf(true, false)) for (hadOld in listOf(true, false)) for (kill in 1..80) {
            if (killedFirstSave(hadOld, renames, kill) == null) break
            for (content in theirs) {
                val fs = killedFirstSave(hadOld, renames, kill)!!
                // Only a save whose record said its new file was whole had committed; a cut one is rightly removed.
                val committed = fs.writeJournalEntries().any { it.entry.state != WriteState.Writing }
                fs.resetCounting()
                // Whether the killed save's bytes are somewhere other than the name, which the other app writes over (a
                // loss of the file there is theirs to make).
                val elsewhereBefore = committed && fs.snapshot().any { (at, bytes) -> !at.endsWith("/d/x") && bytes == first.toList() }
                val path = fs.anotherAppMakes(folder, "d/x", content)
                repeat(2) { on(fs, renames).finishInterruptedWrites() }
                tried++
                val where = "renames=$renames, old=$hadOld, killed at $kill"
                assertEquals(content.toList(), fs.snapshot()[path], "$where: another app's ${content.decodeToString()} was not kept")
                // Kept somewhere: in a file of ours, or in theirs when it holds the very same bytes (then nothing is lost).
                val keptAfter = fs.snapshot().values.any { it == first.toList() }
                assertTrue(!elsewhereBefore || keptAfter, "$where: the killed save's whole file was lost")
            }
        }
        assertTrue(tried > 0, "the sweep tried nothing")
    }

    /**
     * A record that cannot be read for a moment, or a file whose presence cannot be told, never has a reader take another
     * content for the file than the one a start leaves under the name: the read fails, or gives that content (the file
     * under the name when there is one, which a start never removes; else the whole new file).
     */
    @Test fun aRecordThatCannotBeReadNeverGivesAnotherContent() = runBlocking {
        var failures = 0
        for (earlierThere in listOf(true, false)) for (earlierSaidRemoved in listOf(true, false)) for (step in 1..12) {
            val fs = FaultyFileSystem()
            if (earlierThere) fs.anotherAppMakes(folder, "d/x", old)
            fs.anotherAppMakes(folder, "d/.new", "new".encodeToByteArray())
            val entry = WriteJournalEntry(folder, "d/x", "d/.new", WriteState.Whole, bytes = 3, earlierRemoved = earlierSaidRemoved)
            // Left by a killed process (not this one's live write, which a start leaves alone).
            fs.writeString("$WRITE_JOURNAL_DIRECTORY/left.json", kotlinx.serialization.json.Json.encodeToString(
                WriteJournalEntry.serializer(), entry)).getOrThrow()
            val left = if (earlierThere) old else "new".encodeToByteArray()
            fs.resetCounting(failAt = step)
            val read = fs.readBytesWithin(folder, "d/x", 50)
            if (fs.failed != null) failures++
            val where = "earlier there $earlierThere, said removed $earlierSaidRemoved, with ${fs.failed}"
            read.onSuccess { bytes -> if (!bytes.contentEquals(left)) fail("$where: read ${bytes.decodeToString()}") }
            // What a start leaves is what was read.
            fs.resetCounting()
            fs.finishInterruptedWrites()
            assertEquals(left.toList(), fs.readBytesWithin(folder, "d/x", 50).getOrThrow().toList(), "$where: after a start")
        }
        assertTrue(failures > 0, "no step failed")
    }

    /**
     * Two whole new files recorded for one name (left by an earlier version): which is newer is not known, so a read
     * fails rather than pick one by the records' random names, and a start keeps both (one under the name, one beside
     * it), whichever record it lists first.
     */
    @Test fun twoWholeNewFilesForOneNameAreBothKept() = runBlocking {
        for (order in listOf("a" to "b", "b" to "a")) {
            val fs = FaultyFileSystem()
            fs.anotherAppMakes(folder, "d/.one", first)
            fs.anotherAppMakes(folder, "d/.two", second)
            fs.writeString("$WRITE_JOURNAL_DIRECTORY/${order.first}.json", record("d/.one")).getOrThrow()
            fs.writeString("$WRITE_JOURNAL_DIRECTORY/${order.second}.json", record("d/.two")).getOrThrow()
            assertTrue(fs.readBytesWithin(folder, "d/x", 50).isFailure, "$order: a read picked one of two")
            fs.finishInterruptedWrites()
            val contents = fs.snapshot().filterKeys { WRITE_JOURNAL_DIRECTORY !in it }.values.toList()
            assertTrue(first.toList() in contents && second.toList() in contents, "$order: one was lost: $contents")
            assertEquals(emptyList(), fs.writeJournalEntries(), "$order: a record stayed")
        }
    }

    /**
     * A record of a form this version cannot read (a later version's state, read after going back to this one) is set
     * aside whole, never removed, and the hidden file it names is left as it is.
     */
    @Test fun aRecordOfAnUnknownFormIsSetAsideWithItsFile() = runBlocking {
        val fs = FaultyFileSystem()
        fs.anotherAppMakes(folder, "d/.later", second)
        val later = record("d/.later").replace("\"Whole\"", "\"Sealed\"")
        assertTrue("Sealed" in later)
        fs.writeString("$WRITE_JOURNAL_DIRECTORY/later.json", later).getOrThrow()
        fs.finishInterruptedWrites()
        assertEquals(later, fs.readStringWithin("$WRITE_JOURNAL_SET_ASIDE_DIRECTORY/later.json", 10_000).getOrThrow())
        assertEquals(second.toList(), fs.readBytesWithin(folder, "d/.later", 50).getOrThrow().toList())
        assertEquals(emptyList(), fs.writeJournalEntries())
    }

    /**
     * A second save of a file whose save is under way in this process is refused at once and writes nothing, so two whole
     * new files are never recorded for one name (which is newer could not be told); the first ends whole, and a save
     * after it goes through.
     */
    @Test fun aSecondSaveOfAFileUnderWayIsRefused() = runBlocking {
        for (renames in listOf(true, false)) kotlinx.coroutines.coroutineScope {
            val fs = FaultyFileSystem()
            fs.anotherAppMakes(folder, "d/x", old)
            val firstWriting = kotlinx.coroutines.CompletableDeferred<Unit>()
            val firstGoesOn = kotlinx.coroutines.CompletableDeferred<Unit>()
            val a = async(kotlinx.coroutines.Dispatchers.Default) {
                on(fs, renames).writeByteStreamReplacing(folder, "d/x") { sink ->
                    sink.write(first)
                    firstWriting.complete(Unit)
                    firstGoesOn.await()
                }
            }
            firstWriting.await()
            val before = fs.snapshot()
            val refused = on(fs, renames).writeByteStreamReplacing(folder, "d/x") { sink -> sink.write(second) }
            assertTrue(refused.exceptionOrNull() is FileBusyException, "renames=$renames: $refused")
            assertEquals(before, fs.snapshot(), "renames=$renames: the refused save wrote something")
            firstGoesOn.complete(Unit)
            assertTrue(a.await().isSuccess, "renames=$renames")
            assertEquals(first.toList(), on(fs, renames).read()?.toList(), "renames=$renames")
            assertTrue(on(fs, renames).replaceFile(folder, "d/x", second).isSuccess, "renames=$renames: the save after it")
            assertEquals(second.toList(), on(fs, renames).read()?.toList(), "renames=$renames")
        }
    }

    private fun record(own: String): String = kotlinx.serialization.json.Json.encodeToString(
        WriteJournalEntry.serializer(), WriteJournalEntry(folder, "d/x", own, WriteState.Whole, bytes = 3),
    )
}
