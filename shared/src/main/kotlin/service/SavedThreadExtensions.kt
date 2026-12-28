package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.site.isFutaboardUrl
import com.valoser.futacha.shared.model.ThumbnailSize
import com.valoser.futacha.shared.site.isAimogeNewsBoard
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.repository.buildThreadStorageId
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.parser.ThreadHtmlParserCore
import com.valoser.futacha.shared.parser.normalizeFutabaArchiveApuViewLabelHtml
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.PostAttachment
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.onto
import com.valoser.futacha.shared.model.ThreadPage

/**
 * A saved thread as a page. A file in a chosen folder (a tree) is found by asking its provider (`resolveSavedFile`, one
 * listing per folder inside a batch): a provider may give its documents ids that say nothing of their folder, so an id
 * is never built from the path. A file that is not there (or not found) leaves the post with its original address.
 */
suspend fun SavedThreadMetadata.toThreadPage(
    fileSystem: FileSystem,
    baseDirectory: String = AUTO_SAVE_DIRECTORY,
    baseSaveLocation: SaveLocation? = null
): ThreadPage = toThreadPageWithFiles(fileSystem, baseDirectory, baseSaveLocation).page

/** A saved page and, for each original address it has a saved file of, that file. */
internal class SavedThreadPageWithFiles(val page: ThreadPage, val savedFileByOriginalUrl: Map<String, String>)

internal suspend fun SavedThreadMetadata.toThreadPageWithFiles(
    fileSystem: FileSystem,
    baseDirectory: String = AUTO_SAVE_DIRECTORY,
    baseSaveLocation: SaveLocation? = null
): SavedThreadPageWithFiles {
    val storageFolder = storageId
        ?.takeIf { it.isNotBlank() }
        ?: buildThreadStorageId(boardId, threadId)
    val resolvedLocalBase by lazy {
        when (val location = baseSaveLocation) {
            null -> fileSystem.resolveAbsolutePath("$baseDirectory/$storageFolder").trimEnd('/')
            is SaveLocation.Path -> {
                val resolvedBase = fileSystem.resolveAbsolutePath(location.path).trimEnd('/')
                "$resolvedBase/$storageFolder"
            }
            is SaveLocation.TreeUri,
            is SaveLocation.Bookmark -> null
        }
    }
    fun normalized(relativePath: String?): String? = relativePath?.trim()?.takeIf { it.isNotBlank() }
    fun isAbsolute(path: String) = path.startsWith("content://") || path.startsWith("file://") || path.startsWith("/")
    val treeFiles: Map<String, String> = (baseSaveLocation as? SaveLocation.TreeUri)?.let { tree ->
        val wanted = posts.flatMap { post ->
            listOf(post.localImagePath, post.localVideoPath, post.localThumbnailPath) +
                post.extraAttachments.flatMap { listOf(it.localPath, it.localThumbnailPath) }
        }.mapNotNull(::normalized).filterNot(::isAbsolute).distinct()
        if (wanted.isEmpty()) emptyMap() else kotlinx.coroutines.withContext(fileSystem.saveBatchContext()) {
            wanted.mapNotNull { relative ->
                fileSystem.resolveSavedFile(tree, "$storageFolder/$relative")
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                    .getOrNull()?.let { relative to it }
            }.toMap()
        }
    } ?: emptyMap()
    fun resolveLocalPath(relativePath: String?): String? {
        val normalizedRelativePath = normalized(relativePath) ?: return null
        if (isAbsolute(normalizedRelativePath)) return normalizedRelativePath
        return when (baseSaveLocation) {
            null,
            is SaveLocation.Path -> "${requireNotNull(resolvedLocalBase)}/$normalizedRelativePath"
            is SaveLocation.TreeUri -> treeFiles[normalizedRelativePath]
            // An iOS bookmark has no Android path (the location is kept only so old data still reads).
            is SaveLocation.Bookmark -> null
        }
    }

    val isNews = isAimogeNewsBoard(boardUrl)
    val savedFiles = linkedMapOf<String, String>()
    fun remember(original: String?, local: String?) {
        if (original != null && local != null) savedFiles.putIfAbsent(original, local)
    }
    val convertedPosts = posts.map { savedPost ->
        val resolvedImagePath = resolveLocalPath(savedPost.localImagePath)
        val resolvedVideoPath = resolveLocalPath(savedPost.localVideoPath)
        val resolvedThumbnailPath = resolveLocalPath(savedPost.localThumbnailPath)
        remember(savedPost.originalImageUrl, resolvedImagePath)
        remember(savedPost.originalVideoUrl, resolvedVideoPath)
        remember(savedPost.originalThumbnailUrl, resolvedThumbnailPath)
        val primaryImage = resolvedImagePath ?: resolvedVideoPath ?: savedPost.originalImageUrl ?: savedPost.originalVideoUrl
        val primaryThumbnail = resolvedThumbnailPath
            ?: resolvedImagePath.takeIf { isNews && savedPost.originalImageUrl == savedPost.originalThumbnailUrl }
            ?: savedPost.originalThumbnailUrl
        // The 2nd and 3rd files: what plays or opens is the saved file or its original address, never the small
        // picture (a video's thumbnail opened as a still picture); the small picture is only the preview.
        val extras = savedPost.extraAttachments.map { extra ->
            val full = resolveLocalPath(extra.localPath)
            val thumbnail = resolveLocalPath(extra.localThumbnailPath)
            remember(extra.originalUrl, full)
            remember(extra.originalThumbnailUrl, thumbnail)
            extra.details.onto(PostAttachment(url = full ?: extra.originalUrl, thumbnailUrl = thumbnail ?: extra.originalThumbnailUrl))
        }
        val primaryAttachment = (primaryImage ?: primaryThumbnail)?.let {
            savedPost.firstAttachmentDetails.onto(PostAttachment(url = it, thumbnailUrl = primaryThumbnail))
        }
        // A save from before the first file's address was kept may have lost it: the saved 2nd and 3rd still show.
        val attachments = when {
            extras.isEmpty() -> emptyList()
            primaryAttachment == null -> extras
            else -> listOf(primaryAttachment) + extras
        }
        val thumbnailSize = ThumbnailSize.ofKept(
            savedPost.originalThumbnailUrl?.let(::isFutaboardUrl) == true, savedPost.thumbnailWidth, savedPost.thumbnailHeight
        )
        val shownFirst = primaryAttachment ?: extras.firstOrNull()
        Post(
            id = savedPost.id,
            order = savedPost.order,
            author = savedPost.author,
            subject = savedPost.subject,
            timestamp = savedPost.timestamp,
            posterId = savedPost.posterId,
            messageHtml = normalizeFutabaArchiveApuViewLabelHtml(savedPost.messageHtml),
            imageUrl = primaryImage ?: extras.firstOrNull()?.url,
            thumbnailUrl = primaryThumbnail ?: shownFirst?.thumbnailUrl,
            saidaneLabel = savedPost.saidaneLabel,
            isDeleted = savedPost.isDeleted,
            isIsolated = savedPost.isIsolated,
            referencedCount = 0,
            quoteReferences = emptyList(),
            mail = savedPost.mail,
            thumbnailWidth = thumbnailSize?.width,
            thumbnailHeight = thumbnailSize?.height,
            imageFileSizeBytes = savedPost.imageFileSizeBytes,
            attachments = attachments,
            siteUuid = savedPost.siteUuid,
            displayNumber = savedPost.displayNumber
        )
    }
    val postsWithReferences = ThreadHtmlParserCore.rebuildReferences(convertedPosts)

    return SavedThreadPageWithFiles(
        page = ThreadPage(
            threadId = threadId,
            boardTitle = boardName,
            expiresAtLabel = expiresAtLabel,
            deletedNotice = null,
            posts = postsWithReferences,
            isTruncated = isTruncated,
            truncationReason = truncationReason
        ),
        savedFileByOriginalUrl = savedFiles
    )
}
