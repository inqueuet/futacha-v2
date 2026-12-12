package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.random.Random

/**
 * Writes a new file without ever replacing or removing one that is there: the shared way to save under a name that
 * may be taken (an earlier save of the same thing, a file taken in from outside).
 *
 * The bytes go under a name of this write's own first ([directory]/`<ownStem>-w<random>.<extension>`), which no
 * earlier file can hold, whatever a lookup said. Once whole, the file is renamed to the first of [names] that is free
 * at that moment: the rename itself refuses a name that is taken ([FileSystem.renameIfAbsent]), so a lookup that
 * wrongly answers "free" cannot cost a file. The lookup is only a hint to skip names that are taken. After a few names
 * the lookup called free and the rename still refused (the storage may not rename at all), or a rename that fails,
 * the file keeps its own name: it is whole, so the save is not failed for its name. When the write fails, only the
 * file this call wrote is removed. Returns the relative path. [directory] may be "" (the location itself);
 * [extension] may be "" (no extension).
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
    val own = pathOf("$ownStem-w${Random.nextLong().toULong().toString(36)}$dotExtension")
    try {
        writeByteStream(base, own, block).getOrThrow()
    } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // any failure, cancellation too, removes the own file
        try {
            withContext(NonCancellable) { delete(base, own).getOrThrow() }
        } catch (@Suppress("TooGenericExceptionCaught") cleanup: Throwable) { // kept with the failure, never instead of it
            failure.addSuppressed(cleanup)
        }
        throw failure
    }
    var refused = 0
    for (name in names) {
        val target = pathOf(name)
        val takenAsFarAsKnown = try {
            exists(base, target)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") _: Exception) { // unknown: the rename decides
            false
        }
        if (takenAsFarAsKnown) continue
        val renamed = renameIfAbsent(base, own, target).getOrElse { error ->
            Logger.w("NewFileWriter", "Kept the saved file under its own name: ${error.message}")
            return own
        }
        if (renamed != null) return renamed
        if (++refused >= NEW_FILE_RENAME_REFUSALS) break
    }
    return own
}

/** Names called free that the rename refused before the file keeps its own name (a storage that cannot rename). */
private const val NEW_FILE_RENAME_REFUSALS = 3
