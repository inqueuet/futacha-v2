package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.FileWriteSink
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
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
    content: String,
    measureAbsolutePathSize: suspend (String) -> Long
): Long {
    return if (target.saveLocation != null) {
        val path = target.relativeStoragePath(relativePath)
        if (fileSystem.supportsAtomicReplace(target.saveLocation)) {
            // A folder of the device: written beside and swapped in.
            fileSystem.writeString(target.saveLocation, path, content).getOrThrow()
        } else {
            // A chosen folder writes in place, so a failed write cut the earlier page or record of a thread saved again
            // (a thread that may be gone by now). Written beside it and swapped in only once whole.
            val bytes = content.encodeToByteArray()
            val written = fileSystem.writeByteStreamReplacing(target.saveLocation, path) { sink -> sink.write(bytes, 0, bytes.size) }
                .getOrThrow()
            if (written != path) throw java.io.IOException("保存先のファイル名を変えられませんでした（$written に残しました）")
        }
        measureThreadSaveUtf8ByteLength(content)
    } else {
        val absolutePath = target.absoluteStoragePath(relativePath)
        fileSystem.writeString(absolutePath, content).getOrThrow()
        measureAbsolutePathSize(absolutePath)
    }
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
        target.saveLocation != null && target.relativePath != null ->
            fileSystem.writeByteStream(target.saveLocation, target.relativePath, boundedBlock).getOrThrow()
        target.absolutePath != null ->
            fileSystem.writeByteStream(target.absolutePath, boundedBlock).getOrThrow()
        else -> error("No target path specified for media stream")
    }
    return null
}

/** Whether a file is at [target] now (a lookup that fails counts as "not there": the write then goes in place). */
internal suspend fun threadSaveBinaryTargetExists(fileSystem: FileSystem, target: ThreadSaveBinaryWriteTarget): Boolean =
    runSuspendCatchingPreservingCancellation {
        when {
            target.saveLocation != null && target.relativePath != null -> fileSystem.exists(target.saveLocation, target.relativePath)
            target.absolutePath != null -> fileSystem.exists(target.absolutePath)
            else -> false
        }
    }.getOrDefault(false)

internal suspend fun cleanupThreadSaveBinaryWriteTarget(
    fileSystem: FileSystem,
    target: ThreadSaveBinaryWriteTarget
) {
    // Runs also when the save was cancelled (L72: the delete, which suspends, was itself cancelled and the partial
    // file stayed).
    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
        when {
            target.saveLocation != null && target.relativePath != null -> {
                fileSystem.delete(target.saveLocation, target.relativePath)
            }
            target.absolutePath != null -> {
                fileSystem.delete(target.absolutePath)
            }
        }
    }
}
