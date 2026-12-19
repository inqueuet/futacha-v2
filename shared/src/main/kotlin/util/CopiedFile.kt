@file:MustUseReturnValues

package com.valoser.futacha.shared.util

/**
 * A small app-private file kept as two copies, the primary and `<path>.backup`, so damage to one leaves the other. Every
 * file of the app kept this way goes through here (`CopiedFileArchitectureTest`).
 *
 * What it keeps (each one is tested in `CopiedFileTest`):
 * - **No copy is older than a finished write.** A write puts the same content into the backup, then the primary (each
 *   replaced atomically by [FileSystem.writeString]). A kill between the two leaves the backup newer than the primary,
 *   never older; the primary is read first. The cookie file used to keep the content from *before* each write as its
 *   backup, so a damaged primary brought back cookies the person had deleted.
 * - **Missing is proven, not guessed.** A copy is missing only when the look-up says so and its read finds no file.
 * - **A read that failed is not read as empty.** The answer is a type ([CopiedRead]): the file is missing, was read
 *   (from the primary or the backup), or was damaged and has been set aside. An I/O failure is a failed [Result]: nothing
 *   is known, and [write] refuses until a read succeeds, so a store cannot write a value built without the file's.
 * - **Damaged bytes are kept, never written over.** A copy that cannot be decoded, is over [maxBytes] or was written by a
 *   newer version is first copied to `<path>.unreadable` (then `.unreadable.2` …, at most [MAX_SET_ASIDE]); the original
 *   goes only after that copy was made. When the primary is of a newer version, both copies are set aside: an older
 *   backup must not replace a newer primary.
 * - **One read when the primary is good.** The backup is read only when the primary cannot be used.
 * - **A write is never larger than a read accepts** ([CopiedFileTooLargeException]); the caller trims first.
 *
 * No lock is held here: the caller orders its reads and writes (each store has one queue for them).
 */
internal class CopiedFile<T>(
    private val fileSystem: FileSystem,
    val path: String,
    private val maxBytes: Long,
    private val tag: String,
    private val decode: suspend (String) -> CopiedDecode<T>,
    private val encode: suspend (T) -> String,
) {
    init {
        require(maxBytes > 0) { "maxBytes must be positive" }
    }

    private val backupPath = "$path.backup"

    /** Set once a read succeeded: [write] needs it. */
    @Volatile private var readDone = false

    /** Reads the file; a failure means it could not be read now (try again), never that it is empty. */
    suspend fun read(): Result<CopiedRead<T>> = runSuspendCatchingPreservingCancellation {
        val primary = look(path)
        // A primary that reads is the answer, and the backup is not read (the old code's one read): the next write puts
        // the same content in it, whatever it holds.
        val answer = if (primary is Look.Decoded) CopiedRead.Read(primary.value, fromBackup = false) else withoutPrimary(primary)
        readDone = true
        answer
    }

    private suspend fun withoutPrimary(primary: Look<T>): CopiedRead<T> {
        val backup = look(backupPath)
        return if (primary is Look.Newer || backup is Look.Newer) {
            // A newer version's file: neither copy is used or written over.
            setAside(path, primary)
            setAside(backupPath, backup)
            CopiedRead.SetAside("written by a newer version")
        } else if (backup is Look.Decoded) {
            setAside(path, primary)
            Logger.w(tag, "Read ${path.substringAfterLast('/')} from its backup")
            CopiedRead.Read(backup.value, fromBackup = true)
        } else if (primary is Look.Absent && backup is Look.Absent) {
            CopiedRead.Missing
        } else {
            setAside(path, primary)
            setAside(backupPath, backup)
            CopiedRead.SetAside("neither copy could be read")
        }
    }

    /**
     * Writes [value] to both copies (backup first). Fails, writing nothing, before a read succeeded and when the encoded
     * value is over [maxBytes].
     */
    suspend fun write(value: T): Result<Unit> = runSuspendCatchingPreservingCancellation {
        check(readDone) { "${path.substringAfterLast('/')} is written only after a read succeeded" }
        val content = encode(value)
        val size = content.encodeToByteArray().size.toLong()
        if (size > maxBytes) throw CopiedFileTooLargeException(path, size, maxBytes)
        fileSystem.writeString(backupPath, content).getOrThrow()
        fileSystem.writeString(path, content).getOrThrow()
    }

    /** Whether [value] encodes within [maxBytes]: what a [write] of it would not refuse for its size. */
    suspend fun fits(value: T): Boolean = encode(value).encodeToByteArray().size.toLong() <= maxBytes

    private sealed interface Look<out T> {
        data object Absent : Look<Nothing>
        class Decoded<T>(val value: T) : Look<T>
        data object Damaged : Look<Nothing>
        data object Newer : Look<Nothing>
    }

    private suspend fun look(at: String): Look<T> {
        // "Not there" needs two answers: the look-up says no and the read finds no file. A look-up that says no while
        // the file is there (a blind provider, a fault) is read anyway; one that says no while the read fails otherwise
        // is not known, not missing (an empty jar written over the file used to follow).
        val listed = fileSystem.exists(at)
        val text = fileSystem.readStringWithin(at, maxBytes).getOrElse { failure ->
            if (!listed && failure.isNoFile()) return Look.Absent
            if (failure is ReadLimitExceededException) {
                Logger.w(tag, "${at.substringAfterLast('/')} is over $maxBytes bytes")
                return Look.Damaged
            }
            throw failure
        }
        return when (val decoded = decode(text)) {
            is CopiedDecode.Ok -> Look.Decoded(decoded.value)
            CopiedDecode.Bad -> Look.Damaged.also { Logger.w(tag, "${at.substringAfterLast('/')} cannot be decoded") }
            is CopiedDecode.Newer -> Look.Newer.also { Logger.w(tag, "${at.substringAfterLast('/')} is of version ${decoded.version}") }
        }
    }

    /** Copies a damaged (or newer) copy aside, then removes it; an absent or readable copy is left as it is. */
    private suspend fun setAside(at: String, look: Look<T>) {
        if (look is Look.Absent || look is Look.Decoded) return
        val aside = asidePaths(path).firstOrNull { !fileSystem.exists(it) }
            ?: error("${path.substringAfterLast('/')} has $MAX_SET_ASIDE copies set aside already; not setting another")
        fileSystem.linkOrCopy(at, aside).getOrThrow()
        fileSystem.delete(at).getOrThrow()
        Logger.w(tag, "Set ${at.substringAfterLast('/')} aside as ${aside.substringAfterLast('/')}")
    }

    private fun Throwable.isNoFile(): Boolean =
        generateSequence(this) { it.cause }.take(8).any { it is java.io.FileNotFoundException || it is java.nio.file.NoSuchFileException }

    companion object {
        /** Copies set aside per file at most; past it a read fails (nothing is written over). */
        const val MAX_SET_ASIDE = 4

        private fun asidePaths(path: String) = (1..MAX_SET_ASIDE).map { n -> if (n == 1) "$path.unreadable" else "$path.unreadable.$n" }

        /** Every file a [CopiedFile] at [path] can make: the two copies and the ones set aside (for a move of them all). */
        fun pathsOf(path: String): List<String> = listOf(path, "$path.backup") + asidePaths(path)
    }
}

/** How a copy's text decodes. */
internal sealed interface CopiedDecode<out T> {
    class Ok<T>(val value: T) : CopiedDecode<T>
    /** Not the file's form (damaged, cut short, another file). */
    data object Bad : CopiedDecode<Nothing>
    /** Written by a newer version than this one reads; kept, never written over. */
    class Newer(val version: Int) : CopiedDecode<Nothing>
}

/** What a [CopiedFile.read] found. */
internal sealed interface CopiedRead<out T> {
    /** Neither copy is there. */
    data object Missing : CopiedRead<Nothing>
    class Read<T>(val value: T, val fromBackup: Boolean) : CopiedRead<T>
    /**
     * Neither copy could be used; what was there is kept aside ([CopiedFile] docs). The caller starts from nothing, on the
     * safe side for what the file held (a deletion lost must not let a deleted row come back).
     */
    class SetAside(val reason: String) : CopiedRead<Nothing>
}

internal class CopiedFileTooLargeException(path: String, size: Long, limit: Long) :
    IllegalStateException("${path.substringAfterLast('/')} would be $size bytes, over the $limit a read accepts")
