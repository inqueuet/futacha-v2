package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.model.ThreadHistoryEntry
import kotlinx.coroutines.flow.StateFlow

/**
 * 12-S3 (design part 2, 3-4): where futacha's history is kept - the split files ([AppStateHistoryFileStore]), the
 * history tables ([com.valoser.futacha.shared.state.room.history.RoomHistoryStore]), or the choice between them by the
 * source's migration state ([com.valoser.futacha.shared.state.room.history.RoutedHistoryStore]). The same contract
 * for each: the snapshot is kept in memory, a write replaces the whole list, and [changes] moves once per write.
 */
internal interface AppStateHistoryStore {
    /** Write limit; history mutations trim to it before reaching this store. */
    val maxEntries: Int

    /** Moves once after each successful [persistHistorySnapshot]. */
    val changes: StateFlow<Long>

    /** The deletions kept across restarts, beside this store. */
    fun tombstonePersistence(): AppStateHistoryTombstonePersistence

    /**
     * The history, in order. [readLegacyHistoryJson] / [clearLegacyHistoryJson]: the old single-preference history
     * (history_json), read when nothing newer exists and emptied once what replaced it is verified.
     * Throws [AppStateHistoryUnavailableException] when the history cannot be read now (it is not an empty one).
     */
    suspend fun readHistorySnapshot(
        clearLegacyHistoryJson: (suspend () -> Unit)? = null,
        readLegacyHistoryJson: suspend () -> String?
    ): List<ThreadHistoryEntry>

    suspend fun persistHistorySnapshot(history: List<ThreadHistoryEntry>)
}
