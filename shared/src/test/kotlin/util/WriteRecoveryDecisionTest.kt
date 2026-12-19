package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The recovery of a record ([readRecordOf] → [decideRecovery]) does what the one-`when` recovery before it did, for
 * every combination of the record's fields and of what the files are at the start: the same files removed, in the same
 * order, the same publishing. The earlier recovery is written out here from WriteJournal.kt before the change, as the
 * list of what it did, with one change made on purpose since: a copy said to be whole has its hidden file removed only
 * while the file under the copy's name holds the same bytes (another app may have written over the copy while the
 * process was dead, and the removal lost the only whole file); otherwise it is finished as if no copy was made.
 */
class WriteRecoveryDecisionTest {
    /** What the files are at the start: our file there, who the file under its name is, the copy against ours. */
    private data class Files(val ownThere: Boolean, val ownIdentity: String?, val copy: CopyAgainstOwn)

    private fun earlier(entry: WriteJournalEntry, files: Files): List<String> {
        fun fallThrough(): List<String> = when {
            entry.target.isEmpty() -> listOf("remove if there ${entry.own}", "close")
            files.ownThere -> listOf("publish ${entry.target}")
            else -> listOf("close")
        }
        return when {
            entry.state == WriteState.Done -> listOf("close")
            entry.state == WriteState.Writing && entry.inPlace -> {
                val made = entry.ownIdentity
                if (made != null && files.ownIdentity == made) listOf("remove made ${entry.own}", "close") else listOf("close")
            }
            entry.state == WriteState.Writing -> listOf("remove if there ${entry.own}", "close")
            entry.copy != null && entry.copyDone ->
                if (files.ownThere && files.copy != CopyAgainstOwn.Same) fallThrough() else listOf("remove if there ${entry.own}", "close")
            entry.copy != null && files.ownThere -> when (files.copy) {
                CopyAgainstOwn.Same -> listOf("remove if there ${entry.own}", "close")
                CopyAgainstOwn.Cut -> listOf("remove made ${entry.copy}") + fallThrough()
                CopyAgainstOwn.Other -> fallThrough()
            }
            else -> fallThrough()
        }
    }

    /** What the recovery looks at, as WriteJournal.seeAtStart does: the copy only while our file is there. */
    private fun seen(record: ReadRecord, files: Files): SeenAtStart = when (record) {
        is ReadRecord.CutInPlace -> SeenAtStart(false, record.made != null && files.ownIdentity == record.made, CopyAgainstOwn.Other)
        is ReadRecord.CopyUnsaid, is ReadRecord.CopiedWhole ->
            SeenAtStart(files.ownThere, false, if (files.ownThere) files.copy else CopyAgainstOwn.Other)
        is ReadRecord.ReplaceWhole -> SeenAtStart(files.ownThere, false, CopyAgainstOwn.Other)
        else -> SeenAtStart(false, false, CopyAgainstOwn.Other)
    }

    private fun steps(recovery: Recovery): List<String> = when (recovery) {
        Recovery.CloseRecord -> listOf("close")
        is Recovery.RemoveThenClose -> listOf("remove if there ${recovery.path}", "close")
        is Recovery.RemoveMadeThenClose -> listOf("remove made ${recovery.path}", "close")
        is Recovery.RemoveCutCopyThen -> listOf("remove made ${recovery.copy}") + steps(recovery.next)
        is Recovery.Publish -> listOf("publish ${recovery.target}")
    }

    private fun now(entry: WriteJournalEntry, files: Files): List<String> {
        val record = readRecordOf(entry)
        return steps(decideRecovery(record, seen(record, files)))
    }

    private val location = SaveLocation.Path("/saves")

    private fun entries(): List<WriteJournalEntry> {
        val all = ArrayList<WriteJournalEntry>()
        for (state in WriteState.entries) for (inPlace in listOf(false, true)) for (ownIdentity in listOf(null, "made")) for (copy in listOf(null, "copy.zip"))
            for (copyDone in listOf(false, true)) for (copyIdentity in listOf(null, "copied")) for (target in listOf("", "kept.zip")) {
                all += WriteJournalEntry(
                    location = location, target = target, own = if (inPlace) "kept.zip" else ".kept.zip.partial-t1-ab", state = state,
                    bytes = 5, copy = copy, copyDone = copyDone, copyIdentity = copyIdentity, inPlace = inPlace, ownIdentity = ownIdentity,
                )
            }
        return all
    }

    private val files = listOf(true, false).flatMap { there ->
        listOf(null, "made", "another").flatMap { identity -> CopyAgainstOwn.entries.map { Files(there, identity, it) } }
    }

    @Test fun everyRecordAndEveryStateOfTheFilesIsFinishedAsBefore() {
        var compared = 0
        val kinds = HashSet<String>()
        for (entry in entries()) for (state in files) {
            assertEquals(earlier(entry, state), now(entry, state), "$entry with $state")
            compared++
            kinds += readRecordOf(entry)::class.simpleName.orEmpty()
        }
        assertEquals(entries().size * files.size, compared)
        // Zero is not a pass: every kind of record was met.
        assertEquals(setOf("Ended", "CutInPlace", "CutHidden", "CopiedWhole", "CopyUnsaid", "NewUnnamed", "ReplaceWhole"), kinds)
    }

    /** A recovery that leaves everything (holds every record) would pass a check of removals only: count the finishes. */
    @Test fun recordsAreFinishedNotOnlyHeld() {
        val finishing = entries().flatMap { entry -> files.map { now(entry, it) } }
        assertTrue(finishing.count { steps -> steps.any { it.startsWith("publish") } } > 0)
        assertTrue(finishing.count { steps -> steps.any { it.startsWith("remove") } } > 0)
    }

    /**
     * Records written by earlier versions lack the later fields (who the files are, whether the copy was said to be whole,
     * in place, the earlier file removed). They read with the later fields at their defaults and finish as before.
     */
    @Test fun recordsOfEarlierFormsReadAndFinishAsBefore() {
        val json = Json { ignoreUnknownKeys = true }
        val later = listOf("copyIdentity", "ownIdentity", "inPlace", "earlierRemoved", "copyDone")
        var read = 0
        for (entry in entries()) for (dropped in later.indices) {
            val full = json.encodeToJsonElement(WriteJournalEntry.serializer(), entry).jsonObject
            val older = JsonObject(full.filterKeys { it !in later.drop(dropped) })
            val back = json.decodeFromJsonElement(WriteJournalEntry.serializer(), older)
            for (state in files) assertEquals(earlier(back, state), now(back, state), "$older with $state")
            read++
        }
        assertTrue(read > 0)
    }
}
