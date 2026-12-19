package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The recovery itself killed at each of its steps, then run again at the next start, loses nothing and leaves nothing
 * of its own: a recovery is safe however many times it runs, cut wherever it is cut.
 *
 * Checked after the last recovery: what was there is kept, the saved file is the old one or the whole new one, no cut
 * file is under a name, no record is left and no hidden file a record named (the save sweeps allow hidden files as
 * leftovers, since a plain folder's swap keeps no record of its own and the next save of the file removes it, so a
 * recovery that closed a record and left its hidden file passed them), and the new content is in one file at most (a
 * recovery that published a copy that was already whole made a second one beside it, which "a whole copy of a saved
 * file" let pass).
 */
class WriteRecoveryKillTest {
    private val old = ByteArray(300) { 1 }
    private val new = ByteArray(500) { 2 }

    /** [reads]: what reading [savedName] may give after any cut (null: no file there). */
    private class Form(val what: String, val save: suspend (FileSystem, SaveLocation) -> Unit, val savedName: String, val reads: Set<List<Byte>?>)

    private val forms = listOf(
        Form("a replace", { fs, location -> fs.writeByteStreamReplacing(location, "d/kept.json") { it.write(new) }.getOrThrow() }, "d/kept.json", setOf(old.toList(), new.toList())),
        Form("a new file", { fs, location ->
            val _ = fs.writeNewFile(location, "d", "name", "bin", listOf("name.bin", "name-2.bin", "name-3.bin")) { it.write(new) }
        }, "d/name-3.bin", setOf(null, new.toList())),
    )

    @Test fun aRecoveryKilledAtAnyStepAndRunAgainLosesNothingAndLeavesNothing() = runBlocking {
        val killedInRecovery = HashMap<String, Int>()
        for (form in forms) for (location in listOf(SaveLocation.Path("/data/saves"), SaveLocation.TreeUri("content://tree/x")))
            for (renames in listOf(true, false)) {
                fun on(fs: FaultyFileSystem): FileSystem = if (renames) fs else object : FileSystem by fs {
                    override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String) =
                        Result.success<RenameOutcome>(RenameOutcome.Unsupported)
                }
                fun setUp(): FaultyFileSystem = FaultyFileSystem().also { fs ->
                    runBlocking {
                        fs.writeBytes(location, "d/kept.json", old).getOrThrow()
                        fs.writeBytes(location, "d/name.bin", old).getOrThrow()
                        fs.writeBytes(location, "d/name-2.bin", old).getOrThrow()
                    }
                }
                val before = setUp().snapshot()
                // The weak spot every save sweep allows (CombinedFaultSweepTest): a copy killed after it made its empty
                // file and before the record said who that file is. The file cannot be told from one another app made,
                // so it stays, empty, under a name nothing had; nothing is lost. Met by the save or by the recovery.
                fun diedBeforeTheCopyWasSaid(fs: FaultyFileSystem): Boolean {
                    val lastTwo = fs.log.takeLast(2)
                    return fs.dead && lastTwo.size == 2 && "write-journal" in lastTwo[1] &&
                        (" createNewFile " in " ${lastTwo[0]} " || (" writeByteStream " in " ${lastTwo[0]} " && ".partial-" !in lastTwo[0]))
                }
                var saveDiedBeforeTheCopyWasSaid = false
                suspend fun killedSave(at: Int): FaultyFileSystem {
                    val fs = setUp()
                    fs.resetCounting()
                    fs.dieAt = at
                    runUntilDeath { form.save(on(fs), location) }
                    saveDiedBeforeTheCopyWasSaid = diedBeforeTheCopyWasSaid(fs)
                    fs.restart()
                    return fs
                }
                val saveSteps = setUp().let { fs ->
                    fs.resetCounting()
                    form.save(on(fs), location)
                    fs.steps
                }
                for (a in 1..saveSteps) {
                    val recoverySteps = killedSave(a).let { fs -> on(fs).finishInterruptedWrites(); fs.steps }
                    for (r in 1..recoverySteps + 1) {
                        val fs = killedSave(a)
                        // The hidden files the records name: each goes with its record, whoever ends it.
                        val named = fs.writeJournalEntries().map { it.entry.own }.filter { ".partial-" in it }
                        fs.resetCounting()
                        fs.dieAt = r
                        runUntilDeath { on(fs).finishInterruptedWrites() }
                        if (fs.dead) killedInRecovery.merge(form.what, 1, Int::plus)
                        val recoveryLog = fs.log.toList()
                        val unsaid = saveDiedBeforeTheCopyWasSaid || diedBeforeTheCopyWasSaid(fs)
                        fs.restart()
                        on(fs).finishInterruptedWrites()
                        val where = "${form.what} in $location (renames $renames), save killed at $a, recovery killed at $r ($recoveryLog)"
                        val found = fs.snapshot()
                        val saved = found.filterKeys { "write-journal" !in it }
                        // What was there is kept (the replaced file as the old or the whole new one).
                        for ((path, bytes) in before) {
                            if (path.endsWith(form.savedName)) continue
                            assertEquals(bytes, found[path], "$where: $path changed")
                        }
                        val read = on(fs).readBytesWithin(location, form.savedName, 1_000_000).getOrNull()?.toList()
                        // As SaveFaultSweepTest allows: killed after the copy made its empty file and before the record
                        // said who it is, the name holds that empty file and the whole new file is kept beside it.
                        val unsaidCopy = !renames && read == emptyList<Byte>() &&
                            saved.any { (path, bytes) -> bytes == new.toList() && path != form.savedName }
                        assertTrue(read in form.reads || unsaidCopy,
                            "$where: read ${read?.size} bytes; ${saved.mapValues { it.value.size }}")
                        val emptyUnsaid = { path: String -> unsaid && path !in before && saved[path]?.isEmpty() == true }
                        val cut = saved.filterValues { it != old.toList() && it != new.toList() }.keys
                            .filterNot { ".partial-" in it }
                            .filterNot { unsaidCopy && it.endsWith(form.savedName) }
                            .filterNot(emptyUnsaid)
                        assertTrue(cut.isEmpty(), "$where: a cut file $cut")
                        assertEquals(emptyList(), named.filter { own -> saved.keys.any { it.endsWith("/$own") } }, "$where: recorded hidden files left")
                        assertEquals(emptyList(), fs.writeJournalEntries().map { it.entry.own }, "$where: records left")
                        val holdingNew = saved.filterValues { it == new.toList() }.keys
                        assertTrue(holdingNew.size <= 1, "$where: the new content is in ${holdingNew.size} files: $holdingNew")
                    }
                }
            }
        // Zero is not a pass: every form's recovery was killed.
        assertEquals(forms.map { it.what }.toSet(), killedInRecovery.filterValues { it > 0 }.keys, "recoveries killed: $killedInRecovery")
    }
}
