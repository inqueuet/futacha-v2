package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.state.room.StoreFactory
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.network.BoardUrlResolver
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY

private const val TAG = "AutoSaveStorageMaintenance"

/**
 * Deletes the auto-saves of history entries dropped by the history size limit;
 * without this their folders stay on disk with nothing referencing them.
 */
internal fun buildTrimmedHistoryAutoSavePurger(
    fileSystem: FileSystem
): suspend (List<ThreadHistoryEntry>) -> Unit {
    // A separate instance is safe: purge cutoffs are shared by every instance of the
    // root, so a save running elsewhere is discarded instead of re-indexing the thread.
    val repository by lazy { StoreFactory.savedThreadRepository(fileSystem, baseDirectory = AUTO_SAVE_DIRECTORY) }
    return { entries -> purgeAutoSavesOfTrimmedHistory(repository, entries) }
}

internal suspend fun purgeAutoSavesOfTrimmedHistory(
    repository: SavedThreadRepository,
    entries: List<ThreadHistoryEntry>
) {
    fun identityOf(entry: ThreadHistoryEntry): Pair<String, String?> {
        val boardId = entry.boardId.trim().ifBlank {
            runCatching { BoardUrlResolver.resolveBoardSlug(entry.boardUrl) }.getOrDefault("")
        }.ifBlank { null }
        return entry.threadId to boardId
    }
    // One index rewrite per chunk rather than per entry. A chunk that fails as a whole is
    // retried entry by entry, so one bad folder does not keep the others from being deleted.
    entries.chunked(TRIMMED_HISTORY_PURGE_CHUNK_SIZE).forEach { chunk ->
        val identities = chunk.map(::identityOf)
        repository.purgeIndexedThreadsStorage(identities).onFailure { batchError ->
            Logger.w(TAG, "Failed to delete ${identities.size} trimmed auto-saves together, retrying one by one: ${batchError.message}")
            identities.forEach { (threadId, boardId) ->
                repository.purgeIndexedThreadStorage(threadId, boardId).onFailure { error ->
                    Logger.w(TAG, "Failed to delete auto-save of trimmed history $threadId: ${error.message}")
                }
            }
        }
    }
}

private const val TRIMMED_HISTORY_PURGE_CHUNK_SIZE = 200
