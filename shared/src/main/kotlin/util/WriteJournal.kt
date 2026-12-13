@file:MustUseReturnValues

package com.valoser.futacha.shared.util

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
internal suspend fun FileSystem.endWrite(journal: WriteJournal) {
    withContext(NonCancellable) {
        delete(journal.path).onFailure { Logger.w("WriteJournal", "Could not remove ${journal.path}: ${it.message}") }
    }
}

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

/** Every entry there is; one that cannot be read is removed (it is never cut: it is swapped in whole). */
internal suspend fun FileSystem.writeJournalEntries(): List<WriteJournal> {
    val names = runSuspendCatchingPreservingCancellation { listFiles(WRITE_JOURNAL_DIRECTORY) }.getOrNull().orEmpty()
    return names.map { it.trim().trimEnd('/').substringAfterLast('/') }.filter { it.endsWith(".json") }.sorted().mapNotNull { name ->
        readWriteJournal("$WRITE_JOURNAL_DIRECTORY/$name")
    }
}

/** The entry at [path] as it is now; null when it is gone or cannot be read (one that does not decode is removed). */
private suspend fun FileSystem.readWriteJournal(path: String): WriteJournal? {
    val text = readStringWithin(path, WRITE_JOURNAL_ENTRY_MAX_BYTES).getOrNull() ?: return null
    val entry = runCatching { writeJournalJson.decodeFromString(WriteJournalEntry.serializer(), text) }.getOrNull()
    if (entry == null) {
        delete(path)
        return null
    }
    return WriteJournal(path, entry)
}

/**
 * The entries a recovery is finishing now: one entry is finished by one recovery at a time (two at once could publish
 * one file twice, or remove what the other just published); another recovery skips it. Claimed per entry, so a save
 * whose replace finishes its own file first never waits for a whole recovery of everything.
 */
private val finishing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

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
        val made = try {
            writeIntoNewFile(base, relativePath) { sink ->
                sink.identity?.let { made -> updateWrite(journal, journal.entry.copy(ownIdentity = made)) }
                block(sink)
            }.getOrThrow()
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // the record goes with the failure
            endWrite(journal)
            throw failure
        }
        if (!made) {
            endWrite(journal)
            throw java.io.IOException("$relativePath is taken: the file there is left as it is")
        }
        // Closed before success is told: the next start never removes the finished file.
        closeWrite(journal)
    }
}

/** The whole new file of an unfinished replace of [target], to be read in place of the usual name; null for none. */
internal suspend fun FileSystem.unfinishedReplacement(base: SaveLocation, target: String): String? =
    writeJournalEntries()
        .lastOrNull { it.entry.location == base && it.entry.target == target && it.entry.state !in setOf(WriteState.Writing, WriteState.Done) }
        ?.entry?.own
        ?.takeIf { exists(base, it) }

/**
 * Finishes what a killed process left (see [WriteJournal]): a file being written is removed; a replace whose new file
 * is whole gives it the usual name. With [base] and [target], only the entries of that file. Never fails: an entry it
 * cannot finish stays for the next time.
 */
suspend fun FileSystem.finishInterruptedWrites(base: SaveLocation? = null, target: String? = null) {
    for (listed in writeJournalEntries()) {
        if (base != null && (listed.entry.location != base || listed.entry.target != target)) continue
        // Still being written by this process: left. A write that is not live now never is again (its entry is made
        // live before it is written), so the entry read again now is the one to act on; gone, the write ended while
        // this recovery went through the list (it used to act on the entry as listed, and removed the finished file).
        if (listed.path in liveWrites || !finishing.add(listed.path)) continue
        try {
            val journal = readWriteJournal(listed.path) ?: continue
            finishClaimed(journal)
        } finally {
            finishing.remove(listed.path)
        }
    }
}

private suspend fun FileSystem.finishClaimed(journal: WriteJournal) {
    try {
        finishInterruptedWrite(journal)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // stays for the next time
        Logger.w("WriteJournal", "Could not finish the write of ${journal.entry.own}: ${failure.message}")
    }
}

private suspend fun FileSystem.finishInterruptedWrite(journal: WriteJournal) {
    val entry = journal.entry
    val base = entry.location
    when {
        // Ended well; only the record could not be removed then.
        entry.state == WriteState.Done -> Unit
        // Written in place and cut: removed only when the file under the name is the very file this write made (bytes
        // say nothing of who made a file; another app may have made the name while this process was dead).
        entry.state == WriteState.Writing && entry.inPlace -> {
            val made = entry.ownIdentity
            if (made != null && fileIdentity(base, entry.own) == made) delete(base, entry.own).getOrThrow()
        }
        // Cut, or never made, under a hidden name of our own: the earlier file was not touched yet.
        entry.state == WriteState.Writing -> deleteIfThere(base, entry.own)
        // The copy was said to be whole: it is ours and holds the file, so the hidden one goes.
        entry.copy != null && entry.copyDone -> deleteIfThere(base, entry.own)
        // A copy not said to be whole: a file under its name may be another app's (made while this process was dead),
        // whatever its bytes (its size, or bytes like the start of ours, were taken for our copy and removed). Only the
        // very file the copy made is ours ([WriteJournalEntry.copyIdentity]); its bytes then tell whole from cut.
        entry.copy != null && exists(base, entry.own) && when (ourCopyAgainstOwn(base, entry)) {
            // Ours and whole (the process died before saying so): the hidden file goes.
            CopyAgainstOwn.Same -> { deleteIfThere(base, entry.own); true }
            // Ours and cut (what we wrote is all of it, in order): removed, and the hidden file is finished below.
            CopyAgainstOwn.Cut -> { delete(base, entry.copy).getOrThrow(); false }
            // Another app's, or none: left as it is.
            CopyAgainstOwn.Other -> false
        } -> Unit
        // A new file not yet under a name: the save did not end, so nothing of it stays.
        entry.target.isEmpty() -> deleteIfThere(base, entry.own)
        // A replace with its new file whole: the new file takes the usual name now.
        exists(base, entry.own) -> {
            val whole = entry.copy(state = WriteState.Whole, copy = null, copyDone = false)
            if (whole != entry) updateWrite(journal, whole)
            // Where it went (the usual name, or a dated one beside it) is the publishing's own to say in the log.
            val _ = publishReplacement(base, entry.target, journal)
            return
        }
    }
    endWrite(journal)
}

private enum class CopyAgainstOwn { Same, Cut, Other }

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
