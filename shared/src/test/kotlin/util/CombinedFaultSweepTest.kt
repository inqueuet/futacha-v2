package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Two faults in the same save, at every pair of steps: our own failure, another app taking a name, a cancel before a
 * call, a cancel while a call runs (the call works and its answer is lost), and the process killed. The other sweeps
 * ([SaveFaultSweepTest], [SaveInterferenceSweepTest]) put one fault in each run, so a clean-up that a first fault
 * starts was never itself disturbed by a second (a cancel in the clean-up after a failure, a name taken while the
 * failure is being put right, a kill in the clean-up after a cancel).
 *
 * After each run (and the next start when the process was killed, and the recovery a next start does) nothing of ours
 * is lost or cut, the other app's file is as it made it, and a save that said it saved keeps what it saved.
 *
 * Every form of save that keeps a write record is in [forms] (FileSystemArchitectureTest fails the build for a new form
 * missing here), and each form must have met every pair of faults in some run: a pair never met is untested, not passed.
 */
class CombinedFaultSweepTest {
    private val locations = listOf(SaveLocation.Path("/data/saves"), SaveLocation.TreeUri("content://tree/x"))
    private val old = ByteArray(300) { 1 }
    private val new = ByteArray(500) { 2 }

    private enum class Fault { Fail, Take, CancelBefore, CancelWhile, Die }

    private class Form(val what: String, val save: suspend (FileSystem, SaveLocation) -> Unit)

    private val forms = listOf(
        Form("a replace") { fs, location -> val _ = fs.writeByteStreamReplacing(location, "d/kept.zip") { it.write(new) }.getOrThrow() },
        Form("a replace of a file not there yet") { fs, location ->
            val _ = fs.writeByteStreamReplacing(location, "d/first.zip") { it.write(new) }.getOrThrow()
        },
        Form("a new file under the first free name") { fs, location ->
            val _ = fs.writeNewFile(location, "d", "name", "bin", listOf("name.bin", "name-2.bin", "name-3.bin")) { it.write(new) }
        },
        Form("a new file in place") { fs, location -> fs.writeNewInPlace(location, "d/new.jpg") { it.write(new) }.getOrThrow() },
        // Not here: writeNewByteStream keeps no record and is only a step of the forms above (this sweep found a kill
        // in it leaves a cut file under the final name; FileSystemArchitectureTest.aMadeFileIsWrittenOnlyUnderAWriteRecord).
    )

    /** A storage whose provider cannot rename: the replacing write copies into the usual name instead. */
    private fun noRename(disk: FaultyFileSystem) = object : FileSystem by disk {
        override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String) =
            Result.success<RenameOutcome>(RenameOutcome.Unsupported)
    }

    /** Partial files of a killed write are ours by name; their bytes are still checked to be whole. */
    private fun ourTemp(path: String) = path.contains(".partial-")

    private class Run(val fs: FaultyFileSystem, val reported: Boolean, val met: Set<Fault>, val diedBeforeTheCopyWasSaid: Boolean)

    private fun FaultyFileSystem.set(fault: Fault, at: Int) {
        when (fault) {
            Fault.Fail -> failAt = at
            Fault.Take -> takeNameAt = at
            Fault.CancelBefore -> { cancelAt = at; cancelLosesAnswer = false }
            Fault.CancelWhile -> { cancelAt = at; cancelLosesAnswer = true }
            Fault.Die -> dieAt = at
        }
    }

    private suspend fun run(form: Form, location: SaveLocation, renames: Boolean, faults: Map<Fault, Int>): Run {
        val fs = FaultyFileSystem()
        fs.writeBytes(location, "d/kept.zip", old).getOrThrow()
        fs.resetCounting()
        faults.forEach { (fault, at) -> fs.set(fault, at) }
        val on: FileSystem = if (renames) fs else noRename(fs)
        // What the save itself said: a cancelled job's await throws even when its body ended well, so it is kept here.
        var reported = false
        kotlinx.coroutines.coroutineScope {
            val save = async(start = CoroutineStart.LAZY) {
                try {
                    form.save(on, location)
                    reported = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) {
                    // A failure, or the death; the files are what is checked.
                }
            }
            fs.cancelJob = save
            try {
                save.await()
            } catch (_: CancellationException) {
                // The save was cancelled; whether it said it saved is in [reported].
            }
        }
        val met = buildSet {
            if (fs.failedOwnStep) add(Fault.Fail)
            if (fs.takenByAnother != null) add(Fault.Take)
            if (fs.cancelled) add(if (fs.cancelLosesAnswer) Fault.CancelWhile else Fault.CancelBefore)
            if (fs.dead) add(Fault.Die)
        }
        // The made file's write is its own step: the record is written inside it, before the first byte.
        val calls = fs.log.filter { " another app " !in it && " the save was cancelled " !in it }.takeLast(2)
        val diedBeforeTheCopyWasSaid = fs.dead && calls.size == 2 && "write-journal" in calls[1] &&
            (" createNewFile " in " ${calls[0]} " || (" writeByteStream " in " ${calls[0]} " && ".partial-" !in calls[0]))
        return Run(fs, reported, met, diedBeforeTheCopyWasSaid)
    }

    @Test
    fun everyPairOfFaultsInEveryFormOfSaveLosesNothing() = runBlocking {
        val pairs = Fault.entries.flatMap { a -> Fault.entries.filter { it.ordinal > a.ordinal }.map { a to it } }
            .filter { it != Fault.CancelBefore to Fault.CancelWhile }
        val metPerForm = forms.associate { it.what to HashMap<Pair<Fault, Fault>, Int>() }
        val problems = ArrayList<String>()
        for (form in forms) for (location in locations) for (renames in listOf(true, false)) {
            val reference = run(form, location, renames, emptyMap())
            val before = FaultyFileSystem().also { it.writeBytes(location, "d/kept.zip", old).getOrThrow() }.snapshot()
            val good = reference.fs.snapshot()
            val total = reference.fs.steps
            for ((first, second) in pairs) for (a in 1..total) {
                // The steps the save takes with the first fault alone: the second may fall in the clean-up it starts.
                val alone = run(form, location, renames, mapOf(first to a)).fs.steps
                for (b in 1..alone + 1) {
                    val result = run(form, location, renames, mapOf(first to a, second to b))
                    val fs = result.fs
                    val log = fs.log.toList()
                    // The next start, or this run going on: either way the faults are off (a kill the save never
                    // reached too). The files stay as the run left them.
                    fs.restart()
                    // A cancel with nothing failing and the process alive: the clean-up ran to its end (it is not cut
                    // short by the cancel), so no hidden file and no record wait for a next start.
                    val cancelledOnly = (Fault.CancelBefore in result.met || Fault.CancelWhile in result.met) &&
                        Fault.Fail !in result.met && Fault.Die !in result.met
                    if (cancelledOnly) {
                        val leftovers = fs.snapshot().keys.filter { ourTemp(it) } + fs.writeJournalEntries().map { "record of ${it.entry.target}" }
                        if (leftovers.isNotEmpty()) {
                            problems += "${form.what} in $location (renames $renames), $first at $a and $second at $b: " +
                                "the cancel left $leftovers; steps: $log"
                        }
                        // Told it was cancelled, the caller keeps its old setting: the files are as before. A save past
                        // its commit runs to the end and says it saved.
                        if (!result.reported && Fault.Take !in result.met && fs.snapshot() != before) {
                            problems += "${form.what} in $location (renames $renames), $first at $a and $second at $b: " +
                                "reported cancelled but changed the files; steps: $log"
                        }
                    }
                    on(fs, renames).finishInterruptedWrites()
                    val both = first in result.met && second in result.met
                    if (both) metPerForm.getValue(form.what).merge(first to second, 1, Int::plus)
                    val found = fs.snapshot()
                    val taken = fs.takenByAnotherOrNull(log)
                    val emptyUnsaid = { path: String -> result.diedBeforeTheCopyWasSaid && found[path]?.isEmpty() == true }
                    // The one weak spot the other sweeps allow (SaveFaultSweepTest.aReplacedFileReadsAsOldOrWholeNewAfterAnyCut):
                    // killed after the copy made its empty file and before the record said who it is, the usual name
                    // holds that empty file, and what the save wrote is whole beside it (read through readBytesOfReplaced).
                    // The same step of a new file made in place leaves the empty file under a name nothing had (the
                    // save was killed before writing; nothing is lost): left out, as the other sweeps allow it.
                    val after = found.filterKeys { !(emptyUnsaid(it) && it !in before) }.mapValues { (path, bytes) ->
                        val written = good[path]
                        if (emptyUnsaid(path) && written != null && found.any { (other, it) -> other != path && it == written }) written else bytes
                    }
                    try {
                        if (taken != null) {
                            assertTheirsKeptAndNothingLost(after, before, good, taken, fs.theirs, savedRequired = false,
                                leftoverAllowed = { ourTemp(it) || emptyUnsaid(it) })
                        } else {
                            assertNothingLost(after, before, good, "$first at $a, $second at $b",
                                leftoverAllowed = { ourTemp(it) || emptyUnsaid(it) })
                        }
                        if (result.reported) assertWhatWasSavedStays(after, before, good, "$first at $a, $second at $b")
                    } catch (failure: AssertionError) {
                        problems += "${form.what} in $location (renames $renames), $first at $a and $second at $b: " +
                            "${failure.message}; steps: $log"
                    }
                }
            }
        }
        // Grouped by form, storage and the kind of problem (random parts of names left out), then a few in full.
        val kinds = problems.groupingBy { problem ->
            problem.substringBefore(", Fail").substringBefore(", Take").substringBefore(", Cancel").substringBefore(", Die") + ": " +
                problem.substringAfter(": ").substringBefore("; steps").replace(Regex("""partial-t\d+-[0-9a-f]+|/tree/\d+"""), "…")
                    .replace(Regex("""\d+ bytes"""), "N bytes")
        }.eachCount()
        assertEquals(emptyList<String>(), problems.take(5), "${problems.size} runs lost something; by kind: " +
            kinds.entries.joinToString("\n", prefix = "\n") { "${it.value} × ${it.key}" })
        // Zero is not a pass: each form met each pair of faults together in some run.
        val unmet = metPerForm.flatMap { (what, met) -> pairs.filter { (met[it] ?: 0) == 0 }.map { "$what: ${it.first}+${it.second}" } }
        assertTrue(unmet.isEmpty(), "pairs of faults no run of the form met: $unmet")
    }

    /**
     * The fake kills the process at a write also when the write's block makes another call before its first byte (a
     * copy says who its file is first). It used to judge the death by the step counted when the bytes came, so the
     * death became a plain failure and no sweep killed the process in the middle of a copy.
     */
    @Test
    fun aKillAtAWriteIsAKillAlsoWhenItsBlockCallsFirst() = runBlocking {
        val fs = FaultyFileSystem()
        fs.resetCounting()
        fs.dieAt = 1
        runUntilDeath {
            val _ = fs.writeByteStream("/data/a.bin") { sink ->
                val _ = fs.exists("/data/other")
                sink.write(new)
            }
        }
        assertTrue(fs.dead, "the process died at the write; steps: ${fs.log}")
    }

    /**
     * The fake's failing lookup fails, as FileSystem.exists does: it answered "not there", which only a lying provider
     * does ([FaultyFileSystem.blindLookups]), and a reader that took the answer read the earlier content.
     */
    @Test
    fun aLookupThatFailsThrowsAndIsNeverAnAnswer() = runBlocking {
        val fs = FaultyFileSystem()
        fs.writeBytes("/data/a.bin", new).getOrThrow()
        fs.resetCounting(failAt = 1)
        assertTrue(runCatching { fs.exists("/data/a.bin") }.isFailure, "the failing lookup answered; steps: ${fs.log}")
        fs.resetCounting()
        assertTrue(fs.exists("/data/a.bin"))
    }

    private fun on(fs: FaultyFileSystem, renames: Boolean): FileSystem = if (renames) fs else noRename(fs)

    /** The path another app took in the run, read from its log (the restart clears [FaultyFileSystem.takenByAnother]). */
    private fun FaultyFileSystem.takenByAnotherOrNull(log: List<String>): String? =
        log.firstNotNullOfOrNull { Regex("""^\d+ another app (?:made|replaced) (\S+)""").find(it)?.groupValues?.get(1) }
}
