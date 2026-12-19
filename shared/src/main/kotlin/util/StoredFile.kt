@file:MustUseReturnValues

package com.valoser.futacha.shared.util

import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * The app's own small state files that must survive a kill and a power cut: credentials, usage records, the migration
 * number, the copies kept before a source is emptied. Formerly `android.util.AtomicFile`, which on API 26-29 wrote the
 * first version straight under the final name (a kill left it cut, and it was taken as written) and whose `.bak`
 * recovery a look at `baseFile` before `openRead()` skipped. Only this file touches those names (StoredFileArchitectureTest).
 *
 * What it promises (StoredFileTest checks each, on API 28 and 36):
 * - **A replace is whole or not at all**: the bytes go to a hidden file beside the final one, which is synced, closed
 *   and renamed over the final name in one step; the folder is synced after, so a power cut keeps the rename. Before the
 *   rename every failure leaves the earlier file as it was; [StoredWrite.Failed.stage] says which step failed, and only a
 *   failed folder sync leaves the new file named without the promise that it lasts.
 * - **What AtomicFile left is taken up first**, by a read and by a replace alike: a `.bak` is the last whole version
 *   (AtomicFile renamed the file to it before writing and removed it only once the new one was synced), so it goes back
 *   under the name; a `.new` is a write AtomicFile never finished, and goes. This writer never makes either name.
 * - **A read tells its answers apart**: [StoredRead.Missing] only when the file is known not to be there, apart from
 *   [StoredRead.Unreadable] (a lookup or read that failed, a `.bak` that could not be put back) and
 *   [StoredRead.TooLarge].
 * - **Memory**: a replace holds only the caller's array; a read at most what [readBytesWithin] uses for [maxBytes]
 *   (the collected bytes and its final copy, about twice the file at the end).
 * - **Thread**: blocking file work; call it off the main thread (the callers run on the IO dispatcher).
 */
sealed interface StoredWrite {
    data object Written : StoredWrite

    /** Not written: [stage] failed. The earlier file is under the name as it was, unless only the folder sync failed. */
    data class Failed(val stage: StoredWriteStage, val cause: Exception) : StoredWrite {
        val earlierKept: Boolean get() = stage != StoredWriteStage.FolderSync
    }
}

enum class StoredWriteStage { Recovery, Open, Write, Sync, Close, Rename, FolderSync }

sealed interface StoredRead {
    data object Missing : StoredRead
    data object TooLarge : StoredRead
    data class Unreadable(val cause: Exception) : StoredRead
    class Content(val bytes: ByteArray) : StoredRead
}

/** The bytes of [file], the leftovers of AtomicFile taken up first; at most [maxBytes]. */
fun readStoredFile(file: File, maxBytes: Long): StoredRead {
    recoverAtomicFileLeftovers(file)?.let { return StoredRead.Unreadable(it) }
    val input = try {
        FileInputStream(file)
    } catch (absent: FileNotFoundException) {
        // Not there only when the system says so; a lookup that fails is not an answer of "not there".
        return if (Files.notExists(file.toPath())) StoredRead.Missing else StoredRead.Unreadable(absent)
    }
    return try {
        input.use { StoredRead.Content(it.readBytesWithin(maxBytes, file.name)) }
    } catch (_: ReadLimitExceededException) {
        StoredRead.TooLarge
    } catch (failure: IOException) {
        StoredRead.Unreadable(failure)
    }
}

/** Puts [bytes] under [file]'s name, whole or not at all (see the file's comment). */
fun replaceStoredFile(file: File, bytes: ByteArray): StoredWrite {
    recoverAtomicFileLeftovers(file)?.let { return StoredWrite.Failed(StoredWriteStage.Recovery, it) }
    return writeReplacing(file, syncFolder = true) { it.write(bytes) }
}

/**
 * Moves [from] over [to] in one rename (making [to]'s folder first), then syncs both folders so the move lasts a power cut. Before the rename a
 * failure leaves both where they were ([StoredWriteStage.Rename]); only a failed folder sync leaves the move made.
 */
fun moveStoredFile(from: File, to: File): StoredWrite {
    try {
        storedFileFaultForTest?.invoke(StoredWriteStage.Rename, null)
        val folder = checkNotNull(to.absoluteFile.parentFile)
        if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) throw IOException("could not make $folder")
        renameOver(from, to)
    } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // told with its step
        return StoredWrite.Failed(StoredWriteStage.Rename, failure)
    }
    return try {
        storedFileFaultForTest?.invoke(StoredWriteStage.FolderSync, null)
        listOfNotNull(to.absoluteFile.parentFile, from.absoluteFile.parentFile).distinct().forEach(::syncFolder)
        StoredWrite.Written
    } catch (failure: IOException) {
        StoredWrite.Failed(StoredWriteStage.FolderSync, failure)
    }
}

/** [moveStoredFile], a failure thrown as an [IllegalStateException] saying [what] (as `check(renameTo(...))` did). */
fun moveStoredFileOrThrow(from: File, to: File, what: () -> String) {
    val moved = moveStoredFile(from, to)
    if (moved is StoredWrite.Failed) throw IllegalStateException("${what()} (${moved.stage})", moved.cause)
}

/** [replaceStoredFile], a failure thrown as an [IllegalStateException] saying [what]. */
fun replaceStoredFileOrThrow(file: File, bytes: ByteArray, what: () -> String) {
    val written = replaceStoredFile(file, bytes)
    if (written is StoredWrite.Failed) throw IllegalStateException("${what()} (${written.stage})", written.cause)
}

/** Removes [file] and what AtomicFile kept beside it; true when none of them is left. */
fun deleteStoredFile(file: File): Boolean =
    listOf(file, backupOf(file), unfinishedOf(file)).map { candidate -> candidate.delete() || !candidate.exists() }.all { it }

/**
 * The one replacing write of the app's files of their own ([AndroidFileSystem.writeBytes] uses it too, without the
 * folder sync): a hidden file beside [file], written by [write], flushed, synced, closed, renamed over [file].
 */
internal fun writeReplacing(file: File, syncFolder: Boolean, write: (OutputStream) -> Unit): StoredWrite {
    val parent = file.absoluteFile.parentFile ?: return StoredWrite.Failed(StoredWriteStage.Open, IOException("no folder for $file"))
    val temp = try {
        storedFileFaultForTest?.invoke(StoredWriteStage.Open, null)
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) throw IOException("could not make $parent")
        File.createTempFile("tmp_", ".tmp", parent)
    } catch (failure: IOException) {
        return StoredWrite.Failed(StoredWriteStage.Open, failure)
    }
    var stage = StoredWriteStage.Open
    try {
        val output = FileOutputStream(temp, false)
        try {
            stage = StoredWriteStage.Write
            storedFileFaultForTest?.invoke(stage, output)
            write(output)
            output.flush()
            stage = StoredWriteStage.Sync
            storedFileFaultForTest?.invoke(stage, output)
            output.fd.sync()
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // closed, then told as it was
            val _ = runCatching { output.close() } // the write's own failure is the one told
            throw failure
        }
        stage = StoredWriteStage.Close
        storedFileFaultForTest?.invoke(stage, null)
        output.close()
        stage = StoredWriteStage.Rename
        storedFileFaultForTest?.invoke(stage, null)
        renameOver(temp, file)
    } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // any step's failure, told with its step
        if (!temp.delete() && temp.exists()) Logger.w(TAG, "Could not remove ${temp.name}")
        return StoredWrite.Failed(stage, failure)
    }
    if (syncFolder) {
        try {
            storedFileFaultForTest?.invoke(StoredWriteStage.FolderSync, null)
            syncFolder(parent)
        } catch (failure: IOException) {
            return StoredWrite.Failed(StoredWriteStage.FolderSync, failure)
        }
    }
    return StoredWrite.Written
}

/** null when nothing was left or it was taken up; the failure otherwise. */
private fun recoverAtomicFileLeftovers(file: File): Exception? = try {
    storedFileFaultForTest?.invoke(StoredWriteStage.Recovery, null)
    val backup = backupOf(file)
    if (Files.exists(backup.toPath())) {
        renameOver(backup, file)
        syncFolder(checkNotNull(file.absoluteFile.parentFile))
        Logger.w(TAG, "Put the last whole ${file.name} back from its .bak")
    }
    Files.deleteIfExists(unfinishedOf(file).toPath())
    null
} catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // an IOException or a refusal of the system alike
    failure
}

/** rename(2) in one step over [to] (the same filesystem: the hidden file is made beside it). */
private fun renameOver(from: File, to: File) {
    val _ = Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
}

private fun syncFolder(folder: File) {
    FileChannel.open(folder.toPath(), StandardOpenOption.READ).use { it.force(true) }
}

private fun backupOf(file: File) = File(file.path + ".bak")
private fun unfinishedOf(file: File) = File(file.path + ".new")

private const val TAG = "StoredFile"

/**
 * Tests only: called before each step with the stream being written (at [StoredWriteStage.Write] and
 * [StoredWriteStage.Sync]); it may write part of the bytes, throw, or copy the folder as a kill there would leave it.
 */
@Volatile internal var storedFileFaultForTest: ((StoredWriteStage, OutputStream?) -> Unit)? = null
