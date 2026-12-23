@file:MustUseReturnValues

package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.util.FilePresence
import com.valoser.futacha.shared.util.presence
import com.valoser.futacha.shared.util.replaceFile
import com.valoser.futacha.shared.util.readBytesWithin
import com.valoser.futacha.shared.util.readStringWithin
import com.valoser.futacha.shared.util. writeByteStreamReplacing
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation

internal const val MAX_SAVED_THREAD_METADATA_BYTES = 8L * 1024L * 1024L
internal const val MAX_SAVED_THREAD_METADATA_POSTS = 10_000
private const val MAX_SAVED_THREAD_METADATA_FIELD_CHARS = 2 * 1024 * 1024
private const val MAX_SAVED_THREAD_METADATA_PATH_CHARS = 8_192

internal fun requireSavedThreadMetadataWithinLimits(metadata: SavedThreadMetadata): SavedThreadMetadata {
    require(metadata.posts.size <= MAX_SAVED_THREAD_METADATA_POSTS) {
        "Saved thread metadata contains too many posts"
    }
    require(metadata.totalSize >= 0L) { "Saved thread metadata has an invalid size" }
    require(metadata.threadId.length <= MAX_SAVED_THREAD_METADATA_PATH_CHARS)
    require(metadata.boardId.length <= MAX_SAVED_THREAD_METADATA_PATH_CHARS)
    require(metadata.storageId.orEmpty().length <= MAX_SAVED_THREAD_METADATA_PATH_CHARS)
    for (post in metadata.posts) {
        require(post.id.length <= MAX_SAVED_THREAD_METADATA_PATH_CHARS)
        require(post.messageHtml.length <= MAX_SAVED_THREAD_METADATA_FIELD_CHARS)
        require(post.localImagePath.orEmpty().length <= MAX_SAVED_THREAD_METADATA_PATH_CHARS)
        require(post.localVideoPath.orEmpty().length <= MAX_SAVED_THREAD_METADATA_PATH_CHARS)
        require(post.localThumbnailPath.orEmpty().length <= MAX_SAVED_THREAD_METADATA_PATH_CHARS)
        // What the page said of the post: bounded like its body, far past anything a page shows.
        for (text in listOf(post.posterId, post.mail, post.saidaneLabel, post.siteUuid)) {
            require(text.orEmpty().length <= MAX_SAVED_THREAD_METADATA_FIELD_CHARS)
        }
    }
    return metadata
}

internal fun SavedThreadRepository.buildStoragePath(relativePath: String): String {
    return if (relativePath.isBlank()) {
        baseDirectory
    } else {
        "$baseDirectory/$relativePath"
    }
}

/** A file of this repository as text, at most [maxBytes] of it (a larger one fails: taken for damaged). */
internal suspend fun SavedThreadRepository.readStringAtWithLimit(relativePath: String, maxBytes: Long): Result<String> =
    if (useSaveLocationApi) {
        // Written by writeByteStreamReplacing: a save cut short may have left it under its dated name.
        fileSystem.readStringWithin(resolvedSaveLocation, relativePath, maxBytes)
    } else {
        fileSystem.readStringWithin(buildStoragePath(relativePath), maxBytes)
    }

/** A file of this repository, at most [maxBytes] of it (a larger one fails). */
internal suspend fun SavedThreadRepository.readBytesAtWithLimit(relativePath: String, maxBytes: Long): Result<ByteArray> =
    if (useSaveLocationApi) {
        fileSystem.readBytesWithin(resolvedSaveLocation, relativePath, maxBytes)
    } else {
        fileSystem.readBytesWithin(buildStoragePath(relativePath), maxBytes)
    }

internal suspend fun SavedThreadRepository.getFileSizeAt(relativePath: String): Long {
    return if (useSaveLocationApi) {
        fileSystem.getFileSize(resolvedSaveLocation, relativePath)
    } else {
        fileSystem.getFileSize(buildStoragePath(relativePath))
    }
}

/** 12-S2: the file's last change time, or null where it is not known (a SaveLocation other than a path). */
internal suspend fun SavedThreadRepository.lastModifiedAt(relativePath: String): Long? =
    if (useSaveLocationApi) null else fileSystem.lastModifiedMillis(buildStoragePath(relativePath))

internal suspend fun SavedThreadRepository.existsAt(relativePath: String): Boolean {
    return if (useSaveLocationApi) {
        fileSystem.exists(resolvedSaveLocation, relativePath)
    } else {
        fileSystem.exists(buildStoragePath(relativePath))
    }
}

/** [existsAt] with a failed lookup kept apart from "not there". */
internal suspend fun SavedThreadRepository.presenceAt(relativePath: String): FilePresence =
    if (useSaveLocationApi) fileSystem.presence(resolvedSaveLocation, relativePath)
    else fileSystem.presence(buildStoragePath(relativePath))

/**
 * Whether [relativePath] is known not to be there, asked of the storage after something failed on it. It used to be read
 * from the text of the failure ("not found"), which another failure can carry too: a folder that was still there was
 * then taken for deleted, and an index that could not be read for one that was never written.
 */
internal suspend fun SavedThreadRepository.isKnownMissingAt(relativePath: String): Boolean =
    presenceAt(relativePath) == FilePresence.Missing

internal suspend fun SavedThreadRepository.listFilesAt(relativePath: String): List<String> {
    return if (useSaveLocationApi) {
        fileSystem.listFiles(resolvedSaveLocation, relativePath)
    } else {
        fileSystem.listFiles(buildStoragePath(relativePath))
    }
}

internal suspend fun SavedThreadRepository.writeStringAt(
    relativePath: String,
    content: String
): Result<Unit> {
    return if (useSaveLocationApi) {
        fileSystem.replaceFile(resolvedSaveLocation, relativePath, content)
    } else {
        fileSystem.writeString(buildStoragePath(relativePath), content)
    }
}

internal suspend fun SavedThreadRepository.writeBytesAt(
    relativePath: String,
    bytes: ByteArray
): Result<Unit> {
    return if (useSaveLocationApi) {
        fileSystem.replaceFile(resolvedSaveLocation, relativePath, bytes)
    } else {
        fileSystem.writeBytes(buildStoragePath(relativePath), bytes)
    }
}

/**
 * Deletes [relativePath] under the save root. A path with an empty, `.` or `..` segment is refused before anything is
 * touched: such a path names the root itself or a place outside it (an index entry named `.` once deleted the whole
 * auto-save folder).
 */
internal suspend fun SavedThreadRepository.deletePath(relativePath: String): Result<Unit> {
    if (relativePath.split('/').any { it.isBlank() || it == "." || it == ".." }) {
        return Result.failure(IllegalArgumentException("Refusing to delete '$relativePath': not a plain path under the save root"))
    }
    return if (useSaveLocationApi) {
        fileSystem.delete(resolvedSaveLocation, relativePath)
    } else {
        fileSystem.deleteRecursively(buildStoragePath(relativePath))
    }
}
