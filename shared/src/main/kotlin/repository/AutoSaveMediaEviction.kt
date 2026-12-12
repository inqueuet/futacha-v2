package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.util.FileSystem
import java.util.Collections
import java.util.WeakHashMap
import com.valoser.futacha.shared.repository.autoSaveRetentionKey

/** R-2b: the folders of a save the size limit may remove alone for a thread in the history (`thumb/` stays, it is small). */
internal val EVICTABLE_SAVED_MEDIA_FOLDERS = setOf("src", "videos")

/** A saved file under `<board>/src/` or `<board>/videos/` of a save. */
internal fun isEvictableSavedMediaPath(relativePath: String?): Boolean {
    val path = relativePath?.trim()?.takeIf { it.isNotBlank() } ?: return false
    if (path.startsWith("content://") || path.startsWith("file://") || path.startsWith("/")) return false
    if (path.split('/').any { it == ".." }) return false
    val folder = path.substringBeforeLast('/', "").substringAfterLast('/')
    return folder in EVICTABLE_SAVED_MEDIA_FOLDERS
}

/** The bytes of [files] (relative path to size) that are pictures or videos, each file once. */
internal fun evictableSavedMediaBytes(files: Collection<Pair<String, Long>>): Long =
    files.filter { isEvictableSavedMediaPath(it.first) }
        .distinctBy { it.first }
        .fold(0L) { total, (_, size) -> (total + size.coerceAtLeast(0L)).coerceAtLeast(total) }

/**
 * [metadata] with no picture or video in the save: the posts point at their original URLs again, so a saved
 * thread whose media were removed shows them from the network (or as a picture that cannot be read without one).
 * Also returns the folders those files were in, relative to the save.
 */
internal fun withoutEvictableSavedMedia(metadata: SavedThreadMetadata): Pair<SavedThreadMetadata, Set<String>> {
    val folders = linkedSetOf<String>()
    fun drop(path: String?): String? {
        if (path == null || !isEvictableSavedMediaPath(path)) return path
        folders += path.trim().substringBeforeLast('/')
        return null
    }
    val posts = metadata.posts.map { post ->
        post.copy(
            localImagePath = drop(post.localImagePath),
            localVideoPath = drop(post.localVideoPath),
            extraAttachments = post.extraAttachments.map { it.copy(localPath = drop(it.localPath)) }
        )
    }
    return metadata.copy(posts = posts) to folders
}

/** The row once its pictures and videos are removed: only the text (and the small thumbnails) is counted. */
internal fun SavedThread.withMediaEvicted(): SavedThread {
    val media = (mediaSize ?: 0L).coerceIn(0L, totalSize.coerceAtLeast(0L))
    return copy(
        totalSize = totalSize - media,
        mediaSize = 0L,
        mediaEvicted = true,
        // An あいもげ news thread's list picture can be its original image.
        thumbnailPath = thumbnailPath.takeUnless { isEvictableSavedMediaPath(it) }
    )
}

/**
 * R-2b: the threads in the history, as [autoSaveRetentionKey]s, per file system (the history and the auto-saves share
 * it). Published by the history store each time it reads or writes the history; the auto-save size limit keeps their
 * text. Unknown (the history not read yet in this process) means none is kept, as before.
 */
internal object AutoSaveHistoryRegistry {
    private val identities = Collections.synchronizedMap(WeakHashMap<FileSystem, Set<String>>())

    fun publish(fileSystem: FileSystem, history: List<ThreadHistoryEntry>?) {
        if (history == null) return
        identities[fileSystem] = history.mapTo(HashSet(history.size)) { autoSaveRetentionKey(it.threadId, it.boardId) }
    }

    fun identities(fileSystem: FileSystem): Set<String> = identities[fileSystem].orEmpty()
}
