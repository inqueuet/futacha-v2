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

    /**
     * [FailAgain] is the second failure of a run, in the clean-up the first one started; [FailAfter] is a call that did
     * its work and answers a failure.
     */
    private enum class Fault { Fail, Take, CancelBefore, CancelWhile, Die, FailAgain, FailAfter }

    private class Form(val what: String, val replaces: Boolean, val save: suspend (FileSystem, SaveLocation) -> Unit)

    private val forms = listOf(
        Form("a replace", replaces = true) { fs, location -> val _ = fs.writeByteStreamReplacing(location, "d/kept.zip") { it.write(new) }.getOrThrow() },
        Form("a replace of a file not there yet", replaces = true) { fs, location ->
            val _ = fs.writeByteStreamReplacing(location, "d/first.zip") { it.write(new) }.getOrThrow()
        },
        Form("a new file under the first free name", replaces = false) { fs, location ->
            val _ = fs.writeNewFile(location, "d", "name", "bin", listOf("name.bin", "name-2.bin", "name-3.bin")) { it.write(new) }
        },
        Form("a new file in place", replaces = false) { fs, location -> fs.writeNewInPlace(location, "d/new.jpg") { it.write(new) }.getOrThrow() },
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

    private class Run(val fs: FaultyFileSystem, val reported: Boolean, val met: Set<Fault>)

    private fun FaultyFileSystem.set(fault: Fault, at: Int) {
        when (fault) {
            Fault.Fail -> failAt = at
            Fault.Take -> takeNameAt = at
            Fault.CancelBefore -> { cancelAt = at; cancelLosesAnswer = false }
            Fault.CancelWhile -> { cancelAt = at; cancelLosesAnswer = true }
            Fault.Die -> dieAt = at
            Fault.FailAgain -> failAlsoAt = at
            Fault.FailAfter -> failAfterAt = at
        }
    }

    private suspend fun run(form: Form, location: SaveLocation, renames: Boolean, faults: Map<Fault, Int>): Run {
        val fs = FaultyFileSystem()
        fs.writeBytes(location, "d/kept.zip", old).getOrThrow()
        fs.resetCounting()
        faults.forEach { (fault, at) -> fs.set(fault, at) }
        // Each way a write can be cut and a tree half removed, in turn over the pairs of steps.
        fs.cut = FaultyFileSystem.Cut.entries[faults.values.sum() % FaultyFileSystem.Cut.entries.size]
        fs.cutDelete = FaultyFileSystem.CutDelete.entries[faults.values.sum() % FaultyFileSystem.CutDelete.entries.size]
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
            if (fs.failedAgain) add(Fault.FailAgain)
            if (FaultyFileSystem.Kind.FailedAfter in fs.faultsMade) add(Fault.FailAfter)
        }
        return Run(fs, reported, met)
    }

    @Test
    fun everyPairOfFaultsInEveryFormOfSaveLosesNothing() {
        val single = Fault.entries - setOf(Fault.FailAgain, Fault.FailAfter)
        sweepPairs(single.flatMap { a -> single.filter { it.ordinal > a.ordinal }.map { a to it } }
            .filter { it != Fault.CancelBefore to Fault.CancelWhile })
    }

    /**
     * A failure, then a failure of the clean-up it started (the storage is full or gone for a while, so both fail):
     * what the clean-up could not remove is still said by its record, and the next start removes it. A record ended
     * after a failed removal left the hidden file, or a cut one under its usual name, for good.
     */
    @Test
    fun aFailureThenAFailureOfItsCleanUpLeavesNothingWithoutARecord() = sweepPairs(listOf(Fault.Fail to Fault.FailAgain))

    /** A call that worked and answered a failure (a provider that timed out after it did the work), with every other fault. */
    @Test
    fun aCallThatWorkedAndAnsweredAFailureLosesNothingWithAnyOtherFault() =
        sweepPairs((Fault.entries - setOf(Fault.FailAgain, Fault.FailAfter)).map { it to Fault.FailAfter })

    /**
     * The empty files a run made whose identity no record holds: killed after the making and before it was said (a write
     * of the record that failed there, and a removal that then met the kill, too), or cancelled there with the removal
     * failing. Nothing proves an empty file under a usual name to be ours, so it is left.
     */
    private suspend fun emptyAndUnsaid(fs: FaultyFileSystem, location: SaveLocation, log: List<String>): Set<String> {
        val said = fs.writeJournalEntries().flatMap { listOfNotNull(it.entry.ownIdentity, it.entry.copyIdentity) }
        val made = log.map { it.substringAfter(' ') }.filter { it.startsWith("createNewFile ") }.map { it.substringAfter(' ') }
        return made.filter { fs.fileIdentity(location, it) !in said }.flatMapTo(HashSet()) { name ->
            fs.snapshot().filter { (path, bytes) -> path.endsWith("/$name") && bytes.isEmpty() }.keys
        }
    }

    /** The hidden files of ours that no record names: no next start removes them. */
    private suspend fun hiddenWithoutARecord(fs: FaultyFileSystem): List<String> {
        val recorded = fs.writeJournalEntries().map { it.entry.own }
        // One another app put under the hidden name before we made ours is not ours to name or remove.
        return fs.snapshot().filter { (path, bytes) -> ourTemp(path) && bytes != fs.theirs.toList() }.keys
            .map { "d/" + it.substringAfter("/d/") }.filter { it !in recorded }
    }

    private fun sweepPairs(pairs: List<Pair<Fault, Fault>>) = runBlocking {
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
                    val killed = fs.dead
                    fs.restart()
                    // Cancelled before the made file's first byte, no one was told who it is; its removal then failed.
                    val neverSaid = log.any { "removeMade " in it } &&
                        log.dropWhile { " createNewFile " !in it }.none { " writeBytes write-journal" in it }
                    val unsaidFiles = if (killed || neverSaid) emptyAndUnsaid(fs, location, log) else emptySet()
                    // A cancel with nothing failing and the process alive: the clean-up ran to its end (it is not cut
                    // short by the cancel), so no hidden file and no record wait for a next start.
                    val cancelledOnly = (Fault.CancelBefore in result.met || Fault.CancelWhile in result.met) &&
                        listOf(Fault.Fail, Fault.FailAfter, Fault.Die).none { it in result.met }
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
                    // A replace where the storage swaps keeps no record: its next save of the file removes what an
                    // earlier one left (sweepStalePartialFiles). Every other hidden file is named by a record, whatever
                    // failed, and gone once a start could finish.
                    if (!(form.replaces && fs.supportsAtomicReplace(location))) {
                        val unsaid = hiddenWithoutARecord(fs)
                        if (unsaid.isNotEmpty()) {
                            problems += "${form.what} in $location (renames $renames), $first at $a and $second at $b: " +
                                "hidden files without a record $unsaid; steps: $log"
                        }
                    }
                    on(fs, renames).finishInterruptedWrites()
                    val both = first in result.met && second in result.met
                    if (both) metPerForm.getValue(form.what).merge(first to second, 1, Int::plus)
                    val found = fs.snapshot()
                    val taken = fs.takenByAnotherOrNull(log)
                    val emptyUnsaid = { path: String -> path in unsaidFiles && found[path]?.isEmpty() == true }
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

    /** Each fault the fake can make is made, says it was, and leaves what the devices leave. */
    @Test
    fun everyFaultOfTheFakeIsMadeAndCounted() = runBlocking {
        val tree = SaveLocation.TreeUri("content://tree/x")
        suspend fun fresh() = FaultyFileSystem().also { fs ->
            fs.writeBytes(tree, "d/a.zip", new).getOrThrow()
            fs.writeBytes(tree, "d/b.zip", old).getOrThrow()
            fs.resetCounting()
        }
        fun FaultyFileSystem.names() = snapshot().keys.map { it.substringAfter("/d/") }.toSet()

        for ((cut, kept) in mapOf(FaultyFileSystem.Cut.OneByte to 1, FaultyFileSystem.Cut.Half to 250, FaultyFileSystem.Cut.AllButOne to 499)) {
            for (dies in listOf(false, true)) {
                val fs = fresh()
                if (dies) fs.dieAt = 1 else fs.failAt = 1
                fs.cut = cut
                runUntilDeath { assertTrue(fs.writeBytes(tree, "d/c.zip", new).isFailure) }
                assertEquals(kept, fs.snapshot().entries.single { it.key.endsWith("/d/c.zip") }.value.size, "$cut, dies $dies")
                assertEquals(dies, fs.dead)
            }
        }
        for ((cutDelete, left) in mapOf(FaultyFileSystem.CutDelete.TheFirst to "b.zip", FaultyFileSystem.CutDelete.TheLast to "a.zip")) {
            for (dies in listOf(false, true)) {
                val fs = fresh()
                if (dies) fs.dieAt = 1 else fs.failAt = 1
                fs.cutDelete = cutDelete
                runUntilDeath { assertTrue(fs.delete(tree, "d").isFailure) }
                assertEquals(setOf(left), fs.names(), "$cutDelete, dies $dies")
                assertEquals(dies, fs.dead)
            }
        }
        // A call that worked and answered a failure.
        fresh().let { fs ->
            fs.failAfterAt = 1
            assertTrue(fs.delete(tree, "d/a.zip").isFailure)
            assertEquals(setOf("b.zip"), fs.names())
            assertEquals(1, fs.faultsMade[FaultyFileSystem.Kind.FailedAfter])
        }
        fresh().let { fs ->
            fs.failAfterAt = 1
            assertTrue(fs.renameIfAbsent(tree, "d/a.zip", "d/c.zip").isFailure)
            assertEquals(setOf("b.zip", "c.zip"), fs.names())
        }
        // A rename the provider ends under another name, and says which.
        fresh().let { fs ->
            fs.otherNameAt = 1
            assertEquals(RenameOutcome.Renamed("d/c (1).zip"), fs.renameIfAbsent(tree, "d/a.zip", "d/c.zip").getOrThrow())
            assertEquals(setOf("b.zip", "c (1).zip"), fs.names())
            assertEquals(1, fs.faultsMade[FaultyFileSystem.Kind.OtherName])
        }
        // Two failures in one run.
        fresh().let { fs ->
            fs.failAt = 1
            fs.failAlsoAt = 2
            assertTrue(fs.delete(tree, "d/a.zip").isFailure)
            assertTrue(fs.delete(tree, "d/a.zip").isFailure)
            assertTrue(fs.failedOwnStep && fs.failedAgain)
            assertTrue(fs.delete(tree, "d/a.zip").isSuccess)
        }
        // The file a failed write made stays when its removal fails too.
        fresh().let { fs ->
            fs.failAt = 1
            fs.failAlsoAt = 2
            assertTrue(fs.writeIntoNewFile(tree, "d/c.zip") { it.write(new) }.isFailure)
            assertEquals(setOf("a.zip", "b.zip"), fs.names(), "nothing was made at the failing first step")
            fs.resetCounting(failAt = 2)
            fs.failAlsoAt = 3
            assertTrue(fs.writeIntoNewFile(tree, "d/c.zip") { it.write(new) }.isFailure)
            assertEquals(setOf("a.zip", "b.zip", "c.zip"), fs.names())
        }
    }

    /**
     * Eight deletes side by side, one of which does its work and answers a failure: that one, and only that one. The
     * fault was asked of the count the calls share, which another call had moved on by then: it hit another call, or none.
     */
    @Test
    fun aFaultHitsTheCallItWasPutOnAlsoWhenCallsRunSideBySide() = runBlocking {
        repeat(300) { round ->
            val fs = FaultyFileSystem()
            repeat(8) { fs.writeString("f/$it", "x").getOrThrow() }
            fs.resetCounting()
            fs.failAfterAt = 1 + round % 8
            val answers = kotlinx.coroutines.coroutineScope {
                (0 until 8).map { n -> async(kotlinx.coroutines.Dispatchers.IO) { "f/$n" to fs.delete("f/$n") } }.map { it.await() }
            }
            val told = answers.single { it.second.isFailure }.first
            assertTrue("${fs.failAfterAt} delete $told" in fs.log, "$told failed; the steps: ${fs.log}")
        }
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
