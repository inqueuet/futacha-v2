package com.valoser.futacha.shared.service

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
import com.valoser.futacha.shared.model.ThreadPage

fun SavedThreadMetadata.toThreadPage(
    fileSystem: FileSystem,
    baseDirectory: String = AUTO_SAVE_DIRECTORY,
    baseSaveLocation: SaveLocation? = null
): ThreadPage {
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
    fun resolveLocalPath(relativePath: String?): String? {
        val normalizedRelativePath = relativePath
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: return null

        if (
            normalizedRelativePath.startsWith("content://") ||
            normalizedRelativePath.startsWith("file://") ||
            normalizedRelativePath.startsWith("/")
        ) {
            return normalizedRelativePath
        }

        return when (val location = baseSaveLocation) {
            null,
            is SaveLocation.Path -> "${requireNotNull(resolvedLocalBase)}/$normalizedRelativePath"
            is SaveLocation.TreeUri -> buildDocumentUriFromTree(
                treeUri = location.uri,
                storageFolder = storageFolder,
                relativePath = normalizedRelativePath
            )
            // An iOS bookmark has no Android path (the location is kept only so old data still reads).
            is SaveLocation.Bookmark -> return null
        }
    }

    val isNews = isAimogeNewsBoard(boardUrl)
    // A save with no picture or video file at all: its media were removed for size (R-2b), and every post shows its
    // media from the original URL. The second and third attachments too (Phase 11 audit): they used to fall back to
    // their small local thumbnail as if it were the picture, and a video became a still image.
    val hasNoLocalMedia = posts.none { post ->
        post.localImagePath != null || post.localVideoPath != null || post.extraAttachments.any { it.localPath != null }
    }
    val convertedPosts = posts.map { savedPost ->
        val resolvedImagePath = resolveLocalPath(savedPost.localImagePath)
        val resolvedVideoPath = resolveLocalPath(savedPost.localVideoPath)
        val resolvedThumbnailPath = resolveLocalPath(savedPost.localThumbnailPath)
        val primaryImage = resolvedImagePath ?: resolvedVideoPath ?: savedPost.originalImageUrl ?: savedPost.originalVideoUrl
        val primaryThumbnail = resolvedThumbnailPath
            ?: resolvedImagePath.takeIf { isNews && savedPost.originalImageUrl == savedPost.originalThumbnailUrl }
            ?: savedPost.originalThumbnailUrl
        val primaryAttachment = primaryImage ?: primaryThumbnail
        val attachments = if (savedPost.extraAttachments.isEmpty() || primaryAttachment == null) emptyList() else {
            listOf(PostAttachment(url = primaryAttachment, thumbnailUrl = primaryThumbnail)) +
                savedPost.extraAttachments.map { extra ->
                    PostAttachment(
                        url = resolveLocalPath(extra.localPath)
                            ?: resolveLocalPath(extra.localThumbnailPath).takeUnless { hasNoLocalMedia }
                            ?: extra.originalUrl,
                        thumbnailUrl = resolveLocalPath(extra.localThumbnailPath) ?: extra.originalThumbnailUrl
                    )
                }
        }
        Post(
            id = savedPost.id,
            order = savedPost.order,
            author = savedPost.author,
            subject = savedPost.subject,
            timestamp = savedPost.timestamp,
            posterId = null,
            messageHtml = normalizeFutabaArchiveApuViewLabelHtml(savedPost.messageHtml),
            imageUrl = resolvedImagePath
                ?: resolvedVideoPath
                ?: savedPost.originalImageUrl
                ?: savedPost.originalVideoUrl,
            thumbnailUrl = primaryThumbnail,
            saidaneLabel = null,
            isDeleted = false,
            referencedCount = 0,
            quoteReferences = emptyList(),
            attachments = attachments
        )
    }
    val postsWithReferences = ThreadHtmlParserCore.rebuildReferences(convertedPosts)

    return ThreadPage(
        threadId = threadId,
        boardTitle = boardName,
        expiresAtLabel = expiresAtLabel,
        deletedNotice = null,
        posts = postsWithReferences,
        isTruncated = isTruncated,
        truncationReason = truncationReason
    )
}

private fun buildDocumentUriFromTree(
    treeUri: String,
    storageFolder: String,
    relativePath: String
): String? {
    if (!treeUri.startsWith("content://")) return null
    val sanitizedTreeUri = treeUri.substringBefore('?').substringBefore('#').trimEnd('/')
    val treeMarker = "/tree/"
    val treeMarkerIndex = sanitizedTreeUri.indexOf(treeMarker)
    if (treeMarkerIndex == -1) return null
    val authorityPrefix = sanitizedTreeUri.substring(0, treeMarkerIndex)
    val treeId = sanitizedTreeUri
        .substring(treeMarkerIndex + treeMarker.length)
        .substringBefore('/')
        .takeIf { it.isNotBlank() }
        ?: return null

    val encodedSuffix = buildSafDocIdSuffix(storageFolder, relativePath)
    val fullDocId = if (encodedSuffix.isBlank()) {
        treeId
    } else {
        "$treeId%2F$encodedSuffix"
    }
    return "$authorityPrefix/tree/$treeId/document/$fullDocId"
}

private fun buildSafDocIdSuffix(storageFolder: String, relativePath: String): String {
    val normalizedSegments = "$storageFolder/$relativePath"
        .split('/')
        .map { it.trim() }
        .filter { it.isNotBlank() }
    if (normalizedSegments.isEmpty()) return ""
    return normalizedSegments.joinToString("%2F") { encodeSafDocIdSegment(it) }
}

private fun encodeSafDocIdSegment(value: String): String {
    return value
        .replace("%", "%25")
        .replace("/", "%2F")
        .replace(" ", "%20")
}
