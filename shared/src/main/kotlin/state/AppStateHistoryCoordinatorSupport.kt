package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json

/**
 * What the history owner holds and how it reads and writes the rows. It has no lock of its own: only the owner's queue
 * ([AppStateHistoryOperations]) calls it, one operation at a time, from the read to the end of the write.
 *
 * It keeps only what was written ([committed]): a change is planned on it and replaces it only once its write ended
 * well. Before 2026-12-15 the cache was replaced while a change was being prepared, so a change cancelled before its
 * write, or refused by the disk while another was prepared on it, reached the disk through the next write.
 */
@MustUseReturnValues
internal class AppStateHistoryCoordinator(
    private val storage: PlatformStateStorage,
    private val historyFileStore: AppStateHistoryStore?,
    private val json: Json,
    private val tag: String,
    private val rethrowIfCancellation: (Throwable) -> Unit,
    /** The most rows the history holds; also the room an import has. */
    val maxEntries: Int = historyFileStore?.maxEntries ?: APP_STATE_HISTORY_MAX_ENTRIES,
    /**
     * Receives entries the size limit dropped, after the history without them was
     * written. It must not block: storage cleanup runs elsewhere.
     */
    private val onEntriesTrimmed: (List<ThreadHistoryEntry>) -> Unit = {}
) {
    /** The rows as last written or read; null when not read yet, or after a write whose outcome is not known. */
    private var committed: List<ThreadHistoryEntry>? = null

    /** The rows to plan on: what was written, else what the disk holds now. */
    suspend fun current(): HistoryRead {
        committed?.let { return HistoryRead.Read(it) }
        return try {
            val read = if (historyFileStore != null) {
                historyFileStore.readHistorySnapshot(clearLegacyHistoryJson = { storage.updateHistoryJson("[]") }) {
                    storage.historyJson.first()
                }
            } else {
                storage.historyJson.first()?.let { kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) { decodeAppStateHistory(it, json, tag) } }.orEmpty()
            }
            committed = read
            HistoryRead.Read(read)
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // any storage failure: unreadable now; a cancellation is rethrown
            rethrowIfCancellation(failure)
            Logger.e(tag, "Failed to read history state", failure)
            HistoryRead.Unavailable(failure)
        }
    }

    /** [updated] cut to the size limit, keeping [added] (rows this change brings in), with what the cut dropped. */
    fun bounded(updated: List<ThreadHistoryEntry>, added: Set<String>): Pair<List<ThreadHistoryEntry>, List<ThreadHistoryEntry>> {
        val bounded = trimAppStateHistoryToLimit(updated, maxEntries, added)
        if (bounded.size == updated.size) return bounded to emptyList()
        Logger.i(tag, "Dropped ${updated.size - bounded.size} oldest history entries beyond the $maxEntries limit")
        val keptKeys = bounded.mapTo(HashSet(), ::historyEntryIdentity)
        return bounded to updated.filter { entry -> historyEntryIdentity(entry).let { it.isNotBlank() && it !in keptKeys } }
    }

    /**
     * Writes [history] and keeps it as [committed]. A failure leaves nothing kept (the next operation reads the disk
     * again: the write may have reached it or not) and is thrown.
     */
    suspend fun write(history: List<ThreadHistoryEntry>) {
        committed = null
        if (historyFileStore != null) {
            historyFileStore.persistHistorySnapshot(history)
            if (history.isEmpty()) {
                // Keep an explicit empty legacy value. If the split manifest is later damaged or removed, startup must
                // not migrate an old history_json payload back.
                storage.updateHistoryJson("[]")
            }
        } else {
            val (encoded, _) = encodeAppStateHistoryMeasured(history, json)
            storage.updateHistoryJson(encoded)
        }
        committed = history
    }

    fun reportTrimmed(trimmed: List<ThreadHistoryEntry>) {
        if (trimmed.isEmpty()) return
        runCatching { onEntriesTrimmed(trimmed.toList()) }.onFailure { error ->
            Logger.w(tag, "Failed to schedule cleanup of trimmed history entries: ${error.message}")
        }
    }
}

/** The history as read: the rows, or that they could not be read now (never an empty history). */
internal sealed interface HistoryRead {
    data class Read(val rows: List<ThreadHistoryEntry>) : HistoryRead
    data class Unavailable(val reason: Throwable) : HistoryRead
}

/**
 * What a history change did. Only [Committed] and [Unchanged] say the history is as asked; what follows a change (the
 * other store's copy, own post numbers, saved threads, copies holding history) runs only on them. Handled with `when`
 * and no `else`.
 */
internal sealed interface HistoryChange<out T> {
    /** Written; [written] is the history now on disk. */
    data class Committed<T>(val result: T, val written: List<ThreadHistoryEntry>) : HistoryChange<T>

    /** Nothing to write: the history read already was as asked ([result] when the plan had one). */
    data class Unchanged<T>(val result: T?) : HistoryChange<T>

    /** The history, or the kept deletions it needs, could not be read now: nothing was changed. */
    data class Unavailable(val reason: Throwable) : HistoryChange<Nothing>

    /** The write, or the deletions it needed first, failed or the owner was full: nothing was changed. */
    data class Refused(val reason: Throwable) : HistoryChange<Nothing>
}

/** Whether the history is as asked (the follow-ups may run). */
internal fun HistoryChange<*>.isDone(): Boolean = when (this) {
    is HistoryChange.Committed -> true
    is HistoryChange.Unchanged -> true
    is HistoryChange.Unavailable -> false
    is HistoryChange.Refused -> false
}

/** The reason a change was not done, null when it was. */
internal fun HistoryChange<*>.failure(): Throwable? = when (this) {
    is HistoryChange.Committed -> null
    is HistoryChange.Unchanged -> null
    is HistoryChange.Unavailable -> reason
    is HistoryChange.Refused -> reason
}
