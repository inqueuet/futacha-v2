package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every way a save takes a name, with another app making a file under that name just before, at each such step in
 * turn ([sweepNameTaking]): the other app's file stays as it made it, and nothing of ours is lost or cut. The fault
 * sweep ([SaveFaultSweepTest]) only fails our own steps; a fix tested that way alone missed a name taken in between.
 *
 * All saves into a folder go through [writeNewFile], [writeByteStreamReplacing] or [writeNewByteStream] (and the
 * futaber MHT placement), so these cover each of them in every kind of storage, then a few whole saves end to end.
 */
class SaveInterferenceSweepTest {
    private val locations = listOf(SaveLocation.Path("/data/saves"), SaveLocation.TreeUri("content://tree/x"))
    private val old = ByteArray(300) { 1 }
    private val new = ByteArray(500) { 2 }

    /** Partial files of a killed write and dated names are ours by name; their bytes are still checked to be whole. */
    private fun ourTemp(path: String) = path.contains(".partial-")

    /** A storage whose provider cannot rename: the replacing write copies into the usual name instead. */
    private fun noRename(disk: FaultyFileSystem) = object : FileSystem by disk {
        override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String) =
            Result.success<RenameOutcome>(RenameOutcome.Unsupported)
    }

    @Test
    fun aNewFileUnderTheFirstFreeName() = runBlocking {
        for (location in locations) {
            val runs = sweepNameTaking(
                setup = { fs -> fs.writeBytes(location, "d/name.bin", old).getOrThrow() },
                action = { fs -> fs.writeNewFile(location, "d", "name", "bin", listOf("name.bin", "name-2.bin", "name-3.bin")) { it.write(new) } },
                check = { fs, before, good, taken -> assertTheirsKeptAndNothingLost(fs.snapshot(), before, good, taken, fs.theirs) },
            )
            assertTrue(runs > 0, "another app took a name in some run")
        }
    }

    @Test
    fun aReplacedFileWithAnEarlierOne() = runBlocking {
        for (location in locations) {
            sweepNameTaking(
                // In a folder of the app's the file is swapped in one step and takes no free name.
                takesAName = location is SaveLocation.TreeUri,
                setup = { fs -> fs.writeBytes(location, "d/kept.zip", old).getOrThrow() },
                action = { fs -> fs.writeByteStreamReplacing(location, "d/kept.zip") { it.write(new) }.getOrThrow() },
                check = { fs, before, good, taken ->
                    assertTheirsKeptAndNothingLost(fs.snapshot(), before, good, taken, fs.theirs, leftoverAllowed = ::ourTemp)
                },
            )
        }
    }

    @Test
    fun aReplacedFileWithoutAnEarlierOne() = runBlocking {
        val location = SaveLocation.TreeUri("content://tree/x")
        val runs = sweepNameTaking(
            setup = { fs -> fs.writeBytes(location, "d/other.bin", old).getOrThrow() },
            action = { fs -> fs.writeByteStreamReplacing(location, "d/first.zip") { it.write(new) }.getOrThrow() },
            check = { fs, before, good, taken ->
                assertTheirsKeptAndNothingLost(fs.snapshot(), before, good, taken, fs.theirs, leftoverAllowed = ::ourTemp)
            },
        )
        assertTrue(runs > 0, "another app took a name in some run")
    }

    @Test
    fun aReplacedFileWhereTheStorageCannotRename() = runBlocking {
        val location = SaveLocation.TreeUri("content://tree/x")
        for (earlier in listOf(true, false)) {
            val runs = sweepNameTaking(
                setup = { fs -> if (earlier) fs.writeBytes(location, "d/kept.zip", old).getOrThrow() },
                action = { fs -> noRename(fs).writeByteStreamReplacing(location, "d/kept.zip") { it.write(new) }.getOrThrow() },
                check = { fs, before, good, taken ->
                    // The good run copies into the usual name and removes the dated file; with the name taken, the
                    // dated file is kept whole instead.
                    assertTheirsKeptAndNothingLost(fs.snapshot(), before, good, taken, fs.theirs, leftoverAllowed = ::ourTemp)
                },
            )
            assertTrue(runs > 0, "another app took a name in some run (earlier file: $earlier)")
        }
    }

    @Test
    fun aFileMadeOnlyIfTheNameIsFree() = runBlocking {
        for (location in locations) {
            val runs = sweepNameTaking(
                setup = { fs -> fs.writeBytes(location, "d/other.bin", old).getOrThrow() },
                action = { fs -> val _ = fs.writeNewByteStream(location, "d/n.bin") { it.write(new) }.getOrThrow() },
                // Taken, the call answers null and writes nothing: the caller chooses another name.
                check = { fs, before, good, taken ->
                    assertTheirsKeptAndNothingLost(fs.snapshot(), before, good, taken, fs.theirs, savedRequired = false)
                },
            )
            assertTrue(runs > 0, "another app took a name in some run")
        }
    }

    /**
     * Another app replaces a file right after this save made it: its file is never written into or removed. The writes
     * after the making used to find the file again by its name, and so wrote into the other app's file (or removed it
     * when the write failed).
     */
    @Test
    fun aFileSwappedRightAfterItWasMadeIsLeftAlone() = runBlocking {
        val actions: List<Pair<String, suspend (FaultyFileSystem, SaveLocation) -> Unit>> = listOf(
            "a new file" to { fs, location -> val _ = fs.writeNewByteStream(location, "d/n.bin") { it.write(new) }.getOrThrow() },
            "a new file under the first free name" to { fs, location ->
                val _ = fs.writeNewFile(location, "d", "name", "bin", listOf("name.bin", "name-2.bin")) { it.write(new) }
            },
            "a replace" to { fs, location -> val _ = fs.writeByteStreamReplacing(location, "d/kept.zip") { it.write(new) }.getOrThrow() },
            "a replace where the storage cannot rename" to { fs, location ->
                val _ = noRename(fs).writeByteStreamReplacing(location, "d/kept.zip") { it.write(new) }.getOrThrow()
            },
        )
        var swapped = 0
        for (location in locations) for ((what, action) in actions) {
            swapped += sweepMadeFileSwaps(
                setup = { fs -> fs.writeBytes(location, "d/kept.zip", old).getOrThrow() },
                action = { fs -> action(fs, location) },
                check = { fs, before, good, taken ->
                    try {
                        assertTheirsKeptAndNothingLost(fs.snapshot(), before, good, taken, fs.theirs, savedRequired = false,
                            leftoverAllowed = ::ourTemp)
                    } catch (failure: AssertionError) {
                        throw AssertionError("$what in $location", failure)
                    }
                },
            )
        }
        assertTrue(swapped > 0, "another app replaced a made file in some run")
    }

    @Test
    fun toshiakisSettingsBackup() = runBlocking {
        for (location in locations) {
            sweepNameTaking(
                takesAName = location is SaveLocation.TreeUri,
                setup = { fs -> fs.writeString(location, "futaba_settings.txt", "old backup").getOrThrow() },
                action = { fs ->
                    com.valoser.futacha.shared.ui.toshiaki.toshiakiWriteBackupFile(fs, location, "futaba_settings.txt", "new backup")
                },
                check = { fs, before, good, taken ->
                    assertTheirsKeptAndNothingLost(fs.snapshot(), before, good, taken, fs.theirs, leftoverAllowed = ::ourTemp)
                },
            )
        }
    }

    @Test
    fun futabersMhtSavesAndImports() = runBlocking {
        val fake = com.valoser.futacha.shared.network.http.testing.FakeHttp(
            com.valoser.futacha.shared.network.http.testing.HttpStack.OkHttp
        ) { respond("", 404) }
        try {
            val board = com.valoser.futacha.shared.model.BoardSummary("may27", "test", "", "https://may.2chan.net/27/", "")
            suspend fun FaultyFileSystem.saveThread(id: String, now: Long) {
                val ref = com.valoser.futacha.shared.ui.futaber.FutaberThreadRef("may27", id, "Thread $id", "", 1)
                val post = com.valoser.futacha.shared.model.Post(id, 0, null, null, "test", null, "hello", null, null)
                com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtLibrary(this, fake.http)
                    .save(board, ref, com.valoser.futacha.shared.model.ThreadPage(id, null, null, null, listOf(post)), false, now)
                    .getOrThrow()
            }
            var outside = ByteArray(0)
            val runs = sweepNameTaking(
                setup = { fs ->
                    fs.saveThread("123456", 150L)
                    outside = fs.snapshot().entries.first { it.key.endsWith("123456.mht") }.value.toByteArray()
                },
                action = { fs ->
                    fs.saveThread("324989", 300L)
                    com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtLibrary(fs, fake.http).import(outside, "outside.mht", 400L).getOrThrow()
                },
                check = { fs, before, good, taken ->
                    // The MHT index is written again with what is there; its bytes may differ from the good run's.
                    val files = { m: Map<String, List<Byte>> -> m.filterKeys { it.endsWith(".mht") || it == taken } }
                    assertTheirsKeptAndNothingLost(files(fs.snapshot()), files(before), files(good), taken, fs.theirs,
                        leftoverAllowed = ::ourTemp)
                },
            )
            assertTrue(runs > 0, "another app took a name in some run")
        } finally {
            fake.close()
        }
    }

    /**
     * The process is killed at each step of a save, and before the next start another app makes a file under each name
     * the write records still name (the usual name, the copy being made): small, exactly as large as ours, empty, or
     * holding the first bytes of ours.
     * The next start leaves their file as it is and loses nothing of ours. Before, a recorded copy was judged by its
     * size alone: a file of another size was removed as our cut copy, one of our size was taken for our whole copy and
     * our only whole file was removed.
     */
    @Test
    fun aFileAnotherAppMakesWhileTheProcessIsDeadIsLeftAlone() = runBlocking {
        // Every form of save that keeps a write record (SaveFormsArchitecture: a new form fails the build until it is
        // here), with the names it was asked to write: the names another app makes come from those as well as from the
        // records (the records alone named nothing for a file written in place, and that form went untested).
        val actions: List<Triple<String, List<String>, suspend (FileSystem, SaveLocation) -> Unit>> = listOf(
            Triple("a replace", listOf("d/kept.zip")) { fs, location ->
                val _ = fs.writeByteStreamReplacing(location, "d/kept.zip") { it.write(new) }.getOrThrow()
            },
            Triple("a new file", listOf("d/name.bin")) { fs, location ->
                val _ = fs.writeNewFile(location, "d", "name", "bin", listOf("name.bin")) { it.write(new) }
            },
            Triple("a new file in place", listOf("d/new.jpg")) { fs, location ->
                fs.writeNewInPlace(location, "d/new.jpg") { it.write(new) }.getOrThrow()
            },
        )
        val problems = ArrayList<String>()
        var interfered = 0
        val interferedPerForm = actions.associate { it.first to 0 }.toMutableMap()
        for (location in locations) for (renames in listOf(true, false)) for ((what, requested, action) in actions) {
            fun on(fs: FaultyFileSystem): FileSystem = if (renames) fs else noRename(fs)
            // Whether the process died right after the copy made its file and before the record said who it is.
            var diedBeforeTheCopyWasSaid = false
            suspend fun killedAt(n: Int): FaultyFileSystem {
                val fs = FaultyFileSystem()
                fs.writeBytes(location, "d/kept.zip", old).getOrThrow()
                fs.resetCounting()
                fs.dieAt = n
                runUntilDeath { action(on(fs), location) }
                // The made file's write is its own step: the record is written inside it, before the first byte.
                val last = fs.log.takeLast(2)
                diedBeforeTheCopyWasSaid = last.size == 2 && "write-journal" in last[1] &&
                    (" createNewFile " in " ${last[0]} " || (" writeByteStream " in " ${last[0]} " && ".partial-" !in last[0]))
                fs.restart()
                return fs
            }
            val reference = FaultyFileSystem()
            reference.writeBytes(location, "d/kept.zip", old).getOrThrow()
            val before = reference.snapshot()
            reference.resetCounting()
            action(on(reference), location)
            val total = reference.steps
            val good = reference.snapshot()
            for (n in 1..total) {
                val entries = killedAt(n).writeJournalEntries().map { it.entry }
                val named = (requested + entries
                    .flatMap { listOfNotNull(it.copy, it.target.ifEmpty { null }, it.own) }).distinct()
                // Files this save made and said who they are, but not yet whole: another app may remove ours and make
                // its own under the name while the process is dead (only making free names never tried the check of
                // who made a file, and the recovery could remove theirs without it).
                val ours = entries.mapNotNull { entry ->
                    when {
                        entry.copy != null && !entry.copyDone && entry.copyIdentity != null -> entry.copy
                        entry.inPlace && entry.ownIdentity != null -> entry.own
                        else -> null
                    }
                }.toSet()
                // Small, as large as ours, empty, and holding the start of ours: bytes never tell who made a file (an
                // empty one and one with our first bytes were taken for our cut copy and removed).
                val contents = listOf(ByteArray(7) { 9 }, ByteArray(new.size) { 9 }, ByteArray(0), new.copyOf(3))
                for (name in named) for (theirs in contents) {
                    val size = theirs.size
                    val fs = killedAt(n)
                    // A free name another app may make (a replace without a rename frees the usual name for a moment);
                    // a file of ours not yet whole it may replace; and the file under a name the save was asked to
                    // write, which it may edit (only free names were tried, and a start removed their edit of the
                    // usual name as the earlier file). Any other file there is left as it is.
                    val existed = fs.exists(location, name)
                    if (existed && name !in ours && name !in requested) continue
                    val taken = fs.anotherAppMakes(location, name, theirs)
                    interfered++
                    interferedPerForm[what] = interferedPerForm.getValue(what) + 1
                    on(fs).finishInterruptedWrites()
                    // The one leftover this allows (see SaveFaultSweepTest.aReplacedFileReadsAsOldOrWholeNewAfterAnyCut):
                    // the empty file a copy made just before the process died, before the record said who it is. It
                    // cannot be told from another app's empty file, so it stays; the whole file is kept beside it.
                    val after = fs.snapshot()
                    val emptyUnsaidCopy = { path: String -> diedBeforeTheCopyWasSaid && after[path]?.isEmpty() == true }
                    try {
                        // Their edit of a file that was there replaced its earlier content: that one is theirs to change.
                        val ourBefore = if (existed) before - taken else before
                        assertTheirsKeptAndNothingLost(after, ourBefore, good, taken, theirs, savedRequired = false,
                            leftoverAllowed = { ourTemp(it) || emptyUnsaidCopy(it) })
                    } catch (failure: AssertionError) {
                        problems += "$what in $location (renames $renames), killed at step $n, their $size bytes at $name: ${failure.message}"
                    }
                }
            }
        }
        assertTrue(interfered > 0, "another app made a file under a recorded name in some run")
        // None counts as passing only when every form had another app at work: a form never interfered with is untested.
        assertTrue(interferedPerForm.values.all { it > 0 }, "another app made a file in every form of save: $interferedPerForm")
        assertEquals(emptyList<String>(), problems)
    }

    /**
     * The recovery (at the start, or before another save of the same file) runs while a save of this process is still
     * writing its hidden file: it leaves that write alone, and the save ends whole. Before, the recovery took the record
     * of the write under way for one a killed process left and removed the hidden file being written.
     */
    @Test
    fun theRecoveryLeavesAWriteStillUnderWay() = runBlocking {
        for (location in locations) for (renames in listOf(true, false)) kotlinx.coroutines.coroutineScope {
            val disk = FaultyFileSystem()
            val fs: FileSystem = if (renames) disk else noRename(disk)
            fs.writeBytes(location, "d/kept.zip", old).getOrThrow()
            val halfWritten = kotlinx.coroutines.CompletableDeferred<Unit>()
            val goOn = kotlinx.coroutines.CompletableDeferred<Unit>()
            val save = async {
                fs.writeByteStreamReplacing(location, "d/kept.zip") { sink ->
                    sink.write(new, 0, new.size / 2)
                    halfWritten.complete(Unit)
                    goOn.await()
                    sink.write(new, new.size / 2, new.size - new.size / 2)
                }
            }
            halfWritten.await()
            fs.finishInterruptedWrites()
            assertEquals(EarlierWrites.Settled, fs.finishEarlierWritesOf(location, "d/kept.zip"), "$location (renames $renames)")
            goOn.complete(Unit)
            val saved = save.await()
            assertTrue(saved.isSuccess, "$location (renames $renames): ${saved.exceptionOrNull()}")
            assertEquals(new.toList(), fs.readBytes(location, "d/kept.zip").getOrThrow().toList(), "$location (renames $renames)")
        }
    }

    /**
     * A recovery that listed the entries while a save was writing, and acts after the save ended and removed its entry:
     * the saved file stays, in every save form. Recovery used to act on the entry as listed ("being written") and
     * removed the finished file.
     */
    @Test
    fun aSaveThatEndsWhileTheRecoveryGoesThroughItsListKeepsItsFile() = runBlocking {
        val saves: List<Pair<String, suspend (FileSystem, SaveLocation, suspend () -> Unit) -> Unit>> = listOf(
            "a new file in place" to { fs, location, pause ->
                fs.writeNewInPlace(location, "d/new.jpg") { sink -> sink.write(new, 0, 1); pause(); sink.write(new, 1, new.size - 1) }.getOrThrow()
            },
            "a replace" to { fs, location, pause ->
                val _ = fs.writeByteStreamReplacing(location, "d/kept.zip") { sink -> sink.write(new, 0, 1); pause(); sink.write(new, 1, new.size - 1) }.getOrThrow()
            },
        )
        var raced = 0
        for (location in locations) for ((what, save) in saves) kotlinx.coroutines.coroutineScope {
            val disk = FaultyFileSystem()
            disk.writeBytes(location, "d/kept.zip", old).getOrThrow()
            val saving = kotlinx.coroutines.CompletableDeferred<Unit>()
            val saveGoesOn = kotlinx.coroutines.CompletableDeferred<Unit>()
            val listed = kotlinx.coroutines.CompletableDeferred<Unit>()
            val recoveryGoesOn = kotlinx.coroutines.CompletableDeferred<Unit>()
            // The recovery's view: its listing of the records waits, once made, until the save has ended (a recovery
            // that skips a live record before reading it never reads one here, so the listing is where it waits).
            val recovering = object : FileSystem by disk {
                override suspend fun listFiles(directory: String): List<String> {
                    if (directory == WRITE_JOURNAL_DIRECTORY && !listed.isCompleted) {
                        val names = disk.listFiles(directory)
                        listed.complete(Unit)
                        recoveryGoesOn.await()
                        return names
                    }
                    return disk.listFiles(directory)
                }
            }
            val saved = async { save(disk, location) { saving.complete(Unit); saveGoesOn.await() } }
            saving.await()
            if (disk.writeJournalEntries().isEmpty()) {
                // This form keeps no entry here (a replace where the storage renames): nothing for a recovery to list.
                saveGoesOn.complete(Unit)
                saved.await()
                return@coroutineScope
            }
            raced++
            val recovery = async { recovering.finishInterruptedWrites() }
            listed.await()
            saveGoesOn.complete(Unit)
            saved.await()
            recoveryGoesOn.complete(Unit)
            recovery.await()
            val path = if (what == "a replace") "d/kept.zip" else "d/new.jpg"
            assertEquals(new.toList(), disk.readBytes(location, path).getOrNull()?.toList(), "$what in $location after the recovery")
        }
        assertTrue(raced >= 3, "the recovery went through its list while a save ended ($raced times)")
    }

    private val tree = SaveLocation.TreeUri("content://tree/x")

    /** One run of a replace of `d/kept.zip` holding [old], disturbed by [faults]; the files after the next start. */
    private suspend fun replaceDisturbed(faults: FaultyFileSystem.() -> Unit): Pair<FaultyFileSystem, Result<String>?> {
        val fs = FaultyFileSystem()
        fs.writeBytes(tree, "d/kept.zip", old).getOrThrow()
        fs.resetCounting()
        fs.faults()
        var result: Result<String>? = null
        runUntilDeath { result = fs.writeByteStreamReplacing(tree, "d/kept.zip") { it.write(new) } }
        return fs to result
    }

    /**
     * Another app writes the file being replaced, at every step of the replace, in every shape an edit can take; alone,
     * and then with a failure or a kill at every later step. Its content stays, under the usual name or beside, unless
     * it was there before the replace first looked (it is then what the person asked to replace), or it came in the one
     * step between the last look and the removal, which a chosen folder cannot close. A save told as done has its new
     * file somewhere, unless the edit came once that file had the name. A replace that took minutes
     * removed whatever was under the name at its end.
     */
    @Test
    fun anEditOfTheFileBeingReplacedIsKeptAtEveryStepButTheRemovalItself() = kotlinx.coroutines.test.runTest {
        val path = FaultyFileSystem().anotherAppMakes(tree, "d/kept.zip", old)
        val reference = replaceDisturbed { }.first
        val steps = reference.log.toList()
        val firstRead = steps.indexOfFirst { "readBytes" in it && it.endsWith(path) } + 1
        assertTrue(firstRead > 0, "the replace never read the file it replaces: $steps")
        // From here on the new file has its name, and an edit of it is another app's edit of the saved file.
        val named = steps.indexOfLast { it.endsWith("-> d/kept.zip") } + 1
        assertTrue(named > firstRead, "the new file never took the name: $steps")
        val edits = listOf(ByteArray(7) { 9 }, ByteArray(old.size) { 9 }, ByteArray(new.size) { 9 }, new.copyOf(3), old.copyOf(3))
        val open = sortedSetOf<Int>()
        var kept = 0
        var withASecond = 0
        for (n in 1..steps.size) for (edit in edits) {
            val seconds = listOf<Pair<String, Int>?>(null) + (n..steps.size + 2).flatMap { m -> listOf("fails" to m, "dies" to m) }
            for (second in seconds) {
                val (fs, result) = replaceDisturbed {
                    editAt = n
                    editPath = path
                    editTo = edit
                    if (second?.first == "fails") failAt = second.second
                    if (second?.first == "dies") dieAt = second.second
                }
                // The kill or the failure came first.
                if (!fs.edited) continue
                if (fs.dead) fs.restart() else fs.resetCounting()
                fs.finishInterruptedWrites()
                val after = fs.snapshot()
                val where = "written by another app before step $n (${steps[n - 1]}), ${edit.size} bytes, then $second"
                val there = after.values.any { it == edit.toList() }
                if (result?.isSuccess == true && n <= named) assertTrue(after.values.any { it == new.toList() }, "$where: told as saved: ${after.keys}")
                if (there) { kept++; if (second != null) withASecond++; continue }
                if (n <= firstRead) continue
                open += n
            }
        }
        assertEquals(listOf("deleteRecursively $path"), open.map { steps[it - 1].substringAfter(' ') }, "the steps at which an edit is lost")
        assertTrue(kept > edits.size * 5 && withASecond > 0, "$kept kept, $withASecond with a second fault")
    }
}
