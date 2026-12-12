package com.valoser.futacha.shared.ui.board.boards

import androidx.compose.ui.Modifier
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.ui.board.BoardManagementScreenDependencies
import com.valoser.futacha.shared.ui.board.ResolvedScreenContext
import com.valoser.futacha.shared.ui.board.ResolvedScreenServiceDependencies
import com.valoser.futacha.shared.ui.board.ScreenContextOwner
import com.valoser.futacha.shared.ui.board.ScreenContract
import com.valoser.futacha.shared.ui.board.ScreenHistoryCallbacks
import com.valoser.futacha.shared.ui.board.ScreenPreferencesCallbacks
import com.valoser.futacha.shared.ui.board.ScreenPreferencesState
import com.valoser.futacha.shared.ui.board.autoSavedThreadRepository
import com.valoser.futacha.shared.ui.board.buildScreenContract
import com.valoser.futacha.shared.ui.board.cookieRepository
import com.valoser.futacha.shared.ui.board.fileSystem
import com.valoser.futacha.shared.ui.board.history
import com.valoser.futacha.shared.ui.board.historyCallbacks
import com.valoser.futacha.shared.ui.board.onHistoryCleared
import com.valoser.futacha.shared.ui.board.onHistoryEntryDismissed
import com.valoser.futacha.shared.ui.board.onHistoryEntrySelected
import com.valoser.futacha.shared.ui.board.onHistoryExport
import com.valoser.futacha.shared.ui.board.onHistoryImport
import com.valoser.futacha.shared.ui.board.onHistoryRefresh
import com.valoser.futacha.shared.ui.board.preferencesCallbacks
import com.valoser.futacha.shared.ui.board.preferencesState
import com.valoser.futacha.shared.ui.board.resolveScreenContext
import com.valoser.futacha.shared.ui.board.resolveScreenServiceDependencies
import com.valoser.futacha.shared.ui.board.withOverrides

internal data class BoardManagementScreenContentArgs(
    val boards: List<BoardSummary>,
    val onBoardSelected: (BoardSummary) -> Unit,
    val onAddBoard: suspend (String, String) -> Boolean,
    val onMenuAction: (BoardManagementMenuAction) -> Unit,
    val onBoardDeleted: suspend (BoardSummary) -> Boolean,
    val onBoardsReordered: suspend (List<BoardSummary>) -> Boolean,
    override val screenContext: ResolvedScreenContext,
    val dependencies: ResolvedScreenServiceDependencies,
    val aiCommand: FutachaAiCommand?,
    val onAiCommandConsumed: (FutachaAiCommand) -> Unit,
    val modifier: Modifier
) : ScreenContextOwner

internal fun resolveBoardManagementScreenDependencies(
    dependencies: BoardManagementScreenDependencies = BoardManagementScreenDependencies(),
    autoSavedThreadRepository: com.valoser.futacha.shared.repository.SavedThreadRepository? = dependencies.autoSavedThreadRepository,
    cookieRepository: com.valoser.futacha.shared.repository.CookieRepository? = dependencies.cookieRepository,
    fileSystem: com.valoser.futacha.shared.util.FileSystem? = dependencies.fileSystem
): ResolvedScreenServiceDependencies {
    return resolveScreenServiceDependencies(
        dependencies = dependencies.services,
        autoSavedThreadRepository = autoSavedThreadRepository,
        cookieRepository = cookieRepository,
        fileSystem = fileSystem
    )
}

internal fun assembleBoardManagementScreenContentArgs(
    boards: List<BoardSummary>,
    onBoardSelected: (BoardSummary) -> Unit,
    onAddBoard: suspend (String, String) -> Boolean,
    onMenuAction: (BoardManagementMenuAction) -> Unit,
    onBoardDeleted: suspend (BoardSummary) -> Boolean,
    onBoardsReordered: suspend (List<BoardSummary>) -> Boolean,
    screenContext: ResolvedScreenContext,
    dependencies: ResolvedScreenServiceDependencies,
    aiCommand: FutachaAiCommand? = null,
    onAiCommandConsumed: (FutachaAiCommand) -> Unit = {},
    modifier: Modifier = Modifier
): BoardManagementScreenContentArgs {
    return BoardManagementScreenContentArgs(
        boards = boards,
        onBoardSelected = onBoardSelected,
        onAddBoard = onAddBoard,
        onMenuAction = onMenuAction,
        onBoardDeleted = onBoardDeleted,
        onBoardsReordered = onBoardsReordered,
        screenContext = screenContext,
        dependencies = dependencies,
        aiCommand = aiCommand,
        onAiCommandConsumed = onAiCommandConsumed,
        modifier = modifier
    )
}

internal fun buildBoardManagementScreenContentArgsFromContract(
    boards: List<BoardSummary>,
    screenContract: ScreenContract,
    onBoardSelected: (BoardSummary) -> Unit,
    onAddBoard: suspend (String, String) -> Boolean,
    onMenuAction: (BoardManagementMenuAction) -> Unit,
    modifier: Modifier = Modifier,
    onBoardDeleted: suspend (BoardSummary) -> Boolean = { true },
    onBoardsReordered: suspend (List<BoardSummary>) -> Boolean = { true },
    dependencies: BoardManagementScreenDependencies = BoardManagementScreenDependencies(),
    aiCommand: FutachaAiCommand? = null,
    onAiCommandConsumed: (FutachaAiCommand) -> Unit = {}
): BoardManagementScreenContentArgs {
    return assembleBoardManagementScreenContentArgs(
        boards = boards,
        onBoardSelected = onBoardSelected,
        onAddBoard = onAddBoard,
        onMenuAction = onMenuAction,
        onBoardDeleted = onBoardDeleted,
        onBoardsReordered = onBoardsReordered,
        screenContext = resolveScreenContext(screenContract),
        dependencies = resolveBoardManagementScreenDependencies(
            dependencies = dependencies
        ),
        aiCommand = aiCommand,
        onAiCommandConsumed = onAiCommandConsumed,
        modifier = modifier
    )
}

internal fun buildBoardManagementScreenContentArgs(
    boards: List<BoardSummary>,
    history: List<ThreadHistoryEntry>,
    onBoardSelected: (BoardSummary) -> Unit,
    onAddBoard: suspend (String, String) -> Boolean,
    onMenuAction: (BoardManagementMenuAction) -> Unit,
    historyCallbacks: ScreenHistoryCallbacks = ScreenHistoryCallbacks(),
    onHistoryEntrySelected: (ThreadHistoryEntry) -> Unit = historyCallbacks.onHistoryEntrySelected,
    onHistoryRefresh: suspend () -> Unit = historyCallbacks.onHistoryRefresh,
    onHistoryExport: suspend () -> String = historyCallbacks.onHistoryExport,
    onHistoryImport: suspend () -> String = historyCallbacks.onHistoryImport,
    modifier: Modifier = Modifier,
    onHistoryEntryDismissed: (ThreadHistoryEntry) -> Unit = historyCallbacks.onHistoryEntryDismissed,
    onHistoryCleared: () -> Unit = historyCallbacks.onHistoryCleared,
    onBoardDeleted: suspend (BoardSummary) -> Boolean = { true },
    onBoardsReordered: suspend (List<BoardSummary>) -> Boolean = { true },
    dependencies: BoardManagementScreenDependencies = BoardManagementScreenDependencies(),
    cookieRepository: com.valoser.futacha.shared.repository.CookieRepository? = dependencies.cookieRepository,
    preferencesState: ScreenPreferencesState,
    preferencesCallbacks: ScreenPreferencesCallbacks = ScreenPreferencesCallbacks(),
    fileSystem: com.valoser.futacha.shared.util.FileSystem? = dependencies.fileSystem,
    autoSavedThreadRepository: com.valoser.futacha.shared.repository.SavedThreadRepository? = dependencies.autoSavedThreadRepository,
    aiCommand: FutachaAiCommand? = null,
    onAiCommandConsumed: (FutachaAiCommand) -> Unit = {}
): BoardManagementScreenContentArgs {
    return buildBoardManagementScreenContentArgsFromContract(
        boards = boards,
        screenContract = buildScreenContract(
            history = history,
            historyCallbacks = historyCallbacks,
            onHistoryEntrySelected = onHistoryEntrySelected,
            onHistoryEntryDismissed = onHistoryEntryDismissed,
            onHistoryCleared = onHistoryCleared,
            onHistoryRefresh = onHistoryRefresh,
            onHistoryExport = onHistoryExport,
            onHistoryImport = onHistoryImport,
            preferencesState = preferencesState,
            preferencesCallbacks = preferencesCallbacks
        ),
        onBoardSelected = onBoardSelected,
        onAddBoard = onAddBoard,
        onMenuAction = onMenuAction,
        modifier = modifier,
        onBoardDeleted = onBoardDeleted,
        onBoardsReordered = onBoardsReordered,
        dependencies = dependencies.withOverrides(
            cookieRepository = cookieRepository,
            fileSystem = fileSystem,
            autoSavedThreadRepository = autoSavedThreadRepository
        ),
        aiCommand = aiCommand,
        onAiCommandConsumed = onAiCommandConsumed
    )
}
