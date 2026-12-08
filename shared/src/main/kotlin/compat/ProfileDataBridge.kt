package com.valoser.futacha.shared.compat

import com.valoser.futacha.shared.compat.shared.SharedBoardSide
import com.valoser.futacha.shared.compat.shared.synchronizeSharedBoards
import com.valoser.futacha.shared.compat.shared.synchronizeSharedHistory
import com.valoser.futacha.shared.state.AppStateBoardRoute
import com.valoser.futacha.shared.state.AppStateStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Android's continuous bridge of the boards and history between the AppState modes and としあき(仮), for as long
 * as the screen of the current mode is shown. The two profiles use different UI stores, but their boards,
 * history, and shared thread snapshots are one user dataset.
 *
 * A failed update is told through [onFailure] and the next change is bridged as usual (L96): one failure used
 * to stop the bridge until the Activity was made again, and a board deleted after that came back on the switch
 * to としあき(仮). The boards' record keeps a deletion until it is done, so the next change also completes one that
 * failed.
 */
suspend fun bridgeProfileBoardsAndHistory(
    stateStore: AppStateStore,
    compatibilityStore: CompatibilityStore,
    usesAppStateData: Boolean,
    onFailure: (operation: String, failure: Throwable) -> Unit
): Unit = coroutineScope {
    launch {
        // 12-S6 (design §4): nothing starts before the board store was chosen (a pass of the old path must not meet the
        // import). On a device whose boards were imported, the passes run in the compatibility store for the side this
        // screen sets (design §3-3); when the choice could not be made, no board sync runs this start.
        when (stateStore.boardRoute()) {
            AppStateBoardRoute.DataStore -> Unit
            is AppStateBoardRoute.Table -> {
                val store = compatibilityStore as com.valoser.futacha.compat.AndroidCompatibilityStore
                bridgeBoardsOnTable(store, SharedBoardSide.of(usesAppStateData)) { failure -> onFailure("boards", failure) }
                return@launch
            }
            is AppStateBoardRoute.Unavailable -> return@launch
        }
        // The boards of the two stores as one list (D-B1): joined, and only a deletion in the mode's own list takes a
        // board away (compat/shared/SharedBoards.kt). A board only the other store has is no longer deleted (D1).
        synchronizeSharedBoards(
            stateStore,
            compatibilityStore,
            SharedBoardSide.of(usesAppStateData),
            appStateBoards = stateStore.observedBoards
        ) { failure -> onFailure("boards", failure) }
    }
    launch {
        // 12-S7 (docs/v2-phase13-design-12-S7.md 6-2): nothing starts before the history's place was chosen (a pass must
        // not meet the import). The history of the four modes stays one list both ways (plan B3, SharedHistory.kt):
        // the same computation on either route; on the rows only the compatibility store's statements differ. When the
        // choice could not be made, no history sync runs this start.
        when (stateStore.historyRoute()) {
            com.valoser.futacha.shared.state.room.compat.HistoryRoute.Table,
            com.valoser.futacha.shared.state.room.compat.HistoryRoute.Sync -> Unit
            is com.valoser.futacha.shared.state.room.compat.HistoryRoute.Unavailable -> return@launch
        }
        synchronizeSharedHistory(stateStore, compatibilityStore, appStateHistory = stateStore.observedHistory, onFailure = onFailure)
    }
}

/**
 * 12-S6 (design §3-3): this screen's side set in the store with a new owner for as long as the screen's effect runs
 * (cleared only while that owner still holds it: a new Activity can set its side before the old one is gone); the
 * store's failed passes told as today's collectors told theirs.
 */
private suspend fun bridgeBoardsOnTable(
    store: com.valoser.futacha.compat.AndroidCompatibilityStore,
    side: SharedBoardSide,
    onFailure: (Throwable) -> Unit,
): Unit = holdBoardSide(store.boardPassFailures, store::setBoardSide, side, onFailure)

/**
 * Sets [side] for as long as this runs and passes [passFailures] on. A [setSide] that fails is told through [onFailure]
 * and the side is still held until the cancellation (audit 2026-12-08 S04-07): it was thrown up to MainActivity's
 * LaunchedEffect, which has no catch, and closed the app.
 */
internal suspend fun holdBoardSide(
    passFailures: kotlinx.coroutines.flow.Flow<Throwable>,
    setSide: suspend (SharedBoardSide?, Any) -> Unit,
    side: SharedBoardSide,
    onFailure: (Throwable) -> Unit,
): Unit = coroutineScope {
    val owner = Any()
    val failures = launch { passFailures.collect { onFailure(it) } }
    try {
        runCatching { setSide(side, owner) }.onFailure { failure ->
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            onFailure(failure)
        }
        awaitCancellation()
    } finally {
        failures.cancel()
        withContext(NonCancellable) { runCatching { setSide(null, owner) } }
    }
}
