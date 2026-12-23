@file:MustUseReturnValues

package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.FileType
import com.valoser.futacha.shared.model.SavedAttachment
import com.valoser.futacha.shared.model.SavedPost
import com.valoser.futacha.shared.util.savedFullFileKind

/** Nothing was written: what the earlier save holds could not be read or taken over, and the new one would replace it. */
internal class EarlierSaveKeptException(message: String, cause: Throwable) : java.io.IOException(message, cause)

/** Whether a file an earlier save names can be named by the new record too. */
internal sealed interface EarlierFile {
    /** In the new save's folder (or just taken over into it), with its size, 0 when that is not known. */
    data class Held(val byteSize: Long) : EarlierFile

    /** Known to be gone (removed to make room, or by the person): the new record does not name it. */
    data object Gone : EarlierFile
}

/** The posts of a record, with the files of an earlier save it goes on naming. */
internal class CarriedPosts(
    val posts: List<SavedPost>,
    /** The files named only thanks to the earlier save, each once. */
    val carriedFiles: List<ThreadSaveLocalFileInfo>
)

/**
 * The posts of a new record that takes the place of [earlierPosts]' record: a file the earlier save holds and the new
 * one did not fetch stays named.
 *
 * A save may ask for less than the earlier one ("HTML only" after everything, thumbnails only on a metered network), or
 * fail to fetch what is gone from the server since. Its record used to name only what it fetched, so the earlier
 * pictures were on the disk with nothing naming them, or went with the folder the new save replaced.
 *
 * [earlierPosts] may hold a post more than once (the save's own earlier record, then the one it is seeded from): the
 * first that has a file wins. With [keepPostsNotOnThePage] (a page cut short) the posts only the earlier save has stay
 * too, in the order of their numbers. [fileOf] says whether the earlier file is there, and may throw when that cannot
 * be known: the save then fails with the earlier one in place.
 */
internal suspend fun carryEarlierSave(
    posts: List<SavedPost>,
    earlierPosts: List<SavedPost>,
    keepPostsNotOnThePage: Boolean,
    fileOf: suspend (relativePath: String) -> EarlierFile
): CarriedPosts {
    if (earlierPosts.isEmpty()) return CarriedPosts(posts, emptyList())
    val carried = linkedMapOf<String, ThreadSaveLocalFileInfo>()
    val named = posts.flatMapTo(HashSet()) { it.savedFilePaths() }

    suspend fun held(path: String?, type: FileType): String? {
        val relativePath = path?.takeIf { it.isNotBlank() } ?: return null
        if (relativePath in named || relativePath in carried) return relativePath
        return when (val file = fileOf(relativePath)) {
            is EarlierFile.Held -> relativePath.also { carried[it] = ThreadSaveLocalFileInfo(it, type, file.byteSize) }
            EarlierFile.Gone -> null
        }
    }

    suspend fun SavedAttachment.withFilesOf(earlier: SavedAttachment): SavedAttachment = copy(
        localPath = localPath ?: held(earlier.localPath, savedFullFileKind(earlier.originalUrl)),
        localThumbnailPath = localThumbnailPath ?: held(earlier.localThumbnailPath, FileType.THUMBNAIL),
        originalThumbnailUrl = originalThumbnailUrl ?: earlier.originalThumbnailUrl,
        details = details ?: earlier.details
    )

    suspend fun SavedPost.withFilesOf(earlier: SavedPost): SavedPost {
        var post = this
        val full = originalImageUrl ?: originalVideoUrl
        val earlierFull = earlier.originalImageUrl ?: earlier.originalVideoUrl
        // Another file at the same post now: the earlier one is not this post's picture any more.
        if (localImagePath == null && localVideoPath == null && (full == null || full == earlierFull)) {
            val image = held(earlier.localImagePath, FileType.FULL_IMAGE)
            val video = held(earlier.localVideoPath, FileType.VIDEO)
            if (image != null || video != null) post = post.copy(
                originalImageUrl = earlier.originalImageUrl, localImagePath = image,
                originalVideoUrl = earlier.originalVideoUrl, localVideoPath = video,
                downloadSuccess = true
            )
        }
        if (localThumbnailPath == null && (originalThumbnailUrl == null || originalThumbnailUrl == earlier.originalThumbnailUrl)) {
            held(earlier.localThumbnailPath, FileType.THUMBNAIL)?.let {
                post = post.copy(originalThumbnailUrl = earlier.originalThumbnailUrl, localThumbnailPath = it)
            }
        }
        val earlierExtras = earlier.extraAttachments.associateBy { it.originalUrl }
        val extras = if (extraAttachments.isEmpty()) {
            // None asked for: the earlier ones that hold a file stay.
            earlier.extraAttachments
                .map { it.copy(localPath = null, localThumbnailPath = null).withFilesOf(it) }
                .filter { it.localPath != null || it.localThumbnailPath != null }
        } else {
            extraAttachments.map { now -> earlierExtras[now.originalUrl]?.let { now.withFilesOf(it) } ?: now }
        }
        return post.copy(
            extraAttachments = extras,
            firstAttachmentDetails = post.firstAttachmentDetails ?: earlier.firstAttachmentDetails
        )
    }

    val earlierById = earlierPosts.groupBy { it.id }
    val onThePage = posts.map { post -> earlierById[post.id].orEmpty().fold(post) { now, earlier -> now.withFilesOf(earlier) } }
    if (!keepPostsNotOnThePage) return CarriedPosts(onThePage, carried.values.toList())
    val ids = posts.mapTo(HashSet()) { it.id }
    val missing = earlierPosts.filter { it.id !in ids }.distinctBy { it.id }
        .map { it.copy(localImagePath = null, localVideoPath = null, localThumbnailPath = null, extraAttachments = emptyList()).withFilesOf(it) }
    return CarriedPosts(inPostOrder(onThePage + missing), carried.values.toList())
}

/** By number when every post has one (a thread lists its posts so); otherwise as given, the page's posts first. */
private fun inPostOrder(posts: List<SavedPost>): List<SavedPost> {
    val numbers = posts.map { it.id.toLongOrNull() ?: return posts }
    return posts.indices.sortedBy { numbers[it] }.map { posts[it] }
}

/** Every file a post of a record names, relative to the save's folder. */
internal fun SavedPost.savedFilePaths(): List<String> =
    (listOf(localImagePath, localVideoPath, localThumbnailPath) +
        extraAttachments.flatMap { listOf(it.localPath, it.localThumbnailPath) })
        .filterNotNull().filter { it.isNotBlank() }
