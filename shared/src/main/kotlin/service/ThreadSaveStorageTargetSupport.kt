package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.repository.measureThreadSaveUtf8ByteLength
import com.valoser.futacha.shared.util. writeByteStreamReplacing
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.FileWriteSink
import com.valoser.futacha.shared.util.FilePresence
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.presence
import com.valoser.futacha.shared.util.replaceFile
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.writeNewInPlace
import kotlinx.coroutines.withTimeoutOrNull

internal data class ThreadSaveStorageTarget(
    val saveLocation: SaveLocation?,
    val baseDirectory: String,
    val storageId: String
) {
    val absoluteBaseDir: String = if (storageId.isBlank()) baseDirectory else "$baseDirectory/$storageId"

    fun relativeStoragePath(relativePath: String): String {
        return if (storageId.isBlank()) {
            relativePath
        } else if (relativePath.isBlank()) {
            storageId
        } else {
            "$storageId/$relativePath"
        }
    }

    fun absoluteStoragePath(relativePath: String): String {
        return if (relativePath.isBlank()) {
            absoluteBaseDir
        } else {
            "$absoluteBaseDir/$relativePath"
        }
    }
}

internal data class ThreadSaveBinaryWriteTarget(
    val saveLocation: SaveLocation?,
    val relativePath: String?,
    val absolutePath: String?
)

internal fun buildThreadSaveStorageTarget(
    saveLocation: SaveLocation?,
    baseDirectory: String,
    storageId: String
): ThreadSaveStorageTarget {
    return ThreadSaveStorageTarget(
        saveLocation = saveLocation,
        baseDirectory = baseDirectory,
        storageId = storageId
    )
}

internal suspend fun prepareThreadSaveStorageTarget(
    fileSystem: FileSystem,
    target: ThreadSaveStorageTarget,
    boardPath: String,
    clearExistingOutput: Boolean = true
) {
    if (target.saveLocation != null) {
        if (clearExistingOutput) {
            fileSystem.delete(target.saveLocation, target.storageId)
        }
        fileSystem.createDirectory(target.saveLocation, target.storageId).getOrThrow()
        val boardMediaPath = target.relativeStoragePath(boardPath)
        fileSystem.createDirectory(target.saveLocation, "$boardMediaPath/src").getOrThrow()
        fileSystem.createDirectory(target.saveLocation, "$boardMediaPath/thumb").getOrThrow()
        fileSystem.createDirectory(target.saveLocation, "$boardMediaPath/videos").getOrThrow()
        // Keep page-save thumbnails out of Android gallery scanners, as the
        // reference app does. Some document providers reject dot-files, so
        // this marker is best effort and must never abort the whole save.
        // In place: an empty marker, the same whole or cut.
        val _ = fileSystem.writeString(
            target.saveLocation,
            "$boardMediaPath/thumb/.nomedia",
            ""
        )
    } else {
        if (clearExistingOutput) {
            fileSystem.deleteRecursively(target.absoluteBaseDir)
        }
        fileSystem.createDirectory(target.baseDirectory).getOrThrow()
        fileSystem.createDirectory(target.absoluteBaseDir).getOrThrow()
        val boardMediaRoot = target.absoluteStoragePath(boardPath)
        fileSystem.createDirectory(boardMediaRoot).getOrThrow()
        fileSystem.createDirectory("$boardMediaRoot/src").getOrThrow()
        fileSystem.createDirectory("$boardMediaRoot/thumb").getOrThrow()
        fileSystem.createDirectory("$boardMediaRoot/videos").getOrThrow()
        // Best effort, as above.
        val _ = fileSystem.writeString("$boardMediaRoot/thumb/.nomedia", "")
    }
}

internal suspend fun writeThreadSaveTextFile(
    fileSystem: FileSystem,
    target: ThreadSaveStorageTarget,
    relativePath: String,
    content: String
): Long {
    if (target.saveLocation != null) {
        val path = target.relativeStoragePath(relativePath)
        // The earlier page or record of a thread saved again (a thread that may be gone by now) is kept until the new
        // one is whole.
        fileSystem.replaceFile(target.saveLocation, path, content).getOrThrow()
    } else {
        val absolutePath = target.absoluteStoragePath(relativePath)
        fileSystem.writeString(absolutePath, content).getOrThrow()
    }
    // Counted from the text: a look at the written file could fail, and told a save whose record was written as failed.
    return measureThreadSaveUtf8ByteLength(content)
}

internal suspend fun cleanupThreadSaveStorageTarget(
    fileSystem: FileSystem,
    target: ThreadSaveStorageTarget
) {
    if (target.saveLocation != null) {
        fileSystem.delete(target.saveLocation, target.storageId)
    } else {
        fileSystem.deleteRecursively(target.absoluteBaseDir)
    }
}

internal fun resolveThreadSaveBinaryWriteTarget(
    target: ThreadSaveStorageTarget,
    relativePath: String
): ThreadSaveBinaryWriteTarget {
    return if (target.saveLocation != null) {
        ThreadSaveBinaryWriteTarget(
            saveLocation = target.saveLocation,
            relativePath = target.relativeStoragePath(relativePath),
            absolutePath = null
        )
    } else {
        ThreadSaveBinaryWriteTarget(
            saveLocation = null,
            relativePath = null,
            absolutePath = target.absoluteStoragePath(relativePath)
        )
    }
}

/**
 * Writes [target]. With [replaceExisting] the bytes go beside the file that is there and are swapped in only once
 * whole (see [FileSystem.writeByteStreamReplacing]); returns the path relative to the location that was written, which
 * may differ where a location cannot swap in one step. Otherwise the file is written in place and null is returned.
 */
internal suspend fun writeThreadSaveBinaryStream(
    fileSystem: FileSystem,
    target: ThreadSaveBinaryWriteTarget,
    writeTimeoutMillis: Long,
    replaceExisting: Boolean = false,
    block: suspend (FileWriteSink) -> Unit
): String? {
    val boundedBlock: suspend (FileWriteSink) -> Unit = { output ->
        block(object : FileWriteSink {
            override suspend fun write(bytes: ByteArray, offset: Int, length: Int) {
                val completed = withTimeoutOrNull(writeTimeoutMillis) {
                    output.write(bytes, offset, length)
                    true
                } ?: false
                check(completed) { "Save aborted: timed out while writing media chunk" }
            }
        })
    }
    if (replaceExisting) {
        return when {
            target.saveLocation != null && target.relativePath != null ->
                fileSystem.writeByteStreamReplacing(target.saveLocation, target.relativePath, boundedBlock).getOrThrow()
            target.absolutePath != null -> {
                val folder = target.absolutePath.substringBeforeLast('/')
                fileSystem.writeByteStreamReplacing(SaveLocation.Path(folder), target.absolutePath.substringAfterLast('/'), boundedBlock)
                    .getOrThrow()
            }
            else -> error("No target path specified for media stream")
        }
    }
    when {
        // A new file under its own name, written in place (a rename each would scan a chosen folder once per file) and
        // recorded meanwhile, so a killed write is removed by the next start, never kept as a saved file.
        target.saveLocation != null && target.relativePath != null ->
            fileSystem.writeNewInPlace(target.saveLocation, target.relativePath, boundedBlock).getOrThrow()
        target.absolutePath != null ->
            fileSystem.writeNewInPlace(
                SaveLocation.Path(target.absolutePath.substringBeforeLast('/')),
                target.absolutePath.substringAfterLast('/'),
                boundedBlock,
            ).getOrThrow()
        else -> error("No target path specified for media stream")
    }
    return null
}

/**
 * Whether a file may be at [target] now: only one known not to be there is written in place; one there, or one a failed
 * lookup cannot rule out, is replaced beside it (the earlier file is never touched until the new one is whole). A failed
 * lookup used to count as "not there", and the write in place went over the file that was there.
 */
internal suspend fun threadSaveBinaryTargetExists(fileSystem: FileSystem, target: ThreadSaveBinaryWriteTarget): Boolean {
    val presence = when {
        target.saveLocation != null && target.relativePath != null -> fileSystem.presence(target.saveLocation, target.relativePath)
        target.absolutePath != null -> fileSystem.presence(target.absolutePath)
        else -> FilePresence.Missing
    }
    return presence != FilePresence.Missing
}
