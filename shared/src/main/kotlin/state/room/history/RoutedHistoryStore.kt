package com.valoser.futacha.shared.state.room.history

import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.AppStateHistoryTombstonePersistence
import com.valoser.futacha.shared.state.PersistedOtherModeOpens
import com.valoser.futacha.shared.state.PersistedHistoryTombstones
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 12-S3 (design part 2, 1-3's table and 3-4): futacha's history store, chosen by the source's state the first time it
 * is needed - after the compatibility database's gate opened, so nothing reads or writes the history before the
 * choice (the shared-history copy from としあき(仮) cannot meet an empty history meanwhile):
 *
 * - not imported (the database at 14, an import that failed or gave up): the files ([fileStore]);
 * - imported (room_import has the mark): the tables. The files are never read again then, even when they were not
 *   moved aside yet.
 *
 * [choose] throwing (the database stopped or failed to open) chooses nothing: the read fails as an unavailable history
 * and the next one tries again. Every write goes through here, so [changes] moves once per write as before.
 */
internal class RoutedHistoryStore(
    override val maxEntries: Int,
    private val choose: suspend () -> AppStateHistoryStore,
) : AppStateHistoryStore {
    private val choosing = Mutex()
    @Volatile private var chosen: AppStateHistoryStore? = null
    @Volatile private var chosenTombstones: AppStateHistoryTombstonePersistence? = null
    private val _changes = MutableStateFlow(0L)
    override val changes: StateFlow<Long> = _changes

    /** The store in use once chosen; null before. */
    val current: AppStateHistoryStore? get() = chosen

    suspend fun store(): AppStateHistoryStore = chosen ?: choosing.withLock {
        chosen ?: when (val store = choose()) {
            // Not kept: the next read chooses again, once the first start's seed is there.
            is ProvisionalHistoryStore -> store.files
            else -> store.also {
                chosenTombstones = it.tombstonePersistence()
                chosen = it
            }
        }
    }

    override fun tombstonePersistence(): AppStateHistoryTombstonePersistence = object : AppStateHistoryTombstonePersistence {
        override suspend fun read(): PersistedHistoryTombstones = tombstones().read()
        override suspend fun write(tombstones: PersistedHistoryTombstones) = tombstones().write(tombstones)
        override suspend fun readOtherModeOpens() = tombstones().readOtherModeOpens()
        override suspend fun writeOtherModeOpens(opens: PersistedOtherModeOpens) = tombstones().writeOtherModeOpens(opens)
    }

    private suspend fun tombstones(): AppStateHistoryTombstonePersistence {
        val store = store()
        return chosenTombstones ?: store.tombstonePersistence()
    }

    override suspend fun readHistorySnapshot(
        clearLegacyHistoryJson: (suspend () -> Unit)?,
        readLegacyHistoryJson: suspend () -> String?
    ): List<ThreadHistoryEntry> = store().readHistorySnapshot(clearLegacyHistoryJson, readLegacyHistoryJson)

    override suspend fun persistHistorySnapshot(history: List<ThreadHistoryEntry>) {
        try {
            store().persistHistorySnapshot(history)
        } finally {
            // Every write tells the readers, whatever happened to its caller: a write done while the caller was
            // cancelled (its answer dropped) or one that failed part way may have changed the history, and a read too
            // many costs little. Moved in one step: two writers never count one.
            _changes.update { it + 1L }
        }
    }
}

/**
 * The 12-S3 fix (fresh install): the choice when the history's source does not exist yet - no history_json preference
 * and none of the history's files - so the first start's seed (AppStateStore.seedIfEmpty, run from the UI) is not
 * written. Nothing is imported or marked: [RoutedHistoryStore] reads [files] this time without keeping the choice, as
 * the files' store does not keep its provisional empty history, and the read after the seed imports it.
 */
internal class ProvisionalHistoryStore(val files: AppStateHistoryStore) : AppStateHistoryStore by files

/**
 * 12-S3: the history import's state for the settings' notice (design 1-3's table: "移せていません" with the count, and
 * "もう一度試す" after [HistorySourceImporter.MAX_FAILURES]). Null while nothing failed.
 */
object HistoryImportStatus {
    data class Failure(val failures: Int, val gaveUp: Boolean)

    private val state = MutableStateFlow<Failure?>(null)
    val failure: StateFlow<Failure?> = state

    @Volatile internal var resetFailures: (suspend () -> Boolean)? = null

    internal fun report(outcome: HistorySourceImporter.Outcome) {
        state.value = when (outcome) {
            is HistorySourceImporter.Outcome.Failed -> Failure(outcome.failures, gaveUp = outcome.failures >= HistorySourceImporter.MAX_FAILURES)
            is HistorySourceImporter.Outcome.GaveUp -> Failure(outcome.failures, gaveUp = true)
            else -> null
        }
    }

    /** "もう一度試す": the count goes back to 0, so the next start tries again. False when there is nothing to reset. */
    suspend fun retry(): Boolean {
        val reset = resetFailures ?: return false
        if (!reset()) return false
        state.value = Failure(0, gaveUp = false)
        return true
    }

    /** One process-wide import at a time (the user's database is one file). */
    internal val importLock = Mutex()

    internal suspend fun <T> importing(block: suspend () -> T): T = importLock.withLock { block() }
}
