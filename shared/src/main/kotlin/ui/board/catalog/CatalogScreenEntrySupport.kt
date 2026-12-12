package com.valoser.futacha.shared.ui.board.catalog

import androidx.compose.ui.Modifier
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.ui.board.CatalogScreenDependencies
import com.valoser.futacha.shared.ui.board.ResolvedBoardRepositoryScreenDependencies
import com.valoser.futacha.shared.ui.board.ResolvedScreenContext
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
import com.valoser.futacha.shared.ui.board.httpClient
import com.valoser.futacha.shared.ui.board.onHistoryCleared
import com.valoser.futacha.shared.ui.board.onHistoryEntryDismissed
import com.valoser.futacha.shared.ui.board.onHistoryEntrySelected
import com.valoser.futacha.shared.ui.board.onHistoryEntryUpdated
import com.valoser.futacha.shared.ui.board.onHistoryRefresh
import com.valoser.futacha.shared.ui.board.preferencesCallbacks
import com.valoser.futacha.shared.ui.board.preferencesState
import com.valoser.futacha.shared.ui.board.resolveBoardRepositoryScreenDependencies
import com.valoser.futacha.shared.ui.board.resolveScreenContext
import com.valoser.futacha.shared.ui.board.stateStore
import com.valoser.futacha.shared.ui.board.withOverrides

internal typealias CatalogScreenResolvedDependencies = ResolvedBoardRepositoryScreenDependencies

internal data class CatalogScreenContentArgs(
    val board: BoardSummary?,
    val onBack: () -> Unit,
    val onThreadSelected: (CatalogItem) -> Unit,
    override val screenContext: ResolvedScreenContext,
    val dependencies: CatalogScreenResolvedDependencies,
    val resolveCatalogHeadMetadata: Boolean,
    val aiCommand: FutachaAiCommand?,
    val onAiCommandConsumed: (FutachaAiCommand) -> Unit,
    val modifier: Modifier
) : ScreenContextOwner

internal fun resolveCatalogScreenDependencies(
    dependencies: CatalogScreenDependencies = CatalogScreenDependencies(),
    repository: BoardRepository? = dependencies.repository,
    stateStore: com.valoser.futacha.shared.state.AppStateStore? = dependencies.stateStore,
    autoSavedThreadRepository: com.valoser.futacha.shared.repository.SavedThreadRepository? = dependencies.autoSavedThreadRepository,
    cookieRepository: com.valoser.futacha.shared.repository.CookieRepository? = dependencies.cookieRepository,
    fileSystem: com.valoser.futacha.shared.util.FileSystem? = dependencies.fileSystem,
    httpClient: FutachaHttp? = dependencies.httpClient
): CatalogScreenResolvedDependencies {
    return resolveBoardRepositoryScreenDependencies(
        repository = repository,
        dependencies = dependencies.services,
        stateStore = stateStore,
        autoSavedThreadRepository = autoSavedThreadRepository,
        cookieRepository = cookieRepository,
        fileSystem = fileSystem,
        httpClient = httpClient
    )
}

internal fun assembleCatalogScreenContentArgs(
    board: BoardSummary?,
    onBack: () -> Unit,
    onThreadSelected: (CatalogItem) -> Unit,
    screenContext: ResolvedScreenContext,
    dependencies: CatalogScreenResolvedDependencies,
    resolveCatalogHeadMetadata: Boolean = true,
    aiCommand: FutachaAiCommand? = null,
    onAiCommandConsumed: (FutachaAiCommand) -> Unit = {},
    modifier: Modifier = Modifier
): CatalogScreenContentArgs {
    return CatalogScreenContentArgs(
        board = board,
        onBack = onBack,
        onThreadSelected = onThreadSelected,
        screenContext = screenContext,
        dependencies = dependencies,
        resolveCatalogHeadMetadata = resolveCatalogHeadMetadata,
        aiCommand = aiCommand,
        onAiCommandConsumed = onAiCommandConsumed,
        modifier = modifier
    )
}

internal fun buildCatalogScreenContentArgsFromContract(
    board: BoardSummary?,
    screenContract: ScreenContract,
    onBack: () -> Unit,
    onThreadSelected: (CatalogItem) -> Unit,
    dependencies: CatalogScreenDependencies = CatalogScreenDependencies(),
    aiCommand: FutachaAiCommand? = null,
    onAiCommandConsumed: (FutachaAiCommand) -> Unit = {},
    modifier: Modifier = Modifier
): CatalogScreenContentArgs {
    return assembleCatalogScreenContentArgs(
        board = board,
        onBack = onBack,
        onThreadSelected = onThreadSelected,
        screenContext = resolveScreenContext(screenContract),
        dependencies = resolveCatalogScreenDependencies(
            dependencies = dependencies
        ),
        resolveCatalogHeadMetadata = dependencies.resolveCatalogHeadMetadata,
        aiCommand = aiCommand,
        onAiCommandConsumed = onAiCommandConsumed,
        modifier = modifier
    )
}

internal fun buildCatalogScreenContentArgs(
    board: BoardSummary?,
    history: List<ThreadHistoryEntry>,
    onBack: () -> Unit,
    onThreadSelected: (CatalogItem) -> Unit,
    historyCallbacks: ScreenHistoryCallbacks = ScreenHistoryCallbacks(),
    onHistoryEntrySelected: (ThreadHistoryEntry) -> Unit = historyCallbacks.onHistoryEntrySelected,
    onHistoryEntryDismissed: (ThreadHistoryEntry) -> Unit = historyCallbacks.onHistoryEntryDismissed,
    onHistoryEntryUpdated: (ThreadHistoryEntry) -> Unit = historyCallbacks.onHistoryEntryUpdated,
    onHistoryRefresh: suspend () -> Unit = historyCallbacks.onHistoryRefresh,
    onHistoryCleared: () -> Unit = historyCallbacks.onHistoryCleared,
    dependencies: CatalogScreenDependencies = CatalogScreenDependencies(),
    repository: BoardRepository? = dependencies.repository,
    stateStore: com.valoser.futacha.shared.state.AppStateStore? = dependencies.stateStore,
    autoSavedThreadRepository: com.valoser.futacha.shared.repository.SavedThreadRepository? = dependencies.autoSavedThreadRepository,
    cookieRepository: com.valoser.futacha.shared.repository.CookieRepository? = dependencies.cookieRepository,
    preferencesState: ScreenPreferencesState,
    preferencesCallbacks: ScreenPreferencesCallbacks = ScreenPreferencesCallbacks(),
    fileSystem: com.valoser.futacha.shared.util.FileSystem? = dependencies.fileSystem,
    aiCommand: FutachaAiCommand? = null,
    onAiCommandConsumed: (FutachaAiCommand) -> Unit = {},
    modifier: Modifier = Modifier,
    httpClient: FutachaHttp? = dependencies.httpClient
): CatalogScreenContentArgs {
    return buildCatalogScreenContentArgsFromContract(
        board = board,
        screenContract = buildScreenContract(
            history = history,
            historyCallbacks = historyCallbacks,
            onHistoryEntrySelected = onHistoryEntrySelected,
            onHistoryEntryDismissed = onHistoryEntryDismissed,
            onHistoryCleared = onHistoryCleared,
            onHistoryEntryUpdated = onHistoryEntryUpdated,
            onHistoryRefresh = onHistoryRefresh,
            preferencesState = preferencesState,
            preferencesCallbacks = preferencesCallbacks
        ),
        onBack = onBack,
        onThreadSelected = onThreadSelected,
        dependencies = dependencies.withOverrides(
            repository = repository,
            stateStore = stateStore,
            autoSavedThreadRepository = autoSavedThreadRepository,
            cookieRepository = cookieRepository,
            fileSystem = fileSystem,
            httpClient = httpClient
        ),
        aiCommand = aiCommand,
        onAiCommandConsumed = onAiCommandConsumed,
        modifier = modifier
    )
}
