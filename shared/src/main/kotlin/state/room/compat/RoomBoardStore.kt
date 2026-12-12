package com.valoser.futacha.shared.state.room.compat

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.state.AppStateBoardTable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §4, §6): the AppState board list on compat_board's rows. Only calls the
 * compatibility store's functions: it opens no database, runs no SQL and has no DAO, so every write goes through the
 * store's Mutex (the foreign-key window's invariant, CompatUserDataBackup). RoomBoardStoreSourceTest keeps it so.
 */
internal class RoomBoardStore(private val compat: AndroidCompatibilityStore) : AppStateBoardTable {
    override val boards: Flow<List<BoardSummary>> = compat.appBoards

    override val explicitlyEmpty: Flow<Boolean> =
        combine(compat.appBoards, compat.appBoardsInitialized) { boards, initialized -> boards.isEmpty() && initialized }
            .distinctUntilChanged()

    override val writeFailures: Flow<Throwable> = compat.appBoardWriteFailures

    override suspend fun set(boards: List<BoardSummary>) {
        compat.updateAppBoards(markUnchanged = true) { boards }
    }

    override suspend fun update(transform: (List<BoardSummary>) -> List<BoardSummary>) {
        compat.updateAppBoards(markUnchanged = false, transform = transform)
    }

    override suspend fun seed(defaults: List<BoardSummary>, repair: (List<BoardSummary>) -> List<BoardSummary>) {
        compat.seedAppBoards(defaults, repair)
    }
}
