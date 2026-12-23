package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.random.Random
import kotlin.time.Clock

/**
 * Writes a new file without ever replacing or removing one that is there: the shared way to save under a name that
 * may be taken (an earlier save of the same thing, a file taken in from outside).
 *
 * The bytes go under a hidden name of this write's own first (`.<ownStem>.<extension>.partial-t<time>-<random>`, recorded
 * in the app's own folder while it is written; see [WriteJournal]), which no earlier file can hold and no reader takes
 * for a saved file, so a killed process never leaves a cut file under a name (the next start removes it). Once whole,
 * the file is renamed to the first of [names] that is free at that moment: the rename itself refuses a name that is
 * taken ([FileSystem.renameIfAbsent]), so a lookup that wrongly answers "free" cannot cost a file. The lookup is only a
 * hint to skip names that are taken. When every name is taken or a rename fails, the file takes a name of its own
 * (`<ownStem>-w<random>.<extension>`); where the storage cannot rename, it is copied into that name. When the write
 * fails, only the file this call wrote is removed. Returns the relative path. [directory] may be "" (the location
 * itself); [extension] may be "" (no extension).
 */
internal suspend fun FileSystem.writeNewFile(
    base: SaveLocation,
    directory: String,
    ownStem: String,
    extension: String,
    names: List<String>,
    block: suspend (FileWriteSink) -> Unit,
): String {
    fun pathOf(name: String) = if (directory.isEmpty()) name else "$directory/$name"
    val dotExtension = if (extension.isEmpty()) "" else ".$extension"
    val random = Random.nextLong().toULong().toString(36)
    val ownName = pathOf("$ownStem-w$random$dotExtension")
    val hidden = pathOf(partialFileName("$ownStem$dotExtension", Clock.System.now().toEpochMilliseconds(), random))
    return withWriteJournal(WriteJournalEntry(base, "", hidden, WriteState.Writing)) { journal ->
        var writtenBytes = 0L
        try {
            writeByteStream(base, hidden) { sink ->
                block(object : FileWriteSink {
                    override suspend fun write(bytes: ByteArray, offset: Int, length: Int) {
                        sink.write(bytes, offset, length)
                        writtenBytes += length
                    }
                })
            }.getOrThrow()
            updateWrite(journal, journal.entry.copy(state = WriteState.Whole, bytes = writtenBytes))
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // any failure, cancellation too, removes the own file
            cleanUpAfter(failure) { removeHiddenFileAndEndWrite(journal) }
            throw failure
        }
        // Whole and recorded: the commit. From here the file is put under a name to the end, also when the save is
        // cancelled: a cancel left the hidden file and its record for the next start, or took a name and lost the answer.
        withContext(NonCancellable) { nameNewFile(base, names.map(::pathOf), ownName, hidden, journal, writtenBytes) }
    }
}

/** The whole [hidden] file of [journal] under the first free of [targets], else [ownName] (see [writeNewFile]). */
private suspend fun FileSystem.nameNewFile(
    base: SaveLocation,
    targets: List<String>,
    ownName: String,
    hidden: String,
    journal: WriteJournal,
    writtenBytes: Long,
): String {
    for (target in targets) {
        val takenAsFarAsKnown = try {
            exists(base, target)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") _: Exception) { // unknown: the rename decides
            false
        }
        if (takenAsFarAsKnown) continue
        val renamed = renameIfAbsent(base, hidden, target).getOrElse { error ->
            Logger.w("NewFileWriter", "The rename into $target failed: ${error.message}")
            break
        }
        when (renamed) {
            is RenameOutcome.Renamed -> return endNamedWrite(journal, renamed)
            // Taken in the meantime: the next name.
            RenameOutcome.Taken -> Unit
            // This storage cannot rename: no other name would work either.
            RenameOutcome.Unsupported -> return copyNewFileInto(base, ownName, hidden, journal, writtenBytes)
        }
    }
    // Every name taken, or a rename failed: a name of its own.
    val renamed = renameIfAbsent(base, hidden, ownName).getOrNull()
    if (renamed is RenameOutcome.Renamed) return endNamedWrite(journal, renamed)
    return copyNewFileInto(base, ownName, hidden, journal, writtenBytes)
}

/**
 * The whole [hidden] file copied into [target] (a file the copy makes itself), where the storage cannot rename; the
 * entry names the copy while it is written. On failure both go and the failure is thrown. A hidden file that cannot be
 * removed stays recorded, whichever way the copy ended; so does a cut copy, with the hidden file it is told by.
 */
private suspend fun FileSystem.copyNewFileInto(
    base: SaveLocation,
    target: String,
    hidden: String,
    journal: WriteJournal,
    expectedBytes: Long,
): String {
    var ours: String? = null
    var copiedWhole = false
    return finallyCleaning({
        if (!journal.entry.copyDone && mayStillHoldTheMadeFile(base, target, ours.takeIf { !copiedWhole })) {
            // The cut copy could not be removed: the record goes on naming it (and says whose it is, also when saying so
            // is what failed), and the next start removes both.
            if (journal.entry.copyIdentity != ours) updateWrite(journal, journal.entry.copy(copyIdentity = ours))
        } else removeHiddenFileAndEndWrite(journal)
    }) {
        updateWrite(journal, journal.entry.copy(state = WriteState.Copying, copy = target))
        val copied = readByteStream(base, hidden) { source ->
            writeNewByteStream(base, target) { sink ->
                // Who the made file is, said before its first byte (see WriteJournalEntry.copyIdentity).
                ours = sink.identity
                sink.identity?.let { made -> updateWrite(journal, journal.entry.copy(copyIdentity = made)) }
                val buffer = ByteArray(NEW_FILE_COPY_BUFFER_BYTES)
                var copiedBytes = 0L
                while (true) {
                    val count = readWaitingThroughEmptyReads { source.read(buffer, 0, buffer.size) }
                    if (count < 0) break
                    sink.write(buffer, 0, count)
                    copiedBytes += count
                }
                if (copiedBytes != expectedBytes) throw java.io.IOException("Copied $copiedBytes of $expectedBytes bytes into $target")
            }.getOrThrow()
        }.getOrThrow() ?: throw java.io.IOException("$target is taken")
        copiedWhole = true
        // Said before the hidden file goes: until then a file under the name is never taken for ours. Not said, the
        // next start leaves the copy (ours, whole) and removes only the hidden file.
        runSuspendCatchingPreservingCancellation { updateWrite(journal, journal.entry.copy(copyDone = true)) }
            .onFailure { Logger.w("NewFileWriter", "The finished copy of $target was not recorded: ${it.message}") }
        copied
    }
}

private const val NEW_FILE_COPY_BUFFER_BYTES = 64 * 1024
