@file:MustUseReturnValues

package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.HistoryArchiveEntry
import com.valoser.futacha.shared.model.HistoryArchiveFile
import com.valoser.futacha.shared.model.HistoryArchiveFileKind
import com.valoser.futacha.shared.model.HistoryArchivePayloadStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FilePresence
import com.valoser.futacha.shared.util.decodeStored
import com.valoser.futacha.shared.util.mapSuspendCatching
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

data class SavedThreadArchivePayloadPlan(
    val archiveEntry: HistoryArchiveEntry,
    val sourceFiles: List<SavedThreadArchiveSourceFile>,
    // ADD-07: a saved thread is there but its metadata.json cannot be read, so its body and media are not in the
    // plan. "Export then clear" must not delete what the archive does not hold.
    val unreadableSavedThreadCount: Int = 0
)

data class SavedThreadArchiveSourceFile(
    val sourceRelativePath: String,
    val archiveRelativePath: String,
    val sizeBytes: Long,
    val kind: HistoryArchiveFileKind
)

suspend fun SavedThreadRepository.planHistoryArchivePayload(
    historyEntry: ThreadHistoryEntry,
    archiveId: String,
    snapshotId: String
): Result<SavedThreadArchivePayloadPlan> = runSuspendCatchingPreservingCancellation {
    val metadata = loadThreadMetadata(historyEntry.threadId, historyEntry.boardId).getOrNull()
        ?: return@runSuspendCatchingPreservingCancellation historyOnlyArchivePayloadPlan(
            historyEntry = historyEntry,
            snapshotId = snapshotId
        ).copy(unreadableSavedThreadCount = if (hasSavedThreadForArchive(historyEntry)) 1 else 0)
    val savedThread = findSavedThreadForArchive(metadata)
    val storageId = metadata.storageId
        ?.takeIf { it.isNotBlank() }
        ?: savedThread?.let(::resolveSavedThreadStorageId)
        ?: resolveSavedThreadStorageId(metadata.threadId, metadata.boardId)
    val archiveRoot = "threads/${archiveId.trim()}/${snapshotId.trim()}"
    val sourceFileResult = buildSavedThreadArchiveSourceFiles(
        metadata = metadata,
        storageId = storageId,
        archiveRoot = archiveRoot
    )
    val sourceFiles = sourceFileResult.files
    val payloadStatus = when {
        sourceFiles.isEmpty() -> HistoryArchivePayloadStatus.HISTORY_ONLY
        sourceFileResult.missingExpectedFileCount > 0 -> HistoryArchivePayloadStatus.PARTIAL
        else -> HistoryArchivePayloadStatus.FULL
    }
    SavedThreadArchivePayloadPlan(
        archiveEntry = HistoryArchiveEntry(
            snapshotId = snapshotId,
            historyEntry = historyEntry.copy(hasAutoSave = true),
            savedThread = savedThread,
            metadataPath = "$archiveRoot/metadata.json",
            htmlPath = metadata.rawHtmlPath?.takeIf { it.isNotBlank() }?.let { "$archiveRoot/$it" },
            payloadFiles = sourceFiles.map { source ->
                HistoryArchiveFile(
                    relativePath = source.archiveRelativePath,
                    sizeBytes = source.sizeBytes,
                    kind = source.kind
                )
            },
            payloadStatus = payloadStatus
        ),
        sourceFiles = sourceFiles,
        unreadableSavedThreadCount = sourceFileResult.uncheckedFileCount
    )
}

private fun historyOnlyArchivePayloadPlan(
    historyEntry: ThreadHistoryEntry,
    snapshotId: String
): SavedThreadArchivePayloadPlan {
    return SavedThreadArchivePayloadPlan(
        archiveEntry = HistoryArchiveEntry(
            snapshotId = snapshotId,
            historyEntry = historyEntry,
            payloadStatus = HistoryArchivePayloadStatus.HISTORY_ONLY
        ),
        sourceFiles = emptyList()
    )
}

/**
 * ADD-07: whether something saved for [historyEntry] exists although its metadata could not be loaded: the index lists
 * the thread, or one of the folders a purge of this identity deletes holds a metadata file (or its backup).
 */
private suspend fun SavedThreadRepository.hasSavedThreadForArchive(historyEntry: ThreadHistoryEntry): Boolean {
    val threadId = historyEntry.threadId.trim()
    if (threadId.isBlank()) return false
    val boardId = historyEntry.boardId.trim().takeIf { it.isNotBlank() }
    if (getAllThreads().any { isSameSavedThreadIdentity(it, threadId, boardId) }) return true
    return linkedSetOf(
        resolveSavedThreadStorageId(threadId, boardId),
        resolveLegacySavedThreadStorageId(threadId, boardId),
        threadId
    ).filter(String::isNotBlank).any { storageId ->
        existsAt("$storageId/metadata.json") || existsAt("$storageId/metadata.json.backup")
    }
}

private suspend fun SavedThreadRepository.findSavedThreadForArchive(
    metadata: SavedThreadMetadata
): SavedThread? {
    return getAllThreads()
        .asSequence()
        .filter { thread -> isSameSavedThreadIdentity(thread, metadata.threadId, metadata.boardId) }
        .sortedByDescending { it.savedAt }
        .firstOrNull()
}

private suspend fun SavedThreadRepository.buildSavedThreadArchiveSourceFiles(
    metadata: SavedThreadMetadata,
    storageId: String,
    archiveRoot: String
): SavedThreadArchiveSourceFileResult {
    val files = linkedMapOf<String, HistoryArchiveFileKind>()
    files["metadata.json"] = HistoryArchiveFileKind.METADATA
    metadata.rawHtmlPath
        ?.takeIf { it.isNotBlank() }
        ?.let { files[it] = HistoryArchiveFileKind.HTML }
    metadata.posts.forEach { post ->
        post.localThumbnailPath
            ?.takeIf { it.isNotBlank() }
            ?.let { if (it !in files) files[it] = HistoryArchiveFileKind.THUMBNAIL }
        post.localImagePath
            ?.takeIf { it.isNotBlank() }
            ?.let { if (it !in files) files[it] = HistoryArchiveFileKind.IMAGE }
        post.localVideoPath
            ?.takeIf { it.isNotBlank() }
            ?.let { if (it !in files) files[it] = HistoryArchiveFileKind.VIDEO }
        post.extraAttachments.forEach { attachment ->
            attachment.localThumbnailPath?.takeIf { it.isNotBlank() }?.let {
                if (it !in files) files[it] = HistoryArchiveFileKind.THUMBNAIL
            }
            attachment.localPath?.takeIf { it.isNotBlank() }?.let {
                val kind = if (com.valoser.futacha.shared.media.classifyFutabaMedia(it) ==
                    com.valoser.futacha.shared.media.FutabaMediaKind.VIDEO
                ) HistoryArchiveFileKind.VIDEO else HistoryArchiveFileKind.IMAGE
                if (it !in files) files[it] = kind
            }
        }
    }
    var missingExpectedFileCount = 0
    var uncheckedFileCount = 0
    // The record that reads: its backup when the record itself is damaged or gone. The damaged one used to be copied, and
    // the thread was then cleared although the archive could not give it back.
    val recordPath = listOf("metadata.json", "metadata.json.backup").firstOrNull { holdsRecordAt("$storageId/$it") }
    val sourceFiles = files.mapNotNull { (relativePath, kind) ->
        val sourceRelativePath = if (kind == HistoryArchiveFileKind.METADATA) {
            if (recordPath == null) {
                uncheckedFileCount += 1
                return@mapNotNull null
            }
            "$storageId/$recordPath"
        } else "$storageId/$relativePath"
        if (!isSafeHistoryArchiveRelativePath(relativePath)) {
            missingExpectedFileCount += 1
            return@mapNotNull null
        }
        when (presenceAt(sourceRelativePath)) {
            FilePresence.Exists -> Unit
            FilePresence.Missing -> {
                missingExpectedFileCount += 1
                return@mapNotNull null
            }
            // It may be there: the archive is told as lacking it, and nothing is cleared.
            is FilePresence.Unknown -> {
                uncheckedFileCount += 1
                return@mapNotNull null
            }
        }
        SavedThreadArchiveSourceFile(
            sourceRelativePath = sourceRelativePath,
            archiveRelativePath = "$archiveRoot/$relativePath",
            sizeBytes = getFileSizeAt(sourceRelativePath),
            kind = kind
        )
    }
    return SavedThreadArchiveSourceFileResult(
        files = sourceFiles,
        missingExpectedFileCount = missingExpectedFileCount,
        uncheckedFileCount = uncheckedFileCount
    )
}

/** Whether [relativePath] holds a record that reads as one. */
private suspend fun SavedThreadRepository.holdsRecordAt(relativePath: String): Boolean =
    readStringAtWithLimit(relativePath, MAX_SAVED_THREAD_METADATA_BYTES).mapSuspendCatching {
        withContext(AppDispatchers.parsing) { requireSavedThreadMetadataWithinLimits(ArchiveRecordJson.decodeStored<SavedThreadMetadata>(it)) }
    }.isSuccess

private val ArchiveRecordJson = Json { ignoreUnknownKeys = true }

private data class SavedThreadArchiveSourceFileResult(
    val files: List<SavedThreadArchiveSourceFile>,
    val missingExpectedFileCount: Int,
    /** Files that are there, or may be, and are not in the archive. */
    val uncheckedFileCount: Int
)
