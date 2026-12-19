@file:MustUseReturnValues

package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.util.writeNewFile
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadIndex
import com.valoser.futacha.shared.repository.ThreadStorageLockRegistry
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.hasEpochIntervalElapsed
import com.valoser.futacha.shared.util.saturatingEpochSubtract
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlin.time.Clock

internal const val OPERATION_BACKUP_FILE_PREFIX = "index.json."
internal const val OPERATION_BACKUP_THREAD_DELETE_SUFFIX = ".thread_delete.backup"
internal const val OPERATION_BACKUP_ALL_DELETE_SUFFIX = ".all_delete.backup"
internal const val OPERATION_BACKUP_RETENTION_MILLIS = 24L * 60L * 60L * 1000L
internal const val OPERATION_BACKUP_CLEANUP_MIN_INTERVAL_MILLIS = 15L * 60L * 1000L
internal const val OPERATION_BACKUP_CLEANUP_MAX_DELETIONS_PER_RUN = 24
internal const val OPERATION_BACKUP_CLEANUP_ERROR_LOG_LIMIT = 3
internal const val OPERATION_BACKUP_CLEANUP_MAX_SCANNED_FILES = 20_000
internal const val STORAGE_LOCK_WAIT_TIMEOUT_MILLIS = 15_000L

internal data class SavedThreadDeletePlan(
    val backupIndexPath: String,
    val backupIndexJson: String,
    val targetStorageIds: Set<String>,
    val cutoffSavedAtByStorageId: Map<String, Long>
)

internal data class SavedThreadStorageDeletionResult(
    val successfullyDeletedStorageIds: Set<String>,
    val deletionErrors: List<Pair<String, Throwable>>
)

/**
 * Which saves that began before a delete are never indexed after it (each delete says; there is no default). A save
 * started before the person deleted the thread, or all of them, wrote its copy back once it ended: the delete recorded
 * nothing for the index to check (only the purges did).
 */
internal sealed interface SavesBeforeTheDelete {
    /** Saves of these threads ([SavedThreadRepository.purgeIdentityKey]). */
    data class Of(val identityKeys: Set<String>) : SavesBeforeTheDelete

    /** Every save. */
    data object OfEverything : SavesBeforeTheDelete
}

internal data class SavedThreadDeleteOperationRequest(
    val backupIndexPath: String,
    val deletionErrorSubjectLabel: String,
    val indexUpdateFailureMessage: String,
    val selectThreadsToDelete: (SavedThreadIndex) -> List<SavedThread>,
    val savesBefore: SavesBeforeTheDelete,
)

internal fun buildSavedThreadDeletePlan(
    currentIndex: SavedThreadIndex,
    threadsToDelete: List<SavedThread>,
    backupIndexPath: String,
    encodeIndex: (SavedThreadIndex) -> String
): SavedThreadDeletePlan? {
    if (threadsToDelete.isEmpty()) return null
    val cutoffSavedAtByStorageId = threadsToDelete
        .groupBy { resolveSavedThreadStorageId(it) }
        .mapValues { (_, threads) -> threads.maxOf { it.savedAt } }
    return SavedThreadDeletePlan(
        backupIndexPath = backupIndexPath,
        backupIndexJson = encodeIndex(currentIndex),
        targetStorageIds = cutoffSavedAtByStorageId.keys,
        cutoffSavedAtByStorageId = cutoffSavedAtByStorageId
    )
}

internal fun filterThreadsAfterSavedThreadDeletion(
    threads: List<SavedThread>,
    successfullyDeletedStorageIds: Set<String>,
    cutoffSavedAtByStorageId: Map<String, Long>
): List<SavedThread> {
    if (successfullyDeletedStorageIds.isEmpty()) return threads
    return threads.filterNot { thread ->
        val storageId = resolveSavedThreadStorageId(thread)
        val cutoffSavedAt = cutoffSavedAtByStorageId[storageId] ?: return@filterNot false
        storageId in successfullyDeletedStorageIds && thread.savedAt <= cutoffSavedAt
    }
}

internal fun buildSavedThreadDeletionErrorMessage(
    deletionErrors: List<Pair<String, Throwable>>,
    subjectLabel: String
): String? {
    if (deletionErrors.isEmpty()) return null
    val detail = deletionErrors.joinToString("\n") { (storageId, error) ->
        "$storageId: ${error.message}"
    }
    return "Failed to delete ${deletionErrors.size} $subjectLabel:\n$detail"
}

internal suspend fun SavedThreadRepository.executeSavedThreadDeleteOperation(
    request: SavedThreadDeleteOperationRequest
): SavedThreadIndex {
    return deleteMutex.withLock {
        executeSavedThreadDeleteOperationLocked(request)
    }
}

private suspend fun SavedThreadRepository.executeSavedThreadDeleteOperationLocked(
    request: SavedThreadDeleteOperationRequest
): SavedThreadIndex {
    data class DeletePlanState(
        val currentIndex: SavedThreadIndex,
        val plan: SavedThreadDeletePlan?
    )

    val planState = withIndexLock {
        // Under the index lock the index commit checks it under: a save that commits after this is refused, one that
        // committed before is in the index read below and deleted with it.
        recordCutoffForDelete(request.savesBefore)
        val currentIndex = readSavedThreadIndexUnlocked()
        DeletePlanState(
            currentIndex = currentIndex,
            plan = buildSavedThreadDeletePlan(
                currentIndex = currentIndex,
                threadsToDelete = request.selectThreadsToDelete(currentIndex),
                backupIndexPath = request.backupIndexPath,
                // 12-S2: on the tables the delete is one transaction; there is no index file to keep a copy of.
                encodeIndex = if (roomIndex != null) { _ -> "" } else json::encodeToString
            )
        )
    }
    val plan = planState.plan ?: return planState.currentIndex
    // index.json keeps listing every target until its folder is gone, so the
    // pre-delete copy only has to reach disk when the operation fails and is kept.

    var keepBackup = false
    var deletionResult: SavedThreadStorageDeletionResult? = null
    // CON-02: the folders deleted before a cancellation, so the recovery index leaves them out too.
    val deletedSoFar = mutableSetOf<String>()
    var latestIndex = planState.currentIndex
    try {
        deletionResult = executeSavedThreadDeletePlan(
            plan = plan,
            storageLockWaitTimeoutMillis = STORAGE_LOCK_WAIT_TIMEOUT_MILLIS,
            successfullyDeletedStorageIds = deletedSoFar
        )
        if (deletionResult.successfullyDeletedStorageIds.isNotEmpty()) {
            withIndexLock {
                val updatedIndex = buildUpdatedIndexUnlocked { threads ->
                    filterThreadsAfterSavedThreadDeletion(
                        threads = threads,
                        successfullyDeletedStorageIds = deletionResult.successfullyDeletedStorageIds,
                        cutoffSavedAtByStorageId = plan.cutoffSavedAtByStorageId
                    )
                }
                try {
                    saveSavedThreadIndexUnlocked(updatedIndex, forceBackup = true)
                    latestIndex = updatedIndex
                } catch (e: Throwable) {
                    if (e is CancellationException) throw e
                    throw Exception(request.indexUpdateFailureMessage, e)
                }
            }
        }
    } catch (e: CancellationException) {
        keepBackup = true
        throw e
    } catch (e: Throwable) {
        keepBackup = true
        throw e
    } finally {
        if (deletionResult?.deletionErrors?.isNotEmpty() == true) {
            keepBackup = true
        }
        finalizeDeleteBackup(
            backupPath = plan.backupIndexPath,
            backupIndexJson = plan.backupIndexJson,
            keepBackup = keepBackup,
            successfullyDeletedStorageIds = deletionResult?.successfullyDeletedStorageIds ?: deletedSoFar,
            cutoffSavedAtByStorageId = plan.cutoffSavedAtByStorageId
        )
    }

    buildSavedThreadDeletionErrorMessage(
        deletionErrors = deletionResult.deletionErrors,
        subjectLabel = request.deletionErrorSubjectLabel
    )?.let { throw Exception(it) }
    return latestIndex
}

internal suspend fun SavedThreadRepository.finalizeDeleteBackup(
    backupPath: String,
    backupIndexJson: String,
    keepBackup: Boolean,
    successfullyDeletedStorageIds: Set<String> = emptySet(),
    cutoffSavedAtByStorageId: Map<String, Long> = emptyMap()
) {
    if (keepBackup && successfullyDeletedStorageIds.isNotEmpty()) {
        // P12-10: a delete cancelled (or failed) after some folders went had not yet taken them out of the index: the
        // tables, or index.json itself, kept rows for folders that are gone. They go now, whatever cancelled the delete.
        withContext(NonCancellable) {
            runSuspendCatchingPreservingCancellation {
                withIndexLock {
                    val updatedIndex = buildUpdatedIndexUnlocked { threads ->
                        filterThreadsAfterSavedThreadDeletion(threads, successfullyDeletedStorageIds, cutoffSavedAtByStorageId)
                    }
                    saveSavedThreadIndexUnlocked(updatedIndex, forceBackup = true)
                }
            }.onFailure {
                Logger.w("SavedThreadRepository", "Taking the deleted folders out of the index failed: ${it.message}")
            }
        }
    }
    if (keepBackup && roomIndex != null) {
        // 12-S2: the tables kept every row whose folder was not deleted (the update is one transaction); no file.
        Logger.w("SavedThreadRepository", "A delete did not finish; the index keeps the threads whose folders are still there")
        return
    }
    if (keepBackup) {
        Logger.w("SavedThreadRepository", "Keeping backup index for recovery: $backupPath")
        // CON-02: the whole step runs non-cancellable. A cancelled delete reaches here already cancelled, and its first
        // write would otherwise throw at once, leaving neither copy and an older index.json.backup that still lists
        // threads whose folders are gone.
        withContext(NonCancellable) {
        writeNewDeleteBackup(backupPath, backupIndexJson).onFailure { writeError ->
            Logger.w(
                "SavedThreadRepository",
                "Failed to write delete backup $backupPath: ${writeError.message}"
            )
        }
        val canonicalBackupPath = "$indexRelativePath.backup"
        withIndexLock {
        val recoveryIndex = buildUpdatedIndexUnlocked { threads ->
            filterThreadsAfterSavedThreadDeletion(threads, successfullyDeletedStorageIds, cutoffSavedAtByStorageId)
        }
        writeStringAt(canonicalBackupPath, json.encodeToString(SavedThreadIndex.serializer(), recoveryIndex)).onFailure { copyError ->
            Logger.w(
                "SavedThreadRepository",
                "Failed to promote delete backup to $canonicalBackupPath: ${copyError.message}"
            )
        }
        } }
        return
    }
    cleanupStaleOperationBackups()
}

internal suspend fun SavedThreadRepository.executeSavedThreadDeletePlan(
    plan: SavedThreadDeletePlan,
    storageLockWaitTimeoutMillis: Long,
    successfullyDeletedStorageIds: MutableSet<String> = mutableSetOf()
): SavedThreadStorageDeletionResult {
    val deletionErrors = mutableListOf<Pair<String, Throwable>>()

    plan.targetStorageIds.forEach { threadPath ->
        coroutineContext.ensureActive()
        yield()
        val deleteResult = withTimeoutOrNull(storageLockWaitTimeoutMillis) {
            ThreadStorageLockRegistry.withStorageLock(storageLockKey(threadPath)) {
                deletePath(threadPath)
            }
        } ?: Result.failure(
            IllegalStateException("Timed out waiting for storage lock: $threadPath")
        )
        val deleteError = deleteResult.exceptionOrNull()
        if (deleteResult.isSuccess || isPathAlreadyDeleted(deleteError)) {
            successfullyDeletedStorageIds.add(threadPath)
        } else {
            deletionErrors.add(
                threadPath to (deleteError ?: Exception("Failed to delete thread directory: $threadPath"))
            )
        }
    }

    return SavedThreadStorageDeletionResult(
        successfullyDeletedStorageIds = successfullyDeletedStorageIds,
        deletionErrors = deletionErrors
    )
}

internal suspend fun SavedThreadRepository.cleanupStaleOperationBackups() {
    if (useSaveLocationApi) return
    val nowMillis = Clock.System.now().toEpochMilliseconds()
    val shouldRun = backupCleanupMutex.withLock {
        if (
            lastOperationBackupCleanupEpochMillis > 0L &&
            !hasEpochIntervalElapsed(
                nowMillis,
                lastOperationBackupCleanupEpochMillis,
                OPERATION_BACKUP_CLEANUP_MIN_INTERVAL_MILLIS
            )
        ) {
            false
        } else {
            lastOperationBackupCleanupEpochMillis = nowMillis
            true
        }
    }
    if (!shouldRun) return
    val cutoffMillis = saturatingEpochSubtract(nowMillis, OPERATION_BACKUP_RETENTION_MILLIS)
    val fileNames = try {
        fileSystem.listFiles(baseDirectory)
    } catch (e: CancellationException) {
        throw e
    } catch (error: Throwable) {
        Logger.w(
            "SavedThreadRepository",
            "Failed to list files for backup cleanup in $baseDirectory: ${error.message}"
        )
        return
    }

    val maxTargets = OPERATION_BACKUP_CLEANUP_MAX_DELETIONS_PER_RUN
    val targets = mutableListOf<Pair<String, Long>>()
    var staleBackupCount = 0

    fun insertByTimestampAscending(candidate: Pair<String, Long>) {
        var insertIndex = targets.size
        for (index in targets.indices) {
            if (candidate.second < targets[index].second) {
                insertIndex = index
                break
            }
        }
        targets.add(insertIndex, candidate)
    }

    fileNames.asSequence().take(OPERATION_BACKUP_CLEANUP_MAX_SCANNED_FILES).forEach { fileName ->
        val timestamp = extractSavedThreadOperationBackupTimestamp(fileName) ?: return@forEach
        if (timestamp >= cutoffMillis) return@forEach
        staleBackupCount += 1
        val candidate = fileName to timestamp
        if (targets.size < maxTargets) {
            insertByTimestampAscending(candidate)
            return@forEach
        }
        val newestSelectedTimestamp = targets.lastOrNull()?.second ?: return@forEach
        if (timestamp >= newestSelectedTimestamp) return@forEach
        targets.removeAt(targets.lastIndex)
        insertByTimestampAscending(candidate)
    }
    if (staleBackupCount == 0 || targets.isEmpty()) return

    var deleteFailureCount = 0
    targets.forEach { (fileName, _) ->
        deletePath(fileName).onFailure { error ->
            deleteFailureCount += 1
            if (deleteFailureCount > OPERATION_BACKUP_CLEANUP_ERROR_LOG_LIMIT) return@onFailure
            Logger.w(
                "SavedThreadRepository",
                "Failed to delete stale operation backup $fileName: ${error.message}"
            )
        }
    }

    if (deleteFailureCount > OPERATION_BACKUP_CLEANUP_ERROR_LOG_LIMIT) {
        Logger.w(
            "SavedThreadRepository",
            "Suppressed ${deleteFailureCount - OPERATION_BACKUP_CLEANUP_ERROR_LOG_LIMIT} stale backup cleanup errors"
        )
    }
    val remainingStaleCount = staleBackupCount - targets.size
    if (remainingStaleCount > 0) {
        Logger.i(
            "SavedThreadRepository",
            "Stale operation backups remain: $remainingStaleCount (cleanup cap=$OPERATION_BACKUP_CLEANUP_MAX_DELETIONS_PER_RUN)"
        )
    }
}

internal fun extractSavedThreadOperationBackupTimestamp(fileName: String): Long? {
    if (!fileName.startsWith(OPERATION_BACKUP_FILE_PREFIX)) return null
    val suffix = when {
        fileName.endsWith(OPERATION_BACKUP_THREAD_DELETE_SUFFIX) -> OPERATION_BACKUP_THREAD_DELETE_SUFFIX
        fileName.endsWith(OPERATION_BACKUP_ALL_DELETE_SUFFIX) -> OPERATION_BACKUP_ALL_DELETE_SUFFIX
        else -> return null
    }
    val timestampPart = fileName
        .removePrefix(OPERATION_BACKUP_FILE_PREFIX)
        .removeSuffix(suffix)
    // "<time>", or "<time>-2" … "<time>-w<random>" when a backup of that time was there (writeNewDeleteBackup).
    return timestampPart.substringBefore('-').toLongOrNull()
}

/**
 * Writes a delete's backup kept for recovery as a new file, never over one kept earlier: two deletes kept in one
 * millisecond, or under a clock set back, named the same file, and the later one replaced the earlier recovery copy.
 */
internal suspend fun SavedThreadRepository.writeNewDeleteBackup(backupPath: String, content: String): Result<String> =
    runSuspendCatchingPreservingCancellation {
        val suffix = listOf(OPERATION_BACKUP_THREAD_DELETE_SUFFIX, OPERATION_BACKUP_ALL_DELETE_SUFFIX).first { backupPath.endsWith(it) }
        val stem = backupPath.removeSuffix(suffix)
        val bytes = content.encodeToByteArray()
        fileSystem.writeNewFile(
            resolvedSaveLocation, "", stem, suffix.removePrefix("."),
            listOf(backupPath) + (2..DELETE_BACKUP_NAME_TRIES).map { "$stem-$it$suffix" },
        ) { sink -> sink.write(bytes, 0, bytes.size) }
    }

private const val DELETE_BACKUP_NAME_TRIES = 8

internal fun isPathAlreadyDeleted(error: Throwable?): Boolean {
    val message = error?.message?.lowercase().orEmpty()
    if (message.isBlank()) return false
    return message.contains("not found") ||
        message.contains("no such file") ||
        message.contains("does not exist") ||
        message.contains("cannot find")
}
