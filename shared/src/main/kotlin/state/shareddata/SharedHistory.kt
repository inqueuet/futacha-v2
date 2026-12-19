package com.valoser.futacha.shared.state.shareddata

import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.classicHistorySharedMetadata
import com.valoser.futacha.shared.classic.mergeCompatibilityHistory
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.historyThreadUrl
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch

/**
 * The history of the four modes as one list (plan B3, audit F4/G1): the AppState history (ふたちゃ, ふたばー風,
 * ふたったー風) and the compatibility history (としあき(仮)) are copied into each other for as long as any mode's screen is
 * shown, on every OS. Before, the AppState history reached としあき(仮) only while that mode was used (Android) or at
 * start-up and at a switch (iOS, desktop), so a thread read in one mode was missing in the other until then.
 *
 * Only additions and changes travel this way: neither direction deletes. A deletion travels by the tombstones each store
 * keeps (the AppState one across restarts since B2) and by the deletion functions writing both stores, so a copy read
 * before a deletion cannot bring the row back (each side skips a row not visited after its deletion). A thread opened
 * again after its deletion carries a newer visit time, which lifts the tombstone on both sides.
 *
 * Writes converge: a direction writes only what differs ([planModernHistoryImport][com.valoser.futacha.shared.classic.planModernHistoryImport]
 * returns nothing for a repeated import, [AppStateStore.updateHistory] skips an unchanged list), and the reading
 * positions, which each mode keeps for its own layout, neither trigger a copy nor are copied over.
 *
 * A failed pass is told through [onFailure]; the next change is copied as usual.
 */
/**
 * Applies the opens kept for としあき(仮)'s store: for each whose row this history holds now, its deletion there is
 * forgotten and the rows copied; then every one read is acknowledged (one whose row is gone, as after a failed write, is
 * dropped). A failure leaves them kept, for the next notice or start. Throws what failed (cancellation goes on).
 */
internal suspend fun applyOtherModeOpens(
    stateStore: AppStateStore,
    forgetDeletions: suspend (Collection<String>) -> Unit,
    copyRows: suspend (List<ThreadHistoryEntry>) -> Unit,
) {
    val kept = stateStore.otherModeOpens().getOrThrow()
    if (kept.isEmpty()) return
    val history = stateStore.readHistory()
    val held = history.mapNotNullTo(HashSet()) { it.historyThreadUrl() }
    val urls = kept.map { it.threadUrl }.filterTo(LinkedHashSet()) { it in held }
    if (urls.isNotEmpty()) {
        forgetDeletions(urls)
        copyRows(history)
    }
    stateStore.otherModeOpensApplied(kept).getOrThrow()
}

@OptIn(FlowPreview::class)
suspend fun synchronizeSharedHistory(
    stateStore: AppStateStore,
    compatibilityStore: ClassicStore,
    appStateHistory: Flow<List<ThreadHistoryEntry>> = stateStore.observedHistory,
    importDebounceMillis: Long = SHARED_HISTORY_IMPORT_DEBOUNCE_MILLIS,
    onFailure: (operation: String, failure: Throwable) -> Unit
): Unit = coroutineScope {
    suspend fun pass(operation: String, update: suspend () -> Unit) {
        runSuspendCatchingPreservingCancellation { update() }.onFailure { failure -> onFailure(operation, failure) }
    }
    launch {
        compatibilityStore.history
            .distinctUntilChangedBy(::classicHistorySharedMetadata)
            // Up to 20,000 rows are mapped and compared here, on every saved reading position: off the screen's thread (plan 1-6).
            .flowOn(Dispatchers.Default)
            .collect { compatHistory ->
                pass("compatibility history") {
                    val boards = stateStore.boards.first()
                    stateStore.updateHistory { current -> mergeCompatibilityHistory(current, compatHistory, boards) }
                }
            }
    }
    launch {
        // A row opened or brought in on purpose forgets its deletion in としあき(仮)'s store too (plan 1-5), then is copied
        // there at once: the times alone failed after a clock was set back, and the copy below waits for a change.
        // The notice only wakes it: what to apply is the kept list, read at the start too (opens made before this listens,
        // past the notice queue's size, before a restart, or whose apply failed are all in it).
        stateStore.historyOpens.onSubscription { emit(emptyList()) }.conflate().collect {
            pass("opened history") {
                applyOtherModeOpens(stateStore, compatibilityStore::forgetHistoryTombstones) { rows ->
                    val _ = compatibilityStore.importModernHistory(rows) // the count of rows copied; nothing to do with it
                }
            }
        }
    }
    launch {
        appStateHistory
            .distinctUntilChangedBy(::modernHistorySharedMetadata)
            .flowOn(Dispatchers.Default)
            // Opening and reading write the history often; one copy after it settles is enough.
            .debounce(importDebounceMillis)
            .collect { history -> pass("modern history") { compatibilityStore.importModernHistory(history) } }
    }
}

/**
 * After a settings backup restored history into the compatibility store (inside [withSharedBoardsRestore]): the AppState
 * history gets the rows at once, a row deleted earlier included (the person chose to restore it). The continuous copy
 * above skips a row deleted earlier, as it must for an old copy.
 */
suspend fun mergeRestoredHistoryIntoAppState(
    compatibilityStore: ClassicStore,
    stateStore: AppStateStore,
    restoredUrls: Set<String>
) {
    val compatHistory = compatibilityStore.history.first().filter { it.canonicalUrl in restoredUrls }
    if (compatHistory.isEmpty()) return
    val boards = stateStore.boards.first()
    stateStore.restoreHistory { current -> mergeCompatibilityHistory(current, compatHistory, boards) }
}

/** The AppState history's fields the compatibility history shares (not the reading positions: each mode keeps its own). */
internal data class ModernHistorySharedMetadata(
    val threadId: String,
    val boardId: String,
    val boardUrl: String,
    val boardName: String,
    val title: String,
    val titleImageUrl: String,
    val replyCount: Int,
    val lastVisitedEpochMillis: Long
)

internal fun modernHistorySharedMetadata(history: List<ThreadHistoryEntry>): List<ModernHistorySharedMetadata> =
    history.map { entry ->
        ModernHistorySharedMetadata(
            threadId = entry.threadId,
            boardId = entry.boardId,
            boardUrl = entry.boardUrl,
            boardName = entry.boardName,
            title = entry.title,
            titleImageUrl = entry.titleImageUrl,
            replyCount = entry.replyCount,
            lastVisitedEpochMillis = entry.lastVisitedEpochMillis
        )
    }

const val SHARED_HISTORY_IMPORT_DEBOUNCE_MILLIS = 500L
