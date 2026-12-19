package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.FileType
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.PostAttachment
import com.valoser.futacha.shared.model.SavedAttachment
import com.valoser.futacha.shared.model.SavedPost
import com.valoser.futacha.shared.model.savedDetails

internal data class ThreadSaveResolvedPostMedia(
    val originalImageUrl: String?,
    val localImagePath: String?,
    val originalVideoUrl: String?,
    val localVideoPath: String?,
    val originalThumbnailUrl: String?,
    val localThumbnailPath: String?
)

internal fun resolveThreadSavePostMedia(
    post: Post,
    mediaKeyToFileInfoMap: Map<String, ThreadSaveLocalFileInfo>
): ThreadSaveResolvedPostMedia {
    val imageFileInfo = post.imageUrl?.let {
        mediaKeyToFileInfoMap[buildThreadSaveMediaDownloadKey(it, ThreadSaveMediaRequestType.FULL_IMAGE)]
    }
    val thumbnailFileInfo = post.thumbnailUrl?.let {
        mediaKeyToFileInfoMap[buildThreadSaveMediaDownloadKey(it, ThreadSaveMediaRequestType.THUMBNAIL)]
    }
    // The original address stays whatever the download did (failed, timed out, not wanted): only the file decides the
    // local path. Without a file, the address's own extension tells a video from a picture, as the save does.
    val fullKind = imageFileInfo?.fileType ?: post.imageUrl?.let(::threadSaveFullMediaKind)
    return ThreadSaveResolvedPostMedia(
        originalImageUrl = post.imageUrl?.takeIf { fullKind == FileType.FULL_IMAGE },
        localImagePath = imageFileInfo
            ?.takeIf { it.fileType == FileType.FULL_IMAGE }
            ?.relativePath,
        originalVideoUrl = post.imageUrl?.takeIf { fullKind == FileType.VIDEO },
        localVideoPath = imageFileInfo
            ?.takeIf { it.fileType == FileType.VIDEO }
            ?.relativePath,
        originalThumbnailUrl = post.thumbnailUrl,
        localThumbnailPath = thumbnailFileInfo?.relativePath
    )
}

internal fun buildThreadSaveSavedPost(
    post: Post,
    resolvedMedia: ThreadSaveResolvedPostMedia,
    urlToPathMap: Map<String, String>,
    mediaKeyToFileInfoMap: Map<String, ThreadSaveLocalFileInfo> = emptyMap()
): SavedPost {
    return SavedPost(
        id = post.id,
        order = post.order,
        author = post.author,
        subject = post.subject,
        timestamp = post.timestamp,
        messageHtml = convertSavedThreadHtmlPaths(post.messageHtml, urlToPathMap),
        originalImageUrl = resolvedMedia.originalImageUrl,
        localImagePath = resolvedMedia.localImagePath,
        originalVideoUrl = resolvedMedia.originalVideoUrl,
        localVideoPath = resolvedMedia.localVideoPath,
        originalThumbnailUrl = resolvedMedia.originalThumbnailUrl,
        localThumbnailPath = resolvedMedia.localThumbnailPath,
        downloadSuccess = resolveThreadSavedPostDownloadSuccess(
            originalImageUrl = post.imageUrl,
            localImagePath = resolvedMedia.localImagePath,
            localVideoPath = resolvedMedia.localVideoPath
        ),
        extraAttachments = threadSaveExtraAttachments(post).map { attachment ->
            SavedAttachment(
                originalUrl = attachment.url,
                localPath = mediaKeyToFileInfoMap[buildThreadSaveMediaDownloadKey(attachment.url, ThreadSaveMediaRequestType.FULL_IMAGE)]?.relativePath,
                originalThumbnailUrl = attachment.thumbnailUrl,
                localThumbnailPath = attachment.thumbnailUrl?.let {
                    mediaKeyToFileInfoMap[buildThreadSaveMediaDownloadKey(it, ThreadSaveMediaRequestType.THUMBNAIL)]?.relativePath
                },
                details = attachment.savedDetails()
            )
        },
        posterId = post.posterId,
        isDeleted = post.isDeleted,
        isIsolated = post.isIsolated,
        mail = post.mail,
        saidaneLabel = post.saidaneLabel,
        thumbnailWidth = post.thumbnailWidth,
        thumbnailHeight = post.thumbnailHeight,
        imageFileSizeBytes = post.imageFileSizeBytes,
        siteUuid = post.siteUuid,
        displayNumber = post.displayNumber,
        firstAttachmentDetails = post.attachments.firstOrNull()?.savedDetails()
    )
}

/** A full file's kind from its address alone (a download that did not happen has no file to tell). */
internal fun threadSaveFullMediaKind(url: String): FileType = com.valoser.futacha.shared.util.savedFullFileKind(url)

/** The 2nd and 3rd files of an あいもげ post (empty for Futaba, whose posts carry no [Post.attachments]). */
internal fun threadSaveExtraAttachments(post: Post): List<PostAttachment> {
    if (post.attachments.size < 2) return emptyList()
    val primary = setOfNotNull(post.imageUrl, post.thumbnailUrl)
    return post.attachments.drop(1).filter { it.url.isNotBlank() && it.url !in primary }
}
