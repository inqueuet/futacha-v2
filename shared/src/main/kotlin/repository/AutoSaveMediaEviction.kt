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

/** The threads in the history, for the auto-save size limit: which ones, or that it is not known. */
internal sealed interface AutoSaveHistory {
    /** As [autoSaveRetentionKey]s. */
    data class Known(val identities: Set<String>) : AutoSaveHistory

    /** Not read yet in this process, or read with entries missing. Not an empty history: every save may be in it. */
    data object Unknown : AutoSaveHistory
}

/**
 * R-2b: the history per file system (the history and the auto-saves share it). Published by the history store each time
 * it reads or writes the history, with whether every entry of it was read; the auto-save size limit keeps the text of
 * the threads in it. Unknown was taken for "none is in the history", and the text of threads in it was removed for size.
 */
internal object AutoSaveHistoryRegistry {
    private val histories = Collections.synchronizedMap(WeakHashMap<FileSystem, AutoSaveHistory>())

    /** [history] null: nothing new is known. [everyEntryRead] false: entries are kept on disk that could not be read. */
    fun publish(fileSystem: FileSystem, history: List<ThreadHistoryEntry>?, everyEntryRead: Boolean) {
        if (history == null) return
        histories[fileSystem] = if (everyEntryRead) {
            AutoSaveHistory.Known(history.mapTo(HashSet(history.size)) { autoSaveRetentionKey(it.threadId, it.boardId) })
        } else {
            AutoSaveHistory.Unknown
        }
    }

    fun historyOf(fileSystem: FileSystem): AutoSaveHistory = histories[fileSystem] ?: AutoSaveHistory.Unknown
}
