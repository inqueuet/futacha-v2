@file:MustUseReturnValues

package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.util.cleanUpAfter
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.ProvenContent.Companion.proveContent
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.random.Random
import kotlin.time.Clock

/**
 * Writes a file so that an existing file at [relativePath] is never truncated
 * before a complete replacement exists.
 *
 * Locations that can rename atomically write a hidden sibling and swap it in.
 * Others (SAF) write a hidden sibling recorded in the app's own folder (see
 * WriteJournal), remove the old file only once it is whole and then rename it
 * into the name. A failure, a cancellation or a killed process at any point
 * leaves the old file or the complete new one (a killed one is finished at the
 * next start). Returns the relative path that holds the new content.
 *
 * There, a second replace of a file whose replace is under way in this process is refused at once ([asTheOneReplaceOf]),
 * and each replace first finishes what a killed replace of the file left; when that is not settled, the save fails
 * before writing anything (it used to go on, and the killed save's whole file, still recorded, was read and later named
 * in place of this one).
 *
 * There, what is under the name is read before the first byte is written, and the file is removed only while it still
 * holds exactly that ([ProvenContent]): one another app made or edited while the new content was on its way (a ZIP can
 * take minutes) stays under the name, and the new file takes a dated name. The new file is read back before the earlier
 * one goes ([readsBackAs]); a storage that kept less than it answered fails the save, the earlier file as it was. Both
 * reads go through the files in pieces of 64 KB. What is left open is the one step between the last look and the
 * removal: a chosen folder has no "remove if it is still this".
 */
suspend fun FileSystem.writeByteStreamReplacing(
    base: SaveLocation,
    relativePath: String,
    block: suspend (FileWriteSink) -> Unit
): Result<String> = writeReplacing(base, relativePath, seen = null, block)

/**
 * [writeByteStreamReplacing] for a caller that read the file there itself and decided from what it [seen] that it may
 * go: only that very content is removed, not one that took its place between the caller's read and this save.
 */
internal suspend fun FileSystem.writeByteStreamReplacing(
    base: SaveLocation,
    relativePath: String,
    seen: ContentThere,
    block: suspend (FileWriteSink) -> Unit
): Result<String> = writeReplacing(base, relativePath, seen, block)

private suspend fun FileSystem.writeReplacing(
    base: SaveLocation,
    relativePath: String,
    seen: ContentThere?,
    block: suspend (FileWriteSink) -> Unit
): Result<String> = runSuspendCatchingPreservingCancellation {
    if (supportsAtomicReplace(base)) {
        val now = Clock.System.now().toEpochMilliseconds()
        sweepStalePartialFiles(base, relativePath, now)
        val temp = siblingSavedFilePath(
            relativePath,
            partialFileName(relativePath.substringAfterLast('/'), now, Random.nextLong().toULong().toString(16))
        )
        try {
            writeByteStream(base, temp, block).getOrThrow()
            // The commit: once asked, its answer is not lost to a cancel (a swapped file the caller took for not saved).
            withContext(NonCancellable) { replaceAtomically(base, temp, relativePath) }.getOrThrow()
        } catch (failure: Throwable) {
            withContext(NonCancellable) { delete(base, temp) }
            throw failure
        }
        relativePath
    } else asTheOneReplaceOf(base, relativePath) {
        // A replace of this file a killed process left is finished first, so its new file is not left behind.
        when (val earlier = finishEarlierWritesOf(base, relativePath)) {
            EarlierWrites.Settled -> Unit
            is EarlierWrites.Unsettled ->
                throw java.io.IOException("An earlier save of $relativePath is not finished yet (${earlier.why})", earlier.cause)
        }
        val earlierContent = seen ?: contentThere(base, relativePath)
        val now = Clock.System.now().toEpochMilliseconds()
        val own = siblingSavedFilePath(
            relativePath,
            partialFileName(relativePath.substringAfterLast('/'), now, Random.nextLong().toULong().toString(16))
        )
        // Hidden and recorded while it is written (see WriteJournal); counted, so a copy can tell a whole one, and read
        // back before the earlier file may go.
        withWriteJournal(WriteJournalEntry(base, relativePath, own, WriteState.Writing)) { journal ->
            try {
                val count = ContentDigest.ContentCount()
                writeByteStream(base, own) { sink -> block(sink.counted(count)) }.getOrThrow()
                val written = count.end()
                if (!readsBackAs(base, own, written)) {
                    throw java.io.IOException("The storage did not keep all of the new $relativePath")
                }
                // The new file is whole; only now may the previous one go away. This is the commit (see below).
                updateWrite(journal, journal.entry.copy(state = WriteState.Whole, bytes = written.size))
            } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // any ending before the commit, a cancel too, removes the own file
                cleanUpAfter(failure) { removeHiddenFileAndEndWrite(journal) }
                throw failure
            }
            // From the commit on, the replace runs to its end, also when the save is cancelled: a cancel left it to the
            // next start, which then put in the new file the caller had been told was not saved (CombinedFaultSweepTest).
            withContext(NonCancellable) { publishReplacement(base, relativePath, journal, Publisher.TheSave(earlierContent)) }
        }
    }
}

/**
 * The whole new file of [journal] takes [target]: the earlier file is removed, then the new one renamed into the name
 * (or, where the storage cannot rename, copied into it). When the earlier file cannot be removed, or another save or
 * app takes the name in the meantime, the new file is put under a dated name of its own instead
 * (`<stem>-YYYYMMDD-HHMMSS-w<random>.<ext>`), the earlier file and theirs left as they are. Once the earlier file is
 * gone, a rename or copy that fails leaves the new file recorded (read in place of the name, given the name by the next
 * start) and the save fails: a dated name would leave the usual one empty for the readers. Returns where it is. Also
 * how the next start finishes a replace a killed process left (see [finishInterruptedWrites]); [publisher] says which.
 */
internal suspend fun FileSystem.publishReplacement(
    base: SaveLocation,
    target: String,
    journal: WriteJournal,
    publisher: Publisher,
): String {
    val own = journal.entry.own
    if (!journal.entry.earlierRemoved && publisher is Publisher.ALaterStart) {
        // Whatever is under the name now may be anyone's: another app may have made or edited it while this process was
        // dead, and its bytes, size or identity prove nothing. It is never removed; the new file takes the name only
        // while it is free (it used to remove the file there as the earlier one, another app's too).
        when (val there = presence(base, target)) {
            FilePresence.Missing -> Unit
            FilePresence.Exists -> {
                Logger.w("FileReplace", "Kept the file under $target; the new one finished at this start goes beside it")
                return publishUnderDatedName(base, target, journal)
            }
            is FilePresence.Unknown -> throw java.io.IOException("Could not tell whether $target is there", there.cause)
        }
    } else if (publisher is Publisher.TheSave && !journal.entry.earlierRemoved) {
        // Said first: a start that finishes this write after the removal must not take another app's later file for
        // the earlier one (SaveInterferenceSweepTest, SaveFaultSweepTest).
        try {
            updateWrite(journal, journal.entry.copy(earlierRemoved = true))
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // told as failed: nothing may appear later
            // Nothing was removed yet, so the save can still end as if it had not begun. Left recorded as whole, the next
            // start put the new file beside the earlier one, after the person had been told that it was not saved.
            cleanUpAfter(failure) { removeHiddenFileAndEndWrite(journal) }
            throw failure
        }
        when (val inTheWay = removeTheEarlier(base, target, publisher.earlier)) {
            null -> Unit
            else -> {
                Logger.w("FileReplace", "Kept the file under $target: $inTheWay")
                return publishUnderDatedName(base, target, journal)
            }
        }
    }
    val renamed = renameIfAbsent(base, own, target).getOrElse { failure ->
        // The name is free and the new file whole: it stays recorded, read in place of the name and given the name by
        // the next start (a dated name would leave the usual one empty for the readers).
        throw java.io.IOException("The new $target could not take its name yet; it is kept and finished later", failure)
    }
    return when (renamed) {
        is RenameOutcome.Renamed -> if (renamed.path == target) endNamedWrite(journal, renamed) else takeTheAskedName(base, target, journal, renamed)
        // Another save or app made the name after the old file went: theirs stays, ours takes a dated name.
        RenameOutcome.Taken -> {
            Logger.w("FileReplace", "$target was taken in the meantime")
            publishUnderDatedName(base, target, journal)
        }
        // Only a storage that cannot rename has its file copied into the name.
        RenameOutcome.Unsupported -> copyInto(base, target, journal) ?: publishUnderDatedName(base, target, journal)
    }
}

/**
 * The provider put the new file under a name of its own ([given]) although [target] is free: asked once more, as the
 * readers look under the usual name only (an index saved under "index (1).json" read as no index). Refused again, or
 * the name taken meanwhile, it stays where it is.
 */
private suspend fun FileSystem.takeTheAskedName(base: SaveLocation, target: String, journal: WriteJournal, given: RenameOutcome.Renamed): String {
    Logger.w("FileReplace", "The provider named the new $target ${given.path}; asked again")
    // The record follows the file, so a start finishes a second rename that was killed.
    // Not said, the record names a file that is gone, and a start only closes it.
    runSuspendCatchingPreservingCancellation { updateWrite(journal, journal.entry.copy(own = given.path)) }
        .onFailure { Logger.w("FileReplace", "The name the provider gave was not recorded: ${it.message}") }
    val again = renameIfAbsent(base, given.path, target).getOrNull()
    return endNamedWrite(journal, again as? RenameOutcome.Renamed ?: given)
}

/**
 * Removes the file under [target] when it still holds what the save found there as it began ([earlier]). Null when the
 * name is free afterwards as far as is known (the rename that follows refuses a name that is taken); else why the file
 * there stays.
 */
private suspend fun FileSystem.removeTheEarlier(base: SaveLocation, target: String, earlier: ContentThere): String? {
    val proven = when (earlier) {
        is ContentThere.Read -> proveContent(base, target, earlier.digest)
        ContentThere.Missing, is ContentThere.NotRead -> null
    }
    if (proven == null) return when (presence(base, target)) {
        FilePresence.Missing, is FilePresence.Unknown -> null
        FilePresence.Exists -> "it is not known to be the one this save began with"
    }
    val removed = delete(proven.base, proven.relativePath)
    // Asked of the file, not of the answer: a provider that timed out after it had removed the file left the
    // usual name empty, with the new file under a dated one. Not known: the rename refuses a name that is taken.
    return when (presence(base, target)) {
        FilePresence.Exists -> "it could not be removed (${removed.exceptionOrNull()?.message})"
        FilePresence.Missing, is FilePresence.Unknown -> null
    }
}

/** Who gives a whole new file its name ([publishReplacement]). */
internal sealed interface Publisher {
    /** The save itself, which read what was under the name when it began ([earlier]): that content it removes, then names the new one. */
    class TheSave(val earlier: ContentThere) : Publisher

    /** A start finishing a replace a killed process left: it removes nothing under the name. */
    data object ALaterStart : Publisher
}

/**
 * The new file of [journal] under a dated name of its own beside [target] (the earlier file is still there, or another
 * app's file took the name): renamed there, or copied where the storage cannot rename. When neither works the new file
 * stays hidden and recorded (the next start tries again), and the save fails.
 */
private suspend fun FileSystem.publishUnderDatedName(base: SaveLocation, target: String, journal: WriteJournal): String {
    val fileName = target.substringAfterLast('/')
    val dot = fileName.lastIndexOf('.').takeIf { it > 0 }
    val stem = if (dot == null) fileName else fileName.substring(0, dot)
    val dotExtension = if (dot == null) "" else fileName.substring(dot)
    val stamp = formatAlternateSavedFileStamp(Clock.System.now().toEpochMilliseconds())
    val dated = siblingSavedFilePath(target, "$stem-$stamp-w${Random.nextLong().toULong().toString(36)}$dotExtension")
    val renamed = renameIfAbsent(base, journal.entry.own, dated).getOrNull()
    if (renamed is RenameOutcome.Renamed) {
        Logger.w("FileReplace", "Kept the new file as ${renamed.path}")
        return endNamedWrite(journal, renamed)
    }
    if (renamed == RenameOutcome.Unsupported || renamed == null) {
        copyInto(base, dated, journal)?.let { return it }
    }
    throw java.io.IOException("The new $target could not be put under a name yet; it is kept and finished later")
}

/**
 * The whole new file of [journal] copied into [target], a file this copy makes itself ([FileSystem.writeNewByteStream]):
 * a name another save or app took is left alone (null). The entry names the copy while it is written, so a killed copy
 * is removed at the next start; the copy counts as whole only when it holds the whole file. On success the hidden file
 * goes and the path is returned. On failure only the file this copy made is removed, the entry says the new file is
 * whole again, and the failure is thrown (a cancellation too).
 */
private suspend fun FileSystem.copyInto(base: SaveLocation, target: String, journal: WriteJournal): String? {
    val whole = journal.entry
    val expectedBytes = whole.bytes
    val copied: String?
    var ours: String? = null
    try {
        updateWrite(journal, whole.copy(state = WriteState.Copying, copy = target))
        copied = readByteStream(base, whole.own) { source ->
            writeNewByteStream(base, target) { sink ->
                // Who the made file is, said before its first byte: the next start removes a file under the name only
                // when it is this very file (see WriteJournalEntry.copyIdentity).
                ours = sink.identity
                sink.identity?.let { made -> updateWrite(journal, journal.entry.copy(copyIdentity = made)) }
                val buffer = ByteArray(COPY_INTO_NAME_BUFFER_BYTES)
                var copiedBytes = 0L
                while (true) {
                    val count = readWaitingThroughEmptyReads { source.read(buffer, 0, buffer.size) }
                    if (count < 0) break
                    sink.write(buffer, 0, count)
                    copiedBytes += count
                }
                // Thrown inside the write, so the file it made is removed with it.
                if (copiedBytes != expectedBytes) {
                    throw java.io.IOException("Copied $copiedBytes of $expectedBytes bytes into $target")
                }
            }.getOrThrow()
        }.getOrThrow()
        // No look at the copy by its name afterwards: another app may have replaced it under the name by then, and a
        // check that removed a file of the wrong size removed theirs (SaveInterferenceSweepTest). The count above, in
        // the very file the copy made, says whether it is whole.
    } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
        // The made file is gone, and the entry goes back; still there (its removal failed too), the entry goes on naming
        // it, so that the next start removes it and the whole hidden file is read meanwhile. Forgotten, the cut copy
        // stayed under the usual name for good.
        if (failure !is Error) cleanUpAfter(failure) {
            updateWrite(journal, if (mayStillHoldTheMadeFile(base, target, ours)) {
                whole.copy(state = WriteState.Copying, copy = target, copyIdentity = ours)
            } else whole)
        }
        throw failure
    }
    if (copied == null) {
        Logger.w("FileReplace", "$target was taken in the meantime")
        // Not said: the entry still names the copy, which the next start finds is not ours by its size and leaves.
        runSuspendCatchingPreservingCancellation { updateWrite(journal, whole) }
            .onFailure { Logger.w("FileReplace", "The record was not updated: ${it.message}") }
        return null
    }
    withContext(NonCancellable) {
        // Said before the hidden file goes: until then a file under the name is never taken for ours.
        runSuspendCatchingPreservingCancellation { updateWrite(journal, journal.entry.copy(copyDone = true)) }
            .onSuccess { removeHiddenFileAndEndWrite(journal) }
            // The hidden file stays recorded as whole; the next start puts it beside the copy (a duplicate, not a loss).
            .onFailure { Logger.w("FileReplace", "The finished copy of $target was not recorded: ${it.message}") }
    }
    return copied
}

private const val COPY_INTO_NAME_BUFFER_BYTES = 64 * 1024

/**
 * [bytes] as the whole file at [relativePath], the earlier file kept until they are whole: swapped in where the location
 * can ([FileSystem.writeBytes] there), else by [writeByteStreamReplacing]. Fails when the file could not take its name
 * (the new one is kept under a dated name, or recorded and finished at the next start). The way every small file of a
 * location (an index, a record, a page) is written: a chosen folder writes in place, and a failed or killed write
 * there cut the earlier file (LocationWriteArchitectureTest).
 */
suspend fun FileSystem.replaceFile(base: SaveLocation, relativePath: String, bytes: ByteArray): Result<Unit> =
    if (supportsAtomicReplace(base)) {
        writeBytes(base, relativePath, bytes)
    } else {
        writeByteStreamReplacing(base, relativePath) { sink -> sink.write(bytes, 0, bytes.size) }
            .mapCatching { written ->
                if (written != relativePath) throw java.io.IOException("保存先のファイル名を変えられませんでした（$written に残しました）")
            }
    }

/** [replaceFile] of UTF-8 text. */
suspend fun FileSystem.replaceFile(base: SaveLocation, relativePath: String, text: String): Result<Unit> =
    if (supportsAtomicReplace(base)) writeString(base, relativePath, text) else replaceFile(base, relativePath, text.encodeToByteArray())

private const val STALE_PARTIAL_FILE_AGE_MILLIS = 60L * 60L * 1000L

/** `.<name>.partial-t<epochMillis>-<random>`; the time lets later writes tell a leftover from a live write. */
internal fun partialFileName(fileName: String, nowEpochMillis: Long, random: String): String =
    ".$fileName.partial-t$nowEpochMillis-$random"

/**
 * Whether [candidate] is a temporary file of [fileName] left by a write that was killed:
 * one stamped over an hour ago, or one in the older unstamped format (no live write uses it).
 */
internal fun isStalePartialFile(candidate: String, fileName: String, nowEpochMillis: Long): Boolean {
    val prefix = ".$fileName.partial-"
    if (!candidate.startsWith(prefix)) return false
    val rest = candidate.substring(prefix.length)
    if (rest.isEmpty()) return false
    if (!rest.startsWith("t")) return rest.all { it in '0'..'9' || it in 'a'..'f' }
    val stamp = rest.substring(1).substringBefore('-').toLongOrNull() ?: return false
    return stamp <= nowEpochMillis - STALE_PARTIAL_FILE_AGE_MILLIS
}

/** A process killed mid-write leaves its hidden temp file; remove such leftovers next to the target. */
private suspend fun FileSystem.sweepStalePartialFiles(base: SaveLocation, relativePath: String, nowEpochMillis: Long) {
    val fileName = relativePath.substringAfterLast('/')
    val parent = relativePath.substringBeforeLast('/', missingDelimiterValue = "")
    // A sweep: a folder that cannot be listed leaves its leftovers for the next save.
    val stale = listFilesOrNothing(base, parent)
        .map { it.trim().trimEnd('/').substringAfterLast('/') }
        .filter { isStalePartialFile(it, fileName, nowEpochMillis) }
        .take(16)
    stale.forEach { name -> delete(base, siblingSavedFilePath(relativePath, name)) }
}

internal fun siblingSavedFilePath(relativePath: String, fileName: String): String {
    val parent = relativePath.substringBeforeLast('/', missingDelimiterValue = "")
    return if (parent.isEmpty()) fileName else "$parent/$fileName"
}

internal fun formatAlternateSavedFileStamp(epochMillis: Long): String {
    val time = kotlin.time.Instant.fromEpochMilliseconds(epochMillis)
        .toLocalDateTime(TimeZone.currentSystemDefault())
    fun two(value: Int) = value.toString().padStart(2, '0')
    return "${time.year}${two(time.month.ordinal + 1)}${two(time.day)}-" +
        "${two(time.hour)}${two(time.minute)}${two(time.second)}"
}
