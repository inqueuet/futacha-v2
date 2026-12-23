@file:MustUseReturnValues

package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.util.cleanUpAfter
import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.random.Random

/**
 * What a killed process was writing, kept in the app's own folder so the next start can finish or remove it.
 *
 * A file is written under a hidden name of its own (`.<name>.partial-t<time>-<random>`), which no reader takes for a
 * saved file; one rename then gives it its name. Before the first byte an entry says the hidden file is being written;
 * once it is whole, the entry says so (with its size). A catch or finally cannot clean up after a killed process, so the
 * entries do it: [finishInterruptedWrites] removes a hidden file that was being written, and finishes a replace whose
 * new file was whole (the earlier file may already be gone, so the new one must take the name). Readers of a replaced
 * file in a location ([readBytesWithin]) read the whole new file while its entry is there. Each entry is one small file of the
 * app's own folder, written by swapping in, so it is never cut itself.
 *
 * SaveFaultSweepTest kills the process at every step of every save path (see FaultyFileSystem.dieAt) and checks what
 * the next start finds.
 */
@Serializable
internal data class WriteJournalEntry(
    val location: SaveLocation,
    /** The usual name a replace puts the file under; "" for a new file. */
    val target: String,
    /** The hidden file being written. */
    val own: String,
    val state: WriteState,
    /** The size of the whole [own] file, once it is whole. */
    val bytes: Long = -1L,
    /** The file a copy of [own] is being written into, where the storage cannot rename. */
    val copy: String? = null,
    /**
     * Said just before the earlier file under [target] is removed: from then on a file under the name is never ours to
     * remove (another app may have made it), and the new file takes the name only while it is free.
     */
    val earlierRemoved: Boolean = false,
    /**
     * Said once the [copy] holds the whole file, before the hidden file goes. Only then is a file under [copy] ours: until
     * it is said, a file there may be another app's (made while this process was dead), whatever its size, and is never
     * removed or taken for our copy.
     */
    val copyDone: Boolean = false,
    /**
     * Who the file the copy made is ([FileWriteSink.identity]), said before its first byte. A file under [copy] is ours
     * only when it is still that file: its bytes say nothing of who made it (another app's empty file, or one holding
     * the start of ours, was taken for our cut copy and removed).
     */
    val copyIdentity: String? = null,
    /**
     * [own] is the file under its usual name, written in place ([writeNewInPlace]); every other [own] is a hidden name
     * of our own making, which no other app makes.
     */
    val inPlace: Boolean = false,
    /**
     * Who the file written in place is, said before its first byte: the next start removes a file under [own] only
     * when it is that very file (another app may have made the name while this process was dead).
     */
    val ownIdentity: String? = null,
)

@Serializable
internal enum class WriteState {
    Writing, Whole, Copying,
    /** The write ended and its file is where it belongs: only the record is left, and the next start removes only it. */
    Done,
}

/** One entry, as kept. */
internal class WriteJournal(val path: String, var entry: WriteJournalEntry)

internal const val WRITE_JOURNAL_DIRECTORY = "write-journal"
private const val WRITE_JOURNAL_ENTRY_MAX_BYTES = 2L * 1024 * 1024
private val writeJournalJson = Json { ignoreUnknownKeys = true }

/**
 * The entries of writes still under way in this process. [finishInterruptedWrites] leaves them: only a write a killed
 * process left (or one this process gave up on) is finished or removed, never one still writing its hidden file.
 */
private val liveWrites: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

/**
 * Runs [block] with a new entry saying that [entry] is under way (the write fails when it cannot be said). While
 * [block] runs, the entry is this process's own and [finishInterruptedWrites] leaves it; once [block] returns or throws,
 * an entry left behind is one to finish.
 */
internal suspend inline fun <T> FileSystem.withWriteJournal(entry: WriteJournalEntry, block: (WriteJournal) -> T): T {
    val journal = beginWrite(entry)
    try {
        return block(journal)
    } finally {
        liveWrites.remove(journal.path)
    }
}

/** Says that [entry] is under way, as this process's own; only [withWriteJournal] calls it. */
@PublishedApi
internal suspend fun FileSystem.beginWrite(entry: WriteJournalEntry): WriteJournal {
    val path = "$WRITE_JOURNAL_DIRECTORY/${Random.nextLong().toULong().toString(36)}.json"
    liveWrites += path
    var said = false
    try {
        writeString(path, writeJournalJson.encodeToString(WriteJournalEntry.serializer(), entry)).getOrThrow()
        said = true
    } finally {
        if (!said) {
            // The record may be there although the answer never came (a cancel while it was written): it goes at once,
            // not at the next start (CombinedFaultSweepTest).
            try {
                withContext(NonCancellable) {
                    delete(path).onFailure { Logger.w("WriteJournal", "Could not remove the unsaid $path: ${it.message}") }
                }
            } finally {
                liveWrites.remove(path)
            }
        }
    }
    return WriteJournal(path, entry)
}

/** The entry now says [entry]; fails when it cannot. */
internal suspend fun FileSystem.updateWrite(journal: WriteJournal, entry: WriteJournalEntry) {
    writeString(journal.path, writeJournalJson.encodeToString(WriteJournalEntry.serializer(), entry)).getOrThrow()
    journal.entry = entry
}

/** The write is over: the entry goes (an entry left behind is ended by the next [finishInterruptedWrites]). */
private suspend fun FileSystem.endWrite(journal: WriteJournal) {
    withContext(NonCancellable) {
        delete(journal.path).onFailure { Logger.w("WriteJournal", "Could not remove ${journal.path}: ${it.message}") }
    }
}

/** The hidden file took its name ([renamed] says so): nothing of it is left, and the record goes. */
internal suspend fun FileSystem.endNamedWrite(journal: WriteJournal, renamed: RenameOutcome.Renamed): String {
    endWrite(journal)
    return renamed.path
}

/**
 * The hidden file of [journal] is not needed any more (the write failed, or a copy of it is whole under the name): it
 * goes, and then the record. While it cannot be removed the record stays, so the next start finds and removes it; the
 * record ended anyway, and a hidden file of up to a whole video stayed for good. After a finished copy the record is
 * then made to say that only the removal is left ([ReadRecord.CutHidden]). Never fails: the write's own ending stands.
 */
internal suspend fun FileSystem.removeHiddenFileAndEndWrite(journal: WriteJournal) {
    withContext(NonCancellable) {
        val base = journal.entry.location
        val own = journal.entry.own
        val failure = delete(base, own).exceptionOrNull()
        if (failure == null || presence(base, own) == FilePresence.Missing) {
            endWrite(journal)
            return@withContext
        }
        Logger.w("WriteJournal", "Could not remove the hidden $own; the next start tries again: ${failure.message}")
        if (journal.entry.copyDone) {
            runSuspendCatchingPreservingCancellation {
                updateWrite(journal, journal.entry.copy(state = WriteState.Writing, copy = null, copyIdentity = null, copyDone = false))
            }.onFailure { Logger.w("WriteJournal", "The record of $own still names its copy: ${it.message}") }
        }
    }
}

/**
 * After a write that failed: whether the file it made under [relativePath] ([made] says who it is; null: none was made,
 * or none said who it is) may still be there. The write itself removes what it made, and that removal may have failed
 * too. Not known counts as there: its record then stays, for the next start to look again.
 */
internal suspend fun FileSystem.mayStillHoldTheMadeFile(base: SaveLocation, relativePath: String, made: String?): Boolean =
    made != null && runSuspendCatchingPreservingCancellation { fileIdentity(base, relativePath) }.fold({ it == made }, { true })

/**
 * The write ended well: its record goes, or, when it cannot be removed, says [WriteState.Done], so the next start never
 * takes the finished file for one being written. Fails when it can do neither: a save that says it saved must find its
 * file after the next start (a record whose removal failed still said "being written", and the next start removed the
 * finished file).
 */
internal suspend fun FileSystem.closeWrite(journal: WriteJournal) {
    withContext(NonCancellable) {
        val removed = delete(journal.path)
        if (removed.isSuccess) return@withContext
        runSuspendCatchingPreservingCancellation { updateWrite(journal, journal.entry.copy(state = WriteState.Done)) }
            .getOrElse { failure ->
                throw java.io.IOException("The record of ${journal.entry.own} could not be closed", failure)
                    .apply { removed.exceptionOrNull()?.let(::addSuppressed) }
            }
    }
}

/**
 * The path of every record there is. Throws when the folder cannot be listed (a missing folder lists as empty): read as
 * no records, a whole replacement under its hidden name was missed and the earlier content read in its place.
 */
private suspend fun FileSystem.writeJournalPaths(): List<String> =
    listFiles(WRITE_JOURNAL_DIRECTORY).map { it.trim().trimEnd('/').substringAfterLast('/') }
        .filter { it.endsWith(".json") }.sorted().map { "$WRITE_JOURNAL_DIRECTORY/$it" }

/**
 * Every record there is, each read now. Throws when the folder cannot be listed or a record cannot be read: a record
 * not read may be the one that names the whole new file.
 */
internal suspend fun FileSystem.writeJournalEntries(): List<WriteJournal> = writeJournalPaths().mapNotNull { path ->
    when (val read = readWriteJournal(path)) {
        is RecordRead.Read -> read.journal
        RecordRead.Gone, RecordRead.SetAside -> null
        is RecordRead.Unreadable -> throw java.io.IOException("The write record $path could not be read", read.cause)
    }
}

/**
 * What reading one record found. A record that could not be read used to count as none: a reader then took the earlier
 * content for the file while a whole new one waited under its hidden name, and one that did not decode was removed
 * (a later version's record, read after going back to this one, lost the hidden file it named).
 */
internal sealed interface RecordRead {
    data class Read(val journal: WriteJournal) : RecordRead

    /** Not there: its write ended after the folder was listed. */
    data object Gone : RecordRead

    /** Not read now, and not seen to be gone: nobody knows what it says, so nothing may act as if it said nothing. */
    data class Unreadable(val cause: Throwable) : RecordRead

    /**
     * Read, but of a form this version does not know (written by another version): moved whole to
     * [WRITE_JOURNAL_SET_ASIDE_DIRECTORY], never removed and never acted on (the file it names is left as it is).
     */
    data object SetAside : RecordRead
}

/** Where a record of a form this version cannot read is kept, whole, for the version that can. */
internal const val WRITE_JOURNAL_SET_ASIDE_DIRECTORY = "write-journal-set-aside"

/** The record at [path] as it is now (see [RecordRead]). */
private suspend fun FileSystem.readWriteJournal(path: String): RecordRead {
    val text = readStringWithin(path, WRITE_JOURNAL_ENTRY_MAX_BYTES).getOrElse { failure ->
        return when (presence(path)) {
            FilePresence.Missing -> RecordRead.Gone
            FilePresence.Exists, is FilePresence.Unknown -> RecordRead.Unreadable(failure)
        }
    }
    // A record is swapped in whole, so one that does not decode is not cut: it is of another version's form.
    val entry = runCatching { writeJournalJson.decodeFromString(WriteJournalEntry.serializer(), text) }
        .getOrElse { return setAside(path, text) }
    return WriteJournal(path, entry).let(RecordRead::Read)
}

/** Moves the record at [path] (holding [text]) out of the way, whole; [RecordRead.Unreadable] while it cannot. */
private suspend fun FileSystem.setAside(path: String, text: String): RecordRead {
    val kept = "$WRITE_JOURNAL_SET_ASIDE_DIRECTORY/${path.substringAfterLast('/')}"
    val moved = writeString(kept, text).mapSuspendCatching { delete(path).getOrThrow() }
    return moved.fold(
        onSuccess = {
            Logger.w("WriteJournal", "Set aside a write record of a form this version cannot read: $kept")
            RecordRead.SetAside
        },
        onFailure = { RecordRead.Unreadable(it) },
    )
}

/**
 * The entries a recovery is finishing now: one entry is finished by one recovery at a time (two at once could publish
 * one file twice, or remove what the other just published); another recovery skips it. Claimed per entry, so a save
 * whose replace finishes its own file first never waits for a whole recovery of everything.
 */
private val finishing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

/** The name [relativePath] was already taken: nothing was written and the file there is left as it is. */
class FileNameTakenException(val relativePath: String) : java.io.IOException("$relativePath is taken: the file there is left as it is")

/**
 * A new file written in place under [relativePath] (no rename: for many files, where a rename each would scan a chosen
 * folder once per file), recorded while it is written. The file is made only if the name is free, and written into
 * that very file ([FileSystem.writeIntoNewFile]); it fails when the name is taken (another app's file there is never
 * written over). Before the first byte the record says who the made file is, so a process killed meanwhile leaves no
 * cut file of ours under the name after the next start, and never has another app's file there removed. A failure or
 * cancellation removes only the file this call made (no caller removes by name: another app may hold the name then).
 */
suspend fun FileSystem.writeNewInPlace(
    base: SaveLocation,
    relativePath: String,
    block: suspend (FileWriteSink) -> Unit,
): Result<Unit> = runSuspendCatchingPreservingCancellation {
    withWriteJournal(WriteJournalEntry(base, "", relativePath, WriteState.Writing, inPlace = true)) { journal ->
        var ours: String? = null
        val made = try {
            writeIntoNewFile(base, relativePath) { sink ->
                ours = sink.identity
                sink.identity?.let { made -> updateWrite(journal, journal.entry.copy(ownIdentity = made)) }
                block(sink)
            }.getOrThrow()
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // the record goes with the failure
            // The file made here is removed by the write that failed. Still there (its removal failed too), it stays
            // recorded, for the next start to remove; the record says whose it is, also when saying so is what failed.
            cleanUpAfter(failure) {
                if (!mayStillHoldTheMadeFile(base, relativePath, ours)) endWrite(journal)
                else if (journal.entry.ownIdentity != ours) updateWrite(journal, journal.entry.copy(ownIdentity = ours))
            }
            throw failure
        }
        if (!made) {
            endWrite(journal)
            throw FileNameTakenException(relativePath)
        }
        // Closed before success is told: the next start never removes the finished file.
        closeWrite(journal)
    }
}

/**
 * The whole new file of an unfinished replace of [target], to be read in place of the usual name; null for none. Only
 * while the name is free: a file under the name is read, as a start keeps it under the name and puts the new one beside
 * it ([publishReplacement]), and a read of the new one went back to the earlier content after the start. Throws, so the
 * read fails instead of giving the earlier content, when the records cannot be listed, when one of them cannot be read
 * (it may be the one), when two whole new files wait for the name (which is newer is not known: their records are named
 * at random), and when it cannot be told whether a file is there.
 */
internal suspend fun FileSystem.unfinishedReplacement(base: SaveLocation, target: String): String? {
    val waiting = writeJournalEntries()
        .filter { it.entry.location == base && it.entry.target == target && it.entry.state !in setOf(WriteState.Writing, WriteState.Done) }
    val entry = when (waiting.size) {
        0 -> return null
        1 -> waiting.single().entry
        else -> throw java.io.IOException("${waiting.size} whole new files wait for $target; which is the newer is not known")
    }
    // A copy into the name itself (where the storage cannot rename) that is the very file the copy made may be cut: the
    // whole file is read, and a start finishes the copy. Any other file under the name (one the record does not say is
    // ours, empty or not) a start leaves there, so it is what is read.
    val ourCopyUnderTheName = entry.copy == target && entry.copyIdentity != null &&
        fileIdentity(base, target) == entry.copyIdentity
    if (!ourCopyUnderTheName) {
        when (val underTheName = presence(base, target)) {
            FilePresence.Exists -> return null
            FilePresence.Missing -> Unit
            is FilePresence.Unknown -> throw java.io.IOException("Could not tell whether $target is there", underTheName.cause)
        }
    }
    val own = entry.own
    return when (val there = presence(base, own)) {
        FilePresence.Exists -> own
        FilePresence.Missing -> null
        is FilePresence.Unknown -> throw java.io.IOException("Could not tell whether the new $target is there", there.cause)
    }
}

/**
 * The files a replace of this process is writing now (the location and the usual name). Two at once left two whole new
 * files recorded for one name, and which was newer could not be told; a second replace of a file under way is refused
 * at once ([FileBusyException]) and writes nothing, the first goes on. A claim, not a lock: nothing waits, and nothing
 * holds another while the disk is written (a start finishing a killed replace meets a save through [finishing]).
 */
private val replacesUnderWay: MutableSet<Pair<SaveLocation, String>> = java.util.concurrent.ConcurrentHashMap.newKeySet()

/** Another replace of [relativePath] is under way in this process: nothing was written, the file is as that one leaves it. */
class FileBusyException(val relativePath: String) :
    java.io.IOException("$relativePath is being saved by another save; nothing was written")

/** Runs [block] as the one replace of [target] in [base] under way now; [FileBusyException] when another one is. */
internal suspend fun <T> asTheOneReplaceOf(base: SaveLocation, target: String, block: suspend () -> T): T {
    val file = base to target
    if (!replacesUnderWay.add(file)) throw FileBusyException(target)
    try {
        return block()
    } finally {
        replacesUnderWay.remove(file)
    }
}

/** What finishing the records a killed process left for a file came to. */
internal sealed interface EarlierWrites {
    /** Every record of the file was finished, or there was none. */
    data object Settled : EarlierWrites

    /** A record of it (or one that may be of it) is still there; [why] says which and why. */
    data class Unsettled(val why: String, val cause: Throwable? = null) : EarlierWrites
}

/**
 * Finishes what a killed process left (see [WriteJournal]), at a start: a file being written is removed; a replace
 * whose new file is whole gives it the usual name when the name is free. One record is finished by one recovery at a
 * time ([finishing]). What it cannot finish stays for the next time, or for the next save of that file, which finishes
 * it first or fails ([finishEarlierWritesOf]); what stays is told in the log.
 */
suspend fun FileSystem.finishInterruptedWrites() {
    val paths = try {
        writeJournalPaths()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // all stay for the next time
        Logger.w("WriteJournal", "Could not list the write records: ${failure::class.simpleName}")
        return
    }
    for (path in paths) {
        // Still being written by this process: left.
        if (path in liveWrites) continue
        val listed = when (val read = readWriteJournal(path)) {
            is RecordRead.Read -> read.journal
            RecordRead.Gone, RecordRead.SetAside -> continue
            is RecordRead.Unreadable -> {
                Logger.w("WriteJournal", "Could not read the write record $path; it stays: ${read.cause.message}")
                continue
            }
        }
        val left = finishClaimed(path)
        if (left is EarlierWrites.Unsettled) Logger.w("WriteJournal", "A write record stays for the next time: ${left.why}")
    }
}

/**
 * Finishes every record a killed process left for [target] in [base], for the one save of it under way
 * ([asTheOneReplaceOf]). [EarlierWrites.Unsettled] when one may be left: the records could not be listed, one could not
 * be read (it may be of [target]), another recovery is finishing one, or one could not be finished. The save must not
 * go on then: its own whole file and the earlier one would both be recorded for the name, and a later read or start
 * could take the earlier one for the newer (a saved file came back as the one saved before it).
 */
internal suspend fun FileSystem.finishEarlierWritesOf(base: SaveLocation, target: String): EarlierWrites {
    val paths = try {
        writeJournalPaths()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
        return EarlierWrites.Unsettled("the write records could not be listed", failure)
    }
    for (path in paths) {
        if (path in liveWrites) continue
        val listed = when (val read = readWriteJournal(path)) {
            is RecordRead.Read -> read.journal
            RecordRead.Gone, RecordRead.SetAside -> continue
            is RecordRead.Unreadable -> return EarlierWrites.Unsettled("the write record $path could not be read", read.cause)
        }
        if (listed.entry.location != base || listed.entry.target != target) continue
        val left = finishClaimed(path)
        // Only the removal of a cut hidden file is left: it never takes the name, so it holds no later save back.
        if (left is EarlierWrites.Unsettled && readRecordOf(listed.entry) !is ReadRecord.CutHidden) return left
    }
    return EarlierWrites.Settled
}

/**
 * Finishes the record at [path] as this recovery's own: one record is finished by one recovery at a time. A write that
 * is not live now never is again (its record is made live before it is written), so the record read again now is the
 * one to act on; gone, the write ended meanwhile (acting on the record as listed removed the finished file). Settled
 * only once the record is seen gone: a finish can end well and leave its record (a copy whose last record update
 * failed), and a save that went on beside it had its file read as that record's.
 */
private suspend fun FileSystem.finishClaimed(path: String): EarlierWrites {
    if (!finishing.add(path)) return EarlierWrites.Unsettled("another recovery is finishing $path")
    try {
        val journal = when (val read = readWriteJournal(path)) {
            is RecordRead.Read -> read.journal
            RecordRead.Gone, RecordRead.SetAside -> return EarlierWrites.Settled
            is RecordRead.Unreadable -> return EarlierWrites.Unsettled("the write record $path could not be read", read.cause)
        }
        finishInterruptedWrite(journal)
        return when (val after = readWriteJournal(path)) {
            RecordRead.Gone, RecordRead.SetAside -> EarlierWrites.Settled
            is RecordRead.Read -> EarlierWrites.Unsettled("the write record $path stays after it was finished")
            is RecordRead.Unreadable -> EarlierWrites.Unsettled("the write record $path could not be read again", after.cause)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // stays for the next time
        return EarlierWrites.Unsettled("the write of $path could not be finished", failure)
    } finally {
        finishing.remove(path)
    }
}

/**
 * What a record read at a start says was left, each kind holding only what finishing it needs. The record's form (its
 * JSON) is not changed; [readRecordOf] sorts any entry, from any earlier version of it, into one kind.
 */
internal sealed interface ReadRecord {
    /** Ended well; only the record was left. */
    data object Ended : ReadRecord

    /** Written in place under its usual name and cut; [made] is who the file it made is, when the record said so. */
    data class CutInPlace(val own: String, val made: String?) : ReadRecord

    /** Cut, or never made, under a hidden name of our own: the earlier file was not touched yet. */
    data class CutHidden(val own: String) : ReadRecord

    /**
     * The copy (where the storage cannot rename) was said to be whole. The hidden file goes only while the file under
     * [copy] holds the very same bytes; another app may have written over the copy while this process was dead (its
     * removal then lost the only whole file), and what is left is then finished as [then] says.
     */
    data class CopiedWhole(val own: String, val copy: String, val then: NotCopied) : ReadRecord

    /**
     * A copy not said to be whole. A file under [copy] is ours only when it is the very file the copy made ([made]);
     * when it is not our whole copy, what is left is finished as [then] says (after removing our cut copy).
     */
    data class CopyUnsaid(val own: String, val copy: String, val made: String?, val then: NotCopied) : ReadRecord

    /** What is left once no copy of ours holds the file. */
    sealed interface NotCopied : ReadRecord

    /** A new file not yet under a name: the save did not end, so nothing of it stays. */
    data class NewUnnamed(val own: String) : NotCopied

    /** A replace whose new file was whole: the new file takes the usual name [target] now. */
    data class ReplaceWhole(val own: String, val target: String) : NotCopied
}

/** Sorts [entry] into the one kind that says what was left (in the order the earlier code looked at its fields). */
internal fun readRecordOf(entry: WriteJournalEntry): ReadRecord {
    val notCopied: ReadRecord.NotCopied =
        if (entry.target.isEmpty()) ReadRecord.NewUnnamed(entry.own) else ReadRecord.ReplaceWhole(entry.own, entry.target)
    val copy = entry.copy
    return when {
        entry.state == WriteState.Done -> ReadRecord.Ended
        entry.state == WriteState.Writing && entry.inPlace -> ReadRecord.CutInPlace(entry.own, entry.ownIdentity)
        entry.state == WriteState.Writing -> ReadRecord.CutHidden(entry.own)
        copy != null && entry.copyDone -> ReadRecord.CopiedWhole(entry.own, copy, notCopied)
        copy != null -> ReadRecord.CopyUnsaid(entry.own, copy, entry.copyIdentity, notCopied)
        else -> notCopied
    }
}

/**
 * What the files are now, as far as finishing a record needs: whether our hidden file is there, whether the file under
 * the name a write made in place is that very file, and what the file under the copy's name is against ours.
 */
internal data class SeenAtStart(val ownThere: Boolean, val ownIsMade: Boolean, val copy: CopyAgainstOwn)

/** What finishing a record does; [decideRecovery] decides it from the record and what is seen, with no side effect. */
internal sealed interface Recovery {
    /** Only the record goes. */
    data object CloseRecord : Recovery

    /** [path] goes when it is there, then the record. */
    data class RemoveThenClose(val path: String) : Recovery

    /** The file under [path] (seen to be the very one the write made) goes, then the record. */
    data class RemoveMadeThenClose(val path: String) : Recovery

    /** Our cut copy under [copy] goes, then [next]. */
    data class RemoveCutCopyThen(val copy: String, val next: Recovery) : Recovery

    /** The whole new file takes the usual name [target]; the publishing ends the record. */
    data class Publish(val target: String) : Recovery
}

/** What to do with [record], given [seen]: every kind is handled, with no else. */
internal fun decideRecovery(record: ReadRecord, seen: SeenAtStart): Recovery = when (record) {
    ReadRecord.Ended -> Recovery.CloseRecord
    // Bytes say nothing of who made a file; another app may have made the name while this process was dead.
    is ReadRecord.CutInPlace -> if (seen.ownIsMade) Recovery.RemoveMadeThenClose(record.own) else Recovery.CloseRecord
    is ReadRecord.CutHidden -> Recovery.RemoveThenClose(record.own)
    is ReadRecord.CopiedWhole ->
        if (seen.ownThere && seen.copy != CopyAgainstOwn.Same) decideRecovery(record.then, seen) else Recovery.RemoveThenClose(record.own)
    is ReadRecord.CopyUnsaid -> if (!seen.ownThere) decideRecovery(record.then, seen) else when (seen.copy) {
        // Ours and whole (the process died before saying so): the hidden file goes.
        CopyAgainstOwn.Same -> Recovery.RemoveThenClose(record.own)
        // Ours and cut (what we wrote is all of it, in order): removed, and the rest finished as if no copy was made.
        CopyAgainstOwn.Cut -> Recovery.RemoveCutCopyThen(record.copy, decideRecovery(record.then, seen))
        // Another app's, or none: left as it is.
        CopyAgainstOwn.Other -> decideRecovery(record.then, seen)
    }
    is ReadRecord.NewUnnamed -> Recovery.RemoveThenClose(record.own)
    is ReadRecord.ReplaceWhole -> if (seen.ownThere) Recovery.Publish(record.target) else Recovery.CloseRecord
}

/** Looks at only what [record] needs looked at (the copy is read only while our hidden file is there). */
private suspend fun FileSystem.seeAtStart(base: SaveLocation, record: ReadRecord, entry: WriteJournalEntry): SeenAtStart = when (record) {
    is ReadRecord.CutInPlace -> SeenAtStart(
        ownThere = false,
        ownIsMade = record.made != null && fileIdentity(base, record.own) == record.made,
        copy = CopyAgainstOwn.Other,
    )
    is ReadRecord.CopyUnsaid -> {
        val ownThere = exists(base, record.own)
        SeenAtStart(ownThere, ownIsMade = false, copy = if (ownThere) ourCopyAgainstOwn(base, entry) else CopyAgainstOwn.Other)
    }
    is ReadRecord.ReplaceWhole -> SeenAtStart(exists(base, record.own), ownIsMade = false, copy = CopyAgainstOwn.Other)
    // The bytes alone, whoever made the file: equal bytes under the name lose nothing when the hidden file goes.
    is ReadRecord.CopiedWhole -> {
        val ownThere = exists(base, record.own)
        SeenAtStart(ownThere, ownIsMade = false, copy = if (ownThere) copyAgainstOwn(base, record.copy, record.own) else CopyAgainstOwn.Other)
    }
    ReadRecord.Ended, is ReadRecord.CutHidden, is ReadRecord.NewUnnamed ->
        SeenAtStart(ownThere = false, ownIsMade = false, copy = CopyAgainstOwn.Other)
}

/** Finishes [journal]'s record: sorts it, looks, decides, and only then acts. */
private suspend fun FileSystem.finishInterruptedWrite(journal: WriteJournal) {
    val entry = journal.entry
    val record = readRecordOf(entry)
    carryOut(journal, decideRecovery(record, seeAtStart(entry.location, record, entry)))
}

private suspend fun FileSystem.carryOut(journal: WriteJournal, recovery: Recovery) {
    val entry = journal.entry
    val base = entry.location
    when (recovery) {
        Recovery.CloseRecord -> endWrite(journal)
        is Recovery.RemoveThenClose -> {
            deleteIfThere(base, recovery.path)
            endWrite(journal)
        }
        is Recovery.RemoveMadeThenClose -> {
            delete(base, recovery.path).getOrThrow()
            endWrite(journal)
        }
        is Recovery.RemoveCutCopyThen -> {
            delete(base, recovery.copy).getOrThrow()
            carryOut(journal, recovery.next)
        }
        is Recovery.Publish -> {
            val whole = entry.copy(state = WriteState.Whole, copy = null, copyDone = false)
            if (whole != entry) updateWrite(journal, whole)
            // Where it went (the usual name, or a dated one beside it) is the publishing's own to say in the log.
            val _ = publishReplacement(base, recovery.target, journal, Publisher.ALaterStart)
        }
    }
}

internal enum class CopyAgainstOwn { Same, Cut, Other }

/** [copyAgainstOwn] of the file under the copy's name, when it is the file the copy made; [CopyAgainstOwn.Other] else. */
private suspend fun FileSystem.ourCopyAgainstOwn(base: SaveLocation, entry: WriteJournalEntry): CopyAgainstOwn {
    val copy = entry.copy ?: return CopyAgainstOwn.Other
    val made = entry.copyIdentity ?: return CopyAgainstOwn.Other
    if (fileIdentity(base, copy) != made) return CopyAgainstOwn.Other
    return copyAgainstOwn(base, copy, entry.own)
}

/**
 * What the file under [copy] is against our whole hidden file [own]: the same bytes ([CopyAgainstOwn.Same]), the start
 * of them and shorter ([CopyAgainstOwn.Cut], an empty file too: it was made by our copy, which writes from the start),
 * or anything else ([CopyAgainstOwn.Other], also when it is not there). Read side by side in pieces, never whole.
 */
private suspend fun FileSystem.copyAgainstOwn(base: SaveLocation, copy: String, own: String): CopyAgainstOwn {
    if (!exists(base, copy)) return CopyAgainstOwn.Other
    return readByteStream(base, copy) { copied ->
        readByteStream(base, own) { whole ->
            val a = ByteArray(COMPARE_BUFFER_BYTES)
            val b = ByteArray(COMPARE_BUFFER_BYTES)
            var found: CopyAgainstOwn? = null
            while (found == null) {
                val inCopy = readFully(copied, a)
                val inOwn = readFully(whole, b)
                found = when {
                    (0 until minOf(inCopy, inOwn)).any { a[it] != b[it] } -> CopyAgainstOwn.Other
                    inCopy < inOwn -> CopyAgainstOwn.Cut
                    inCopy > inOwn -> CopyAgainstOwn.Other
                    inCopy < a.size -> CopyAgainstOwn.Same
                    else -> null
                }
            }
            found
        }.getOrThrow()
    }.getOrThrow()
}

/** Fills [buffer] from [source] as far as it goes; fewer bytes only at the end. */
private suspend fun readFully(source: FileReadSource, buffer: ByteArray): Int {
    var filled = 0
    while (filled < buffer.size) {
        val count = readWaitingThroughEmptyReads { source.read(buffer, filled, buffer.size - filled) }
        if (count < 0) break
        filled += count
    }
    return filled
}

private const val COMPARE_BUFFER_BYTES = 64 * 1024

private suspend fun FileSystem.deleteIfThere(base: SaveLocation, path: String) {
    if (exists(base, path)) delete(base, path).getOrThrow()
}
