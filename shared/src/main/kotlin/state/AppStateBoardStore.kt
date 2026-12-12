package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.model.BoardSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

/**
 * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §4): where the AppState board list is kept in this process, decided once
 * after the user's database opened ([AppStateBoardStore.start]), as the history's store is.
 */
sealed interface AppStateBoardRoute {
    /** Today's DataStore `boards_json` and today's sync (a file at 14 for this start, or the import failed). */
    data object DataStore : AppStateBoardRoute

    /** compat_board's rows: the board passes run in the compatibility store. */
    class Table(val table: AppStateBoardTable) : AppStateBoardRoute

    /**
     * Not decided in this process (the database failed this time): whether the boards were imported is unknown, so
     * the DataStore path is not taken either (NEW-1). No list is shown, no sync and no seed run; the next start
     * chooses again.
     */
    class Unavailable(val reason: Throwable) : AppStateBoardRoute
}

/** The AppState board list on the table (RoomBoardStore): only the compatibility store's functions. */
interface AppStateBoardTable {
    /** The list once loaded; no empty placeholder before it. */
    val boards: Flow<List<BoardSummary>>

    /** Today's `boards_json` of `[]`: the list is empty and was written (`app.boards.initialized`). */
    val explicitlyEmpty: Flow<Boolean>

    /** A pass's AppState write refused over the limits (design §2-2): told as today's `updateBoards` failure. */
    val writeFailures: Flow<Throwable>

    /** Today's `setBoards`: always written. Throws on a failure. */
    suspend fun set(boards: List<BoardSummary>)

    /** Today's `updateBoards`: nothing written when nothing changed. Throws on a failure. */
    suspend fun update(transform: (List<BoardSummary>) -> List<BoardSummary>)

    /** The first screen's seed: [defaults] on a list never written, [repair] of a stored list otherwise. */
    suspend fun seed(defaults: List<BoardSummary>, repair: (List<BoardSummary>) -> List<BoardSummary>)
}

interface AppStateBoardStore {
    /** Starts the choice (once; later calls do nothing). The app starts it after the gate, tests on their own. */
    fun start(scope: CoroutineScope)

    /** Waits for the choice. */
    suspend fun route(): AppStateBoardRoute
}
