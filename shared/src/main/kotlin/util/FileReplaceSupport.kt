package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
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
 * Others (SAF) write the new file under a timestamped alternate name, remove
 * the old file only afterwards and then try to take over the normal name. A
 * failure or cancellation at any point leaves either the old file or the
 * complete new one. Returns the relative path that holds the new content.
 */
internal suspend fun FileSystem.writeByteStreamReplacingImpl(
    base: SaveLocation,
    relativePath: String,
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
            replaceAtomically(base, temp, relativePath).getOrThrow()
        } catch (failure: Throwable) {
            withContext(NonCancellable) { delete(base, temp) }
            throw failure
        }
        relativePath
    } else {
        // Under a dated name, written so that it never goes over a file that is there (a lookup that wrongly said
        // "free" used to let a failed write remove that file; see writeNewFile).
        // Counted, so the copy below can tell a whole copy from one a provider ended early.
        var writtenBytes = 0L
        val alternate = writeNewAlternateSavedFile(base, relativePath) { sink ->
            block(object : FileWriteSink {
                override suspend fun write(bytes: ByteArray, offset: Int, length: Int) {
                    sink.write(bytes, offset, length)
                    writtenBytes += length
                }
            })
        }
        // The new file is complete; only now may the previous one go away.
        if (exists(base, relativePath)) {
            val removed = delete(base, relativePath)
            if (removed.isFailure || exists(base, relativePath)) {
                Logger.w(
                    "FileReplace",
                    "Kept the previous $relativePath because it could not be removed; saved as $alternate " +
                        "(${removed.exceptionOrNull()?.message})"
                )
                return@runSuspendCatchingPreservingCancellation alternate
            }
        }
        renameIfAbsent(base, alternate, relativePath).getOrNull()
            ?: copyIntoTheNameOrKeep(base, alternate, relativePath, writtenBytes)
    }
}

/**
 * The provider would not rename: the whole new file is copied into [relativePath] (whose earlier file is gone by now),
 * so readers that look for that name still find it, and the dated copy is removed. The copy counts as whole only when it
 * holds [expectedBytes] (a read the provider ends early is not taken for the end of the file). When it fails or is
 * cancelled, the cut file this copy wrote is removed and the whole new file stays under [alternate], which is returned
 * (a cancellation goes on after the clean-up).
 */
private suspend fun FileSystem.copyIntoTheNameOrKeep(
    base: SaveLocation,
    alternate: String,
    relativePath: String,
    expectedBytes: Long,
): String {
    var startedWriting = false
    try {
        var copiedBytes = 0L
        readByteStream(base, alternate) { source ->
            // Set before the write is opened: a provider makes the file when it opens it, before any byte is written.
            startedWriting = true
            writeByteStream(base, relativePath) { sink ->
                val buffer = ByteArray(COPY_INTO_NAME_BUFFER_BYTES)
                while (true) {
                    val count = readWaitingThroughEmptyReads { source.read(buffer, 0, buffer.size) }
                    if (count < 0) break
                    sink.write(buffer, 0, count)
                    copiedBytes += count
                }
            }.getOrThrow()
        }.getOrThrow()
        if (copiedBytes != expectedBytes) {
            throw java.io.IOException("Copied $copiedBytes of $expectedBytes bytes into $relativePath")
        }
        val size = runSuspendCatchingPreservingCancellation { getFileSize(base, relativePath) }.getOrNull()
        if (size != null && size >= 0L && size != expectedBytes) {
            throw java.io.IOException("$relativePath holds $size of $expectedBytes bytes after the copy")
        }
    } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // cleaned up for every cause, then decided below
        if (startedWriting) withContext(NonCancellable) { delete(base, relativePath) }
        if (failure is kotlinx.coroutines.CancellationException || failure is Error) throw failure
        Logger.w("FileReplace", "Kept the new file as $alternate: ${failure.message}")
        return alternate
    }
    withContext(NonCancellable) {
        delete(base, alternate).onFailure { Logger.w("FileReplace", "Could not remove the copied $alternate: ${it.message}") }
    }
    return relativePath
}

private const val COPY_INTO_NAME_BUFFER_BYTES = 64 * 1024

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
    val stale = runSuspendCatchingPreservingCancellation { listFiles(base, parent) }.getOrNull().orEmpty()
        .map { it.trim().trimEnd('/').substringAfterLast('/') }
        .filter { isStalePartialFile(it, fileName, nowEpochMillis) }
        .take(16)
    stale.forEach { name -> delete(base, siblingSavedFilePath(relativePath, name)) }
}

internal fun siblingSavedFilePath(relativePath: String, fileName: String): String {
    val parent = relativePath.substringBeforeLast('/', missingDelimiterValue = "")
    return if (parent.isEmpty()) fileName else "$parent/$fileName"
}

/**
 * `thread_media.zip` written as a new file named `thread_media-20260924-112233.zip`, with a counter if taken (where the
 * storage cannot rename, `thread_media-20260924-112233-w<random>.zip`). Never over a file that is there.
 */
private suspend fun FileSystem.writeNewAlternateSavedFile(
    base: SaveLocation,
    relativePath: String,
    block: suspend (FileWriteSink) -> Unit,
): String {
    val fileName = relativePath.substringAfterLast('/')
    val dot = fileName.lastIndexOf('.').takeIf { it > 0 }
    val stem = if (dot == null) fileName else fileName.substring(0, dot)
    val extension = if (dot == null) "" else fileName.substring(dot + 1)
    val dotExtension = if (dot == null) "" else ".$extension"
    val stamped = "$stem-${formatAlternateSavedFileStamp(Clock.System.now().toEpochMilliseconds())}"
    val names = (1..ALTERNATE_SAVED_FILE_NAME_TRIES).map { if (it == 1) "$stamped$dotExtension" else "$stamped-$it$dotExtension" }
    return writeNewFile(base, relativePath.substringBeforeLast('/', missingDelimiterValue = ""), stamped, extension, names, block)
}

private const val ALTERNATE_SAVED_FILE_NAME_TRIES = 50

internal fun formatAlternateSavedFileStamp(epochMillis: Long): String {
    val time = kotlin.time.Instant.fromEpochMilliseconds(epochMillis)
        .toLocalDateTime(TimeZone.currentSystemDefault())
    fun two(value: Int) = value.toString().padStart(2, '0')
    return "${time.year}${two(time.month.ordinal + 1)}${two(time.day)}-" +
        "${two(time.hour)}${two(time.minute)}${two(time.second)}"
}
