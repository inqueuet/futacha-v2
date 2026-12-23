@file:MustUseReturnValues

package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.util.readBytesWithin
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.cleanUpBestEffort
import com.valoser.futacha.shared.util.decodeStored
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.util.getFileSizeOrUnknown
import com.valoser.futacha.shared.model.HistoryArchiveEntry
import com.valoser.futacha.shared.model.HistoryArchiveFile
import com.valoser.futacha.shared.model.HistoryArchiveFileKind
import com.valoser.futacha.shared.model.HISTORY_ARCHIVE_VERSION
import com.valoser.futacha.shared.model.HistoryArchiveManifest
import com.valoser.futacha.shared.model.HistoryArchivePayloadStatus
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.localHistoryThumbnailPath
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlin.time.Clock

const val IMPORTED_HISTORY_DIRECTORY = "imported_threads"
internal const val MAX_HISTORY_ARCHIVE_MANIFEST_BYTES = 4L * 1024L * 1024L
internal const val MAX_HISTORY_ARCHIVE_ENTRIES = 2_000
internal const val MAX_HISTORY_ARCHIVE_FILES_PER_ENTRY = 10_000
internal const val MAX_HISTORY_ARCHIVE_TOTAL_FILES = 50_000L
private const val MAX_HISTORY_ARCHIVE_METADATA_BYTES = 8L * 1024L * 1024L
internal const val MAX_HISTORY_ARCHIVE_SINGLE_PAYLOAD_BYTES = 32L * 1024L * 1024L
internal const val MAX_HISTORY_ARCHIVE_TOTAL_PAYLOAD_BYTES = 4L * 1024L * 1024L * 1024L
private const val MAX_HISTORY_ARCHIVE_RELATIVE_PATH_LENGTH = 4_096

data class HistoryArchiveImportRequest(
    val archiveDirectory: String,
    val selectedSnapshotIds: Set<String>? = null
)

data class HistoryArchiveImportResult(
    val manifest: HistoryArchiveManifest,
    val importedHistoryEntries: List<ThreadHistoryEntry>,
    val restoredPayloadCount: Int,
    val historyOnlyCount: Int,
    val partialPayloadCount: Int,
    val skippedEntryCount: Int,
    // Snapshots the archive holds only in part, already saved here in full by an earlier
    // import: the complete copy is kept and the partial one is not imported over it.
    val keptCompleteCount: Int = 0,
    // Snapshots whose saved data was declared but could not be taken in (damaged in the archive, or not writable
    // here): only their history was imported (audit 2026-12-08 G07: they were counted as history-only).
    val damagedPayloadCount: Int = 0
)

/**
 * Why [manifest] cannot be imported, or null when it can (12-C1): the one judgment for both the import and the
 * candidates offered before it (FutachaAppHistoryArchiveUiSupport), so that no archive is offered and then refused.
 * The reasons are the import's error messages. What depends on the snapshots chosen (duplicate storage locations)
 * and on the files themselves is checked by the import only.
 */
internal fun historyArchiveManifestProblem(manifest: HistoryArchiveManifest): String? {
    // A file written by a newer app may use a layout this version would misread; a
    // missing field reads as the current version, and 0 or negative is never valid.
    if (manifest.archiveVersion !in 1..HISTORY_ARCHIVE_VERSION) {
        return "History archive format version ${manifest.archiveVersion} is not supported " +
            "(this app reads versions 1 to $HISTORY_ARCHIVE_VERSION)"
    }
    if (manifest.entries.size > MAX_HISTORY_ARCHIVE_ENTRIES) return "History archive contains too many entries"
    if (manifest.entryCount != manifest.entries.size) return "History archive entry count is inconsistent"
    if (manifest.entries.mapTo(hashSetOf()) { it.snapshotId }.size != manifest.entries.size) {
        return "History archive contains duplicate snapshots"
    }
    if (manifest.entries.any { it.payloadFiles.size > MAX_HISTORY_ARCHIVE_FILES_PER_ENTRY }) {
        return "History archive entry contains too many files"
    }
    if (manifest.entries.any { entry ->
            entry.payloadFiles.mapTo(hashSetOf()) { it.relativePath }.size != entry.payloadFiles.size
        }
    ) return "History archive entry contains duplicate files"
    if (!manifest.entries.all(::hasSafeHistoryArchivePaths)) return "History archive contains an invalid payload path"
    if (manifest.entries.sumOf { it.payloadFiles.size.toLong() } > MAX_HISTORY_ARCHIVE_TOTAL_FILES) {
        return "History archive contains too many files"
    }
    var declaredPayloadBytes = 0L
    for (file in manifest.entries.asSequence().flatMap { it.payloadFiles.asSequence() }) {
        if (file.sizeBytes !in 0L..MAX_HISTORY_ARCHIVE_SINGLE_PAYLOAD_BYTES) return "History archive contains an invalid file size"
        // safeHistoryArchiveExportSizeAdd's check: both sizes are non-negative here, so only an overflow is left.
        if (declaredPayloadBytes > Long.MAX_VALUE - file.sizeBytes) return "History archive payload size overflow"
        declaredPayloadBytes += file.sizeBytes
    }
    if (declaredPayloadBytes > MAX_HISTORY_ARCHIVE_TOTAL_PAYLOAD_BYTES) return "History archive payload is too large"
    if (manifest.totalPayloadBytes != 0L && manifest.totalPayloadBytes != declaredPayloadBytes) {
        return "History archive payload size is inconsistent"
    }
    return null
}

private val compactMetadataJson = Json { ignoreUnknownKeys = true }

suspend fun importHistoryArchive(
    fileSystem: FileSystem,
    destinationRepository: SavedThreadRepository,
    request: HistoryArchiveImportRequest,
    json: Json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    },
    onEntryRestored: (ThreadHistoryEntry) -> Unit = {}
): Result<HistoryArchiveImportResult> = withContext(AppDispatchers.io) {
    // Callers launch from the UI scope; the manifest (up to 4 MB) and each
    // snapshot's metadata (up to 8 MB, 2,000 entries) are decoded here.
    try {
        coroutineContext.ensureActive()
        val importStartedAtMillis = Clock.System.now().toEpochMilliseconds()
        val archiveDirectory = request.archiveDirectory.trim().trimEnd('/')
        val manifestPath = "$archiveDirectory/manifest.json"
        // Unknown (-1) when the size cannot be read: the bounded read below holds the limit then.
        val manifestSize = fileSystem.getFileSizeOrUnknown(manifestPath)
        require(manifestSize <= MAX_HISTORY_ARCHIVE_MANIFEST_BYTES) {
            "History archive manifest is too large"
        }
        val manifestPayload = fileSystem.readHistoryArchiveBytes(manifestPath, MAX_HISTORY_ARCHIVE_MANIFEST_BYTES)
            .getOrThrow().decodeToString()
        val manifest = json.decodeStored(
            HistoryArchiveManifest.serializer(),
            manifestPayload
        )
        historyArchiveManifestProblem(manifest)?.let { throw IllegalArgumentException(it) }
        val selectedEntries = selectHistoryArchiveEntries(
            manifest = manifest,
            selectedSnapshotIds = request.selectedSnapshotIds
        )
        require(
            selectedEntries
                .filter { !it.metadataPath.isNullOrBlank() }
                .map { buildImportedHistoryStorageId(manifest.archiveId, it.snapshotId) }
                .distinct()
                .size == selectedEntries.count { !it.metadataPath.isNullOrBlank() }
        ) {
            "History archive snapshots resolve to duplicate storage locations"
        }
        val importedHistory = mutableListOf<ThreadHistoryEntry>()
        var restoredPayloadCount = 0
        var historyOnlyCount = 0
        var partialPayloadCount = 0
        var keptCompleteCount = 0
        var damagedPayloadCount = 0
        var skippedEntryCount = manifest.entries.size - selectedEntries.size

        selectedEntries.forEach { entry ->
            coroutineContext.ensureActive()
            val payloadResult = restoreHistoryArchiveEntryPayload(
                fileSystem = fileSystem,
                destinationRepository = destinationRepository,
                archiveDirectory = archiveDirectory,
                manifest = manifest,
                entry = entry,
                importStartedAtMillis = importStartedAtMillis,
                json = json
            )
            // A kept complete copy is still saved here.
            val restoredEntry = entry.historyEntry.copy(
                hasAutoSave = payloadResult.hasRestoredPayload || payloadResult.keptComplete
            )
            importedHistory += restoredEntry
            onEntryRestored(restoredEntry)
            when {
                payloadResult.keptComplete -> keptCompleteCount += 1
                payloadResult.damaged -> damagedPayloadCount += 1
                !payloadResult.hasRestoredPayload -> historyOnlyCount += 1
                payloadResult.isPartial -> partialPayloadCount += 1
                else -> restoredPayloadCount += 1
            }
        }

        Result.success(
            HistoryArchiveImportResult(
                manifest = manifest,
                importedHistoryEntries = importedHistory,
                restoredPayloadCount = restoredPayloadCount,
                historyOnlyCount = historyOnlyCount,
                partialPayloadCount = partialPayloadCount,
                skippedEntryCount = skippedEntryCount,
                keptCompleteCount = keptCompleteCount,
                damagedPayloadCount = damagedPayloadCount
            )
        )
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }
}

private fun hasSafeHistoryArchivePaths(entry: HistoryArchiveEntry): Boolean {
    val metadataPath = entry.metadataPath
    if (metadataPath != null) {
        if (!isSafeHistoryArchiveRelativePath(metadataPath)) return false
        if (entry.payloadFiles.none {
                it.kind == HistoryArchiveFileKind.METADATA && it.relativePath == metadataPath
            }
        ) return false
    }
    return entry.payloadFiles.all { isSafeHistoryArchiveRelativePath(it.relativePath) }
}

internal fun isSafeHistoryArchiveRelativePath(path: String): Boolean {
    if (path.isBlank() || path != path.trim() || path.length > MAX_HISTORY_ARCHIVE_RELATIVE_PATH_LENGTH) return false
    if (path.startsWith('/') || path.startsWith('\\') || '\u0000' in path || '\\' in path) return false
    return path.split('/').all { segment ->
        segment.isNotEmpty() && segment != "." && segment != ".."
    }
}

private data class RestoredHistoryArchivePayloadResult(
    val hasRestoredPayload: Boolean,
    val isPartial: Boolean,
    /** A partial snapshot was not imported because a complete copy of it is already saved. */
    val keptComplete: Boolean = false,
    /** Saved data was declared (a metadata path) but could not be taken in: damaged, or not writable (G07). */
    val damaged: Boolean = false
)

/** Declared saved data that could not be taken in: only the history goes in (G07). */
private val DAMAGED_HISTORY_ARCHIVE_PAYLOAD =
    RestoredHistoryArchivePayloadResult(hasRestoredPayload = false, isPartial = false, damaged = true)

private fun selectHistoryArchiveEntries(
    manifest: HistoryArchiveManifest,
    selectedSnapshotIds: Set<String>?
): List<HistoryArchiveEntry> {
    return if (selectedSnapshotIds == null) {
        manifest.entries
    } else {
        manifest.entries.filter { it.snapshotId in selectedSnapshotIds }
    }
}

private suspend fun restoreHistoryArchiveEntryPayload(
    fileSystem: FileSystem,
    destinationRepository: SavedThreadRepository,
    archiveDirectory: String,
    manifest: HistoryArchiveManifest,
    entry: HistoryArchiveEntry,
    importStartedAtMillis: Long,
    json: Json
): RestoredHistoryArchivePayloadResult {
    val metadataPath = entry.metadataPath?.takeIf { it.isNotBlank() }
        ?: return RestoredHistoryArchivePayloadResult(hasRestoredPayload = false, isPartial = false)
    val fullMetadataPath = "$archiveDirectory/$metadataPath"
    val declaredMetadataSize = entry.payloadFiles
        .firstOrNull { it.kind == HistoryArchiveFileKind.METADATA && it.relativePath == metadataPath }
        ?.sizeBytes
        ?: return DAMAGED_HISTORY_ARCHIVE_PAYLOAD
    val metadataSize = try {
        fileSystem.getFileSize(fullMetadataPath)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }
    if (
        metadataSize == null ||
        metadataSize !in 0L..MAX_HISTORY_ARCHIVE_METADATA_BYTES ||
        metadataSize != declaredMetadataSize
    ) {
        return DAMAGED_HISTORY_ARCHIVE_PAYLOAD
    }
    val metadataBytes = fileSystem.readHistoryArchiveBytes(fullMetadataPath, declaredMetadataSize).getOrNull()
        ?: return DAMAGED_HISTORY_ARCHIVE_PAYLOAD
    val metadataPayloadSize = metadataBytes.size.toLong()
    if (
        metadataPayloadSize > MAX_HISTORY_ARCHIVE_METADATA_BYTES ||
        metadataPayloadSize != declaredMetadataSize
    ) {
        return DAMAGED_HISTORY_ARCHIVE_PAYLOAD
    }
    val sourceMetadata = runCatching {
        requireSavedThreadMetadataWithinLimits(
            json.decodeStored(SavedThreadMetadata.serializer(), metadataBytes.decodeToString())
        )
    }.getOrNull() ?: return DAMAGED_HISTORY_ARCHIVE_PAYLOAD

    val logicalStorageId = buildImportedHistoryStorageId(manifest.archiveId, entry.snapshotId)
    val destinationStorageId = newImportedArchiveStorageId(logicalStorageId)
    // Publish a complete revision through the index. Re-importing never writes into a live snapshot.
    var indexed = false
    try {
        val result = restoreHistoryArchiveEntryPayloadFiles(
            fileSystem, destinationRepository, archiveDirectory, entry, importStartedAtMillis, json,
            metadataPath, sourceMetadata, destinationStorageId, logicalStorageId,
            // F-8: the same thread imported by a Phase 11 build sits under its old take(80) ID.
            buildLegacyImportedHistoryStorageId(manifest.archiveId, entry.snapshotId).takeIf { it != logicalStorageId }
        )
        indexed = result.hasRestoredPayload
        return result
    } finally {
        if (!indexed) {
            cleanUpBestEffort("an import that was not indexed") {
                withTimeoutOrNull(30_000L) {
                    // Asked of the index, not of the answer of the write: one that was made and answered a failure names
                    // this folder, and removing it left a row with no files. Not read, the folder stays too.
                    val named = runSuspendCatchingPreservingCancellation { destinationRepository.namesStorage(destinationStorageId) }
                    if (named.getOrNull() == false) destinationRepository.deletePath(destinationStorageId)
                    else Result.failure(java.io.IOException("the index names it, or could not be read", named.exceptionOrNull()))
                }?.onFailure { Logger.w("HistoryArchiveImport", "Kept the folder of an import told as failed: ${it.message}") }
            }
        }
    }
}

private suspend fun restoreHistoryArchiveEntryPayloadFiles(
    fileSystem: FileSystem,
    destinationRepository: SavedThreadRepository,
    archiveDirectory: String,
    entry: HistoryArchiveEntry,
    importStartedAtMillis: Long,
    json: Json,
    metadataPath: String,
    sourceMetadata: SavedThreadMetadata,
    destinationStorageId: String,
    logicalStorageId: String,
    legacyStorageId: String?
): RestoredHistoryArchivePayloadResult {
    val payloadRoot = metadataPath.substringBeforeLast('/', "")
    val nonMetadataFiles = entry.payloadFiles.filter { it.kind != HistoryArchiveFileKind.METADATA }
    var failedCopyCount = 0
    var copiedSize = 0L
    val copiedRelativePaths = mutableSetOf<String>()
    nonMetadataFiles.forEach { payloadFile ->
        coroutineContext.ensureActive()
        val relativeInsideSnapshot = payloadFile.relativePath.removeArchivePayloadRoot(payloadRoot)
            ?: run {
                failedCopyCount += 1
                return@forEach
            }
        val sourcePath = "$archiveDirectory/${payloadFile.relativePath}"
        val actualSize = try {
            fileSystem.getFileSize(sourcePath)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        if (
            actualSize == null || actualSize < 0L ||
            actualSize > MAX_HISTORY_ARCHIVE_SINGLE_PAYLOAD_BYTES ||
            actualSize != payloadFile.sizeBytes
        ) {
            failedCopyCount += 1
            return@forEach
        }
        val bytes = fileSystem.readHistoryArchiveBytes(sourcePath, payloadFile.sizeBytes)
            .getOrElse {
                failedCopyCount += 1
                return@forEach
            }
        if (
            bytes.size.toLong() > MAX_HISTORY_ARCHIVE_SINGLE_PAYLOAD_BYTES ||
            bytes.size.toLong() != payloadFile.sizeBytes
        ) {
            failedCopyCount += 1
            return@forEach
        }
        destinationRepository.writeBytesAt("$destinationStorageId/$relativeInsideSnapshot", bytes)
            .getOrElse {
                failedCopyCount += 1
                return@forEach
            }
        copiedRelativePaths += relativeInsideSnapshot
        copiedSize = safeArchiveImportedSizeAdd(copiedSize, bytes.size.toLong())
    }

    val sanitizedMetadata = sanitizeImportedMetadataLocalPaths(sourceMetadata, copiedRelativePaths)
    val updatedMetadata = sanitizedMetadata.copy(
        storageId = destinationStorageId,
        totalSize = copiedSize,
        version = sourceMetadata.version
    )
    val isPartial = failedCopyCount > 0 || entry.payloadStatus == HistoryArchivePayloadStatus.PARTIAL
    if (isPartial && hasCompleteImportedRevision(destinationRepository, logicalStorageId, legacyStorageId)) {
        // Not indexed: the caller deletes what was copied, and the complete copy stays.
        return RestoredHistoryArchivePayloadResult(hasRestoredPayload = false, isPartial = true, keptComplete = true)
    }
    // Written as a save writes it, compact and within what the reader accepts: spread over lines, a body near the limit
    // went over it, and the thread told as restored could not be opened.
    val updatedMetadataPayload = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
        fitThreadSaveMetadataPayload(
            updatedMetadata, copiedSize, { compactMetadataJson.encodeToString(SavedThreadMetadata.serializer(), it) }
        ).payload
    }.getOrElse { return DAMAGED_HISTORY_ARCHIVE_PAYLOAD }
    destinationRepository.writeStringAt("$destinationStorageId/metadata.json", updatedMetadataPayload)
        .getOrElse {
            return DAMAGED_HISTORY_ARCHIVE_PAYLOAD
        }
    val totalSize = safeArchiveImportedSizeAdd(
        copiedSize,
        updatedMetadataPayload.encodeToByteArray().size.toLong()
    )
    coroutineContext.ensureActive()
    val added = withContext(NonCancellable) {
        // A partial copy is checked again under the index lock: another import of the same archive running at once may
        // have indexed the complete copy since the look above (audit 2026-12-08 G05).
        destinationRepository.addThreadSnapshotToIndexKeepingComplete(
            buildImportedSavedThread(
                metadata = updatedMetadata.copy(totalSize = totalSize),
                storageId = destinationStorageId,
                totalSize = totalSize,
                isPartial = failedCopyCount > 0 || entry.payloadStatus == HistoryArchivePayloadStatus.PARTIAL
            ),
            mutationStartedAtMillis = importStartedAtMillis,
            replacesArchiveStorageId = logicalStorageId,
            legacyArchiveStorageId = legacyStorageId,
            keepCompleteRevision = isPartial
        ).getOrThrow()
    }
    if (!added) {
        // Not indexed: the caller deletes what was copied, and the complete copy stays.
        return RestoredHistoryArchivePayloadResult(hasRestoredPayload = false, isPartial = true, keptComplete = true)
    }
    return RestoredHistoryArchivePayloadResult(
        hasRestoredPayload = true,
        isPartial = failedCopyCount > 0 || entry.payloadStatus == HistoryArchivePayloadStatus.PARTIAL
    )
}

/**
 * External review 12-07: re-importing an archive whose copy of a thread is partial replaced a complete copy saved by an
 * earlier import. True when [logicalStorageId] (or its Phase 11 [legacyStorageId]) already has a complete revision.
 */
private suspend fun hasCompleteImportedRevision(
    repository: SavedThreadRepository,
    logicalStorageId: String,
    legacyStorageId: String?
): Boolean = repository.getAllThreads().any { thread ->
    val id = thread.storageId ?: return@any false
    thread.status == SaveStatus.COMPLETED && (
        isImportedArchiveStorageRevision(id, logicalStorageId) ||
            (legacyStorageId != null && isImportedArchiveStorageRevision(id, legacyStorageId))
        )
}

internal fun sanitizeImportedMetadataLocalPaths(
    metadata: SavedThreadMetadata,
    copiedRelativePaths: Set<String>
): SavedThreadMetadata {
    fun retained(path: String?): String? {
        return path?.takeIf { candidate ->
            isSafeHistoryArchiveRelativePath(candidate) && candidate in copiedRelativePaths
        }
    }
    return metadata.copy(
        rawHtmlPath = retained(metadata.rawHtmlPath),
        posts = metadata.posts.map { post ->
            post.copy(
                localImagePath = retained(post.localImagePath),
                localVideoPath = retained(post.localVideoPath),
                localThumbnailPath = retained(post.localThumbnailPath),
                extraAttachments = post.extraAttachments.map { attachment ->
                    attachment.copy(
                        localPath = retained(attachment.localPath),
                        localThumbnailPath = retained(attachment.localThumbnailPath)
                    )
                }
            )
        }
    )
}

private fun safeArchiveImportedSizeAdd(current: Long, addition: Long): Long {
    require(addition >= 0L && current <= Long.MAX_VALUE - addition) {
        "History archive payload size overflow"
    }
    return current + addition
}

private fun buildImportedSavedThread(
    metadata: SavedThreadMetadata,
    storageId: String,
    totalSize: Long,
    isPartial: Boolean
): SavedThread {
    return SavedThread(
        threadId = metadata.threadId,
        boardId = metadata.boardId,
        boardName = metadata.boardName,
        title = metadata.title,
        storageId = storageId,
        thumbnailPath = metadata.posts.firstNotNullOfOrNull { it.localHistoryThumbnailPath(metadata.boardUrl) },
        savedAt = metadata.savedAt,
        postCount = metadata.posts.size,
        imageCount = metadata.posts.count { it.localImagePath != null },
        videoCount = metadata.posts.count { it.localVideoPath != null },
        totalSize = totalSize,
        status = if (isPartial) SaveStatus.PARTIAL else SaveStatus.COMPLETED
    )
}

private fun String.removeArchivePayloadRoot(payloadRoot: String): String? {
    if (payloadRoot.isBlank()) return this.takeIf { it.isNotBlank() }
    if (this == payloadRoot) return null
    return removePrefix("$payloadRoot/")
        .takeIf { it != this && it.isNotBlank() }
}

internal fun buildImportedHistoryStorageId(archiveId: String, snapshotId: String): String {
    val archiveSegment = sanitizeImportedHistoryPathSegment(archiveId)
    val snapshotSegment = sanitizeImportedHistoryPathSegment(snapshotId)
    // At most 8 + 80 + 2 + 80 = 170: the cut never reaches a segment's hash.
    return "archive_${archiveSegment}__${snapshotSegment}".cutText(180)
}

/**
 * F-8: the storage ID a Phase 11 build gave the same snapshot (each segment cut at 80, before P12-06). Only used to
 * recognise that earlier import as the same thread when it is imported again; never for a new storage ID.
 */
internal fun buildLegacyImportedHistoryStorageId(archiveId: String, snapshotId: String): String {
    fun legacySegment(value: String) = value
        .trim()
        .replace(Regex("""[^A-Za-z0-9._-]"""), "_")
        .trim('_')
        .ifBlank { "snapshot" }
        .cutText(IMPORTED_HISTORY_SEGMENT_MAX_LENGTH)
    return "archive_${legacySegment(archiveId)}__${legacySegment(snapshotId)}".cutText(180)
}

private fun sanitizeImportedHistoryPathSegment(value: String): String {
    val normalized = value
        .trim()
        .replace(Regex("""[^A-Za-z0-9._-]"""), "_")
        .trim('_')
        .ifBlank { "snapshot" }
    if (normalized.length <= IMPORTED_HISTORY_SEGMENT_MAX_LENGTH) return normalized
    // P12-06: as the export side (ADD-06): the end tells snapshots apart, so a hash of the whole value replaces it
    // instead of a plain cut that made long board IDs collide and refused the archive.
    val hash = historyArchiveSegmentHash(value.trim())
    return normalized.cutText(IMPORTED_HISTORY_SEGMENT_MAX_LENGTH - hash.length - 1).trimEnd('_') + "_" + hash
}

private const val IMPORTED_HISTORY_SEGMENT_MAX_LENGTH = 80

private const val IMPORTED_ARCHIVE_REVISION_SEPARATOR = "__revision_"

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
private fun newImportedArchiveStorageId(logicalId: String): String =
    logicalId + IMPORTED_ARCHIVE_REVISION_SEPARATOR + kotlin.uuid.Uuid.random().toHexString()

internal fun isImportedArchiveStorageRevision(storageId: String, logicalId: String): Boolean {
    if (storageId == logicalId) return true
    val prefix = logicalId + IMPORTED_ARCHIVE_REVISION_SEPARATOR
    if (!storageId.startsWith(prefix)) return false
    val revision = storageId.substring(prefix.length)
    return revision.length == 32 && revision.all { it in '0'..'9' || it in 'a'..'f' }
}

/**
 * A file of an archive, at most [maxBytes] of it, through the shared bounded read: with the file's size known the array
 * is made once at that size (a file needs about its own size). The loop of its own gathered the file in a buffer and
 * copied it out, so a 32 MiB payload needed 64 MiB.
 */
internal suspend fun FileSystem.readHistoryArchiveBytes(path: String, maxBytes: Long): Result<ByteArray> =
    readBytesWithin(path, maxBytes)
