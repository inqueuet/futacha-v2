package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.util.decodeStored
import com.valoser.futacha.shared.model.FileType
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.util.savedFullFileKind
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.localHistoryThumbnailPath
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation

internal fun isRecoverableSavedThreadDirectory(name: String): Boolean =
    name.isNotBlank() && name.length <= 255 && name !in setOf(".", "..") &&
        '/' !in name && '\\' !in name && '\u0000' !in name

internal suspend fun SavedThreadRepository.readRecoverableSavedThreadMetadata(storageId: String): SavedThreadMetadata? {
    if (!existsAt("$storageId/metadata.json")) return null
    return runSuspendCatchingPreservingCancellation {
        val encoded = readStringAtWithLimit("$storageId/metadata.json", MAX_SAVED_THREAD_METADATA_BYTES).getOrThrow()
        val metadata = requireSavedThreadMetadataWithinLimits(json.decodeStored<SavedThreadMetadata>(encoded))
        require(metadata.threadId.isNotBlank())
        require(metadata.storageId == null || metadata.storageId == storageId)
        metadata
    }.getOrNull()
}

internal suspend fun SavedThreadRepository.recoverSavedThreadMetadata(storageId: String): SavedThread? {
    val metadata = readRecoverableSavedThreadMetadata(storageId) ?: return null
    metadata.mediaOutcome?.let { outcome ->
        // The save's own counts and its status rule: the rebuilt row says what the save said.
        return SavedThread(
            threadId = metadata.threadId,
            boardId = metadata.boardId,
            boardName = metadata.boardName,
            title = metadata.title,
            storageId = storageId,
            thumbnailPath = metadata.posts.firstOrNull()?.localHistoryThumbnailPath(metadata.boardUrl),
            savedAt = metadata.savedAt,
            postCount = metadata.posts.size,
            imageCount = outcome.imageCount,
            videoCount = outcome.videoCount,
            totalSize = metadata.totalSize,
            status = outcome.status(isContentTruncated = metadata.isTruncated, isHtmlMissing = metadata.isHtmlMissing),
            incompleteMediaCount = outcome.incompleteMediaCount,
            isHtmlMissing = metadata.isHtmlMissing
        )
    }
    // A save written before its outcome was kept, or one cut short before it fetched anything: counted from the posts,
    // every file of each (the 2nd and 3rd too), each saved file once.
    val incomplete = metadata.posts.count { !it.downloadSuccess }
    val missingHtml = metadata.isHtmlMissing || metadata.rawHtmlPath == null
    val savedFiles = metadata.posts.flatMap { post ->
        listOfNotNull(post.localImagePath?.let { it to FileType.FULL_IMAGE }, post.localVideoPath?.let { it to FileType.VIDEO }) +
            post.extraAttachments.mapNotNull { extra -> extra.localPath?.let { it to savedFullFileKind(it) } }
    }.distinctBy { it.first }
    return SavedThread(
        threadId = metadata.threadId,
        boardId = metadata.boardId,
        boardName = metadata.boardName,
        title = metadata.title,
        storageId = storageId,
        thumbnailPath = metadata.posts.firstOrNull()?.localHistoryThumbnailPath(metadata.boardUrl),
        savedAt = metadata.savedAt,
        postCount = metadata.posts.size,
        imageCount = savedFiles.count { it.second == FileType.FULL_IMAGE },
        videoCount = savedFiles.count { it.second == FileType.VIDEO },
        totalSize = metadata.totalSize,
        status = if (incomplete > 0 || missingHtml || metadata.isTruncated) SaveStatus.PARTIAL else SaveStatus.COMPLETED,
        incompleteMediaCount = incomplete,
        isHtmlMissing = missingHtml
    )
}
