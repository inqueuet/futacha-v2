@file:MustUseReturnValues

package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.toCompatHistoryEntry
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.state.AppStateStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * What a deletion of history rows did. The rows and their saved copies are told apart: a deletion that wrote nothing, or
 * that left saved copies (which a recovery can bring back), was reported as done by the AI and by the modes' "delete
 * all". Each caller says each case, with no `else`.
 */
internal sealed interface HistoryDeletion {
    /** The rows and every saved copy of them are gone. */
    data object Done : HistoryDeletion

    /** The history could not be written: nothing was deleted. */
    data object NotWritten : HistoryDeletion

    /** The rows are gone; copies of some of them are left ([failures], one per store or repository that failed). */
    data class SavedCopiesLeft(val failures: List<Throwable>) : HistoryDeletion
}

/** Said when the history could not be written ([HistoryDeletion.NotWritten]). */
internal const val HISTORY_DELETION_NOT_WRITTEN_MESSAGE = "履歴を保存できなかったため、削除していません"

/** Said when the rows went and saved copies stayed ([HistoryDeletion.SavedCopiesLeft]). */
internal const val HISTORY_DELETION_COPIES_LEFT_MESSAGE = "履歴は削除しましたが、保存した本文の一部を消せませんでした"

/**
 * Every one of [steps] made, whatever became of the one before; the failures. The rows are gone by then, so a step that
 * ended the deletion left the saved copies with nothing on screen to delete them by.
 */
private suspend fun failuresOf(vararg steps: suspend () -> Unit): List<Throwable> =
    steps.mapNotNull { step -> com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { step() }.exceptionOrNull() }

/** The saved copies of every repository given, deleted with [purge]; the failures of those that failed. */
private suspend fun purgeSavedCopies(
    repositories: List<SavedThreadRepository?>,
    /** Of the steps before ([failuresOf]). */
    earlier: List<Throwable>,
    purge: suspend (SavedThreadRepository) -> Result<Unit>,
): HistoryDeletion {
    val failures = earlier + repositories.filterNotNull().distinct().mapNotNull { repository -> purge(repository).exceptionOrNull() }
    return if (failures.isEmpty()) HistoryDeletion.Done else HistoryDeletion.SavedCopiesLeft(failures)
}

@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun dismissHistoryEntry(
    stateStore: AppStateStore,
    autoSavedThreadRepository: SavedThreadRepository?,
    importedHistoryRepository: SavedThreadRepository? = null,
    compatibilityStore: ClassicStore? = null,
    entry: ThreadHistoryEntry,
): HistoryDeletion = withContext(NonCancellable) {
    // Once started it goes to the end (audit F2, 2026-11-09): cancelled after the shared store's delete, the row stayed
    // in AppState while the shared store's tombstone kept it from coming back there.
    val resolvedBoardId = resolveHistoryEntryBoardId(entry)
    // AppState (the history's source) first: its tombstone is kept across restarts, so no copy can bring the row back
    // even if the shared store's step does not happen (plan 1-5, B2).
    // removeHistoryEntry cancels the matching delayed scroll write before the
    // durable mutation, so a disposed/current screen cannot recreate it.
    // Not written (told through lastStorageError): the row stays, so its other copies and saved files stay too.
    if (!stateStore.removeHistoryEntry(entry)) return@withContext HistoryDeletion.NotWritten
    val failures = failuresOf(
        { entry.toCompatHistoryEntry()?.let { compatibilityStore?.deleteHistory(it.canonicalUrl) } },
        { stateStore.removeSelfPostIdentifiersForThread(threadId = entry.threadId, boardId = resolvedBoardId) },
    )
    purgeSavedCopies(listOf(autoSavedThreadRepository, importedHistoryRepository), failures) { repository ->
        repository.purgeThreadStorage(threadId = entry.threadId, boardId = resolvedBoardId)
    }
}

/**
 * [dismissHistoryEntry] for several rows (ふたったー風's history deletion): the other modes' copy of each row (or the
 * start-up merge brings it back), the rows themselves in one write, the person's own post numbers and the auto-saved
 * copies. The shared store is read once and only rows it holds are deleted there.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun dismissHistoryEntries(
    stateStore: AppStateStore,
    autoSavedThreadRepository: SavedThreadRepository?,
    importedHistoryRepository: SavedThreadRepository? = null,
    compatibilityStore: ClassicStore? = null,
    entries: Collection<ThreadHistoryEntry>,
    removeFromState: Boolean = true,
): HistoryDeletion {
    if (entries.isEmpty()) return HistoryDeletion.Done
    // Once started it goes to the end (re-audit M27: cancelled half way, the other modes' rows were gone and this
    // mode's stayed), and each store is written once, not once per row.
    return withContext(NonCancellable) {
        // Not written (told through lastStorageError): the rows stay, so their other copies and saved files stay too.
        if (removeFromState && !stateStore.removeHistoryEntries(entries)) return@withContext HistoryDeletion.NotWritten
        val threads = entries.map { it.threadId to resolveHistoryEntryBoardId(it) }.distinct()
        val failures = failuresOf({
            // Every row asked for, not only those the shared store holds now (audit F3): a copy read before this
            // deletion must not bring the others back there.
            val wanted = entries.mapNotNullTo(LinkedHashSet()) { it.toCompatHistoryEntry()?.canonicalUrl }
            if (wanted.isNotEmpty()) compatibilityStore?.deleteHistories(wanted)
        }, { stateStore.removeSelfPostIdentifiersForThreads(threads) })
        purgeSavedCopies(listOf(autoSavedThreadRepository, importedHistoryRepository), failures) { repository ->
            if (threads.size == 1) {
                // One row: also the old and orphan folders of that thread, as ふたちゃ's own deletion does.
                val (threadId, boardId) = threads.single()
                repository.purgeThreadStorage(threadId = threadId, boardId = boardId)
            } else {
                // Many rows: one index rewrite and one folder scan per chunk (a scan per row made "すべて削除" slow),
                // finding every copy the deletion of one row finds. A chunk that fails as a whole is retried row
                // by row, every row of it; the first failure left is the answer.
                threads.chunked(DISMISS_HISTORY_PURGE_CHUNK_SIZE).flatMap { chunk ->
                    if (repository.purgeThreadsStorage(chunk).isSuccess) emptyList()
                    else chunk.mapNotNull { (threadId, boardId) ->
                        repository.purgeThreadStorage(threadId = threadId, boardId = boardId).exceptionOrNull()
                    }
                }.firstOrNull()?.let { Result.failure(it) } ?: Result.success(Unit)
            }
        }
    }
}

private const val DISMISS_HISTORY_PURGE_CHUNK_SIZE = 200

@com.valoser.futacha.shared.util.OutcomeOfARequest
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun clearHistory(
    stateStore: AppStateStore,
    autoSavedThreadRepository: SavedThreadRepository?,
    importedHistoryRepository: SavedThreadRepository? = null,
    compatibilityStore: ClassicStore? = null,
    onSkippedThreadsCleared: () -> Unit,
): HistoryDeletion = withContext(NonCancellable) {
    // Once started it goes to the end (audit B1, 2026-11-09): the callers' scopes (ふたばー風's "すべて削除", the AI,
    // としあき(仮)'s store tasks) can be cancelled by a mode switch after the shared store was cleared.
    stateStore.cancelAllPendingHistoryScrollUpdates()
    // Logical deletion is committed before potentially slow recursive I/O.
    // Background refresh metadata merges are existing-only and therefore
    // cannot repopulate the list while payload cleanup is running.
    // AppState first: its clear time is kept across restarts (plan 1-5, B2).
    // Not written (told through lastStorageError): the history stays, so the other copies and saved files stay too.
    if (!stateStore.clearHistory()) return@withContext HistoryDeletion.NotWritten
    val failures = failuresOf(
        { compatibilityStore?.clearHistory() },
        { stateStore.clearSelfPostIdentifiers() },
        { onSkippedThreadsCleared() },
    )
    purgeSavedCopies(listOf(autoSavedThreadRepository, importedHistoryRepository), failures) { repository -> repository.purgeAllStorage() }
}
