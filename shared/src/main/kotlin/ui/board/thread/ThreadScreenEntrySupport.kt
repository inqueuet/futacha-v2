package com.valoser.futacha.shared.ui.board.thread

import androidx.compose.ui.Modifier
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.CoroutineScope
import com.valoser.futacha.shared.ui.board.ResolvedBoardRepositoryScreenDependencies
import com.valoser.futacha.shared.ui.board.ResolvedScreenContext
import com.valoser.futacha.shared.ui.board.ScreenContextOwner
import com.valoser.futacha.shared.ui.board.ScreenContract
import com.valoser.futacha.shared.ui.board.ScreenHistoryCallbacks
import com.valoser.futacha.shared.ui.board.ScreenPreferencesCallbacks
import com.valoser.futacha.shared.ui.board.ScreenPreferencesState
import com.valoser.futacha.shared.ui.board.ThreadScreenDependencies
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

internal typealias ThreadScreenResolvedDependencies = ResolvedBoardRepositoryScreenDependencies

internal data class ThreadScreenContentArgs(
    val board: BoardSummary,
    val threadId: String,
    val threadTitle: String?,
    val initialReplyCount: Int?,
    val threadUrlOverride: String?,
    val onBack: () -> Unit,
    val onScrollPositionPersist: (threadId: String, index: Int, offset: Int, postId: String?) -> Unit,
    val onScrollPositionPersistImmediately: (threadId: String, index: Int, offset: Int, postId: String?) -> Unit,
    override val screenContext: ResolvedScreenContext,
    val dependencies: ThreadScreenResolvedDependencies,
    val longRunningScope: com.valoser.futacha.shared.ui.LastingWork?,
    val onRegisteredThreadUrlClick: (String) -> Boolean,
    val aiCommand: FutachaAiCommand?,
    val onAiCommandConsumed: (FutachaAiCommand) -> Unit,
    val modifier: Modifier
) : ScreenContextOwner

internal fun resolveThreadScreenDependencies(
    dependencies: ThreadScreenDependencies = ThreadScreenDependencies(),
    repository: BoardRepository? = dependencies.repository,
    httpClient: FutachaHttp? = dependencies.httpClient,
    fileSystem: com.valoser.futacha.shared.util.FileSystem? = dependencies.fileSystem,
    cookieRepository: com.valoser.futacha.shared.repository.CookieRepository? = dependencies.cookieRepository,
    stateStore: com.valoser.futacha.shared.state.AppStateStore? = dependencies.stateStore,
    autoSavedThreadRepository: com.valoser.futacha.shared.repository.SavedThreadRepository? = dependencies.autoSavedThreadRepository
): ThreadScreenResolvedDependencies {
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

internal fun assembleThreadScreenContentArgs(
    board: BoardSummary,
    threadId: String,
    threadTitle: String?,
    initialReplyCount: Int?,
    threadUrlOverride: String?,
    onBack: () -> Unit,
    onScrollPositionPersist: (threadId: String, index: Int, offset: Int, postId: String?) -> Unit,
    onScrollPositionPersistImmediately: (threadId: String, index: Int, offset: Int, postId: String?) -> Unit,
    screenContext: ResolvedScreenContext,
    dependencies: ThreadScreenResolvedDependencies,
    longRunningScope: com.valoser.futacha.shared.ui.LastingWork? = null,
    onRegisteredThreadUrlClick: (String) -> Boolean,
    aiCommand: FutachaAiCommand? = null,
    onAiCommandConsumed: (FutachaAiCommand) -> Unit = {},
    modifier: Modifier = Modifier
): ThreadScreenContentArgs {
    return ThreadScreenContentArgs(
        board = board,
        threadId = threadId,
        threadTitle = threadTitle,
        initialReplyCount = initialReplyCount,
        threadUrlOverride = threadUrlOverride,
        onBack = onBack,
        onScrollPositionPersist = onScrollPositionPersist,
        onScrollPositionPersistImmediately = onScrollPositionPersistImmediately,
        screenContext = screenContext,
        dependencies = dependencies,
        longRunningScope = longRunningScope,
        onRegisteredThreadUrlClick = onRegisteredThreadUrlClick,
        aiCommand = aiCommand,
        onAiCommandConsumed = onAiCommandConsumed,
        modifier = modifier
    )
}

internal fun buildThreadScreenContentArgsFromContract(
    board: BoardSummary,
    screenContract: ScreenContract,
    threadId: String,
    threadTitle: String?,
    initialReplyCount: Int?,
    onBack: () -> Unit,
    onScrollPositionPersist: (threadId: String, index: Int, offset: Int, postId: String?) -> Unit = { _, _, _, _ -> },
    onScrollPositionPersistImmediately: (threadId: String, index: Int, offset: Int, postId: String?) -> Unit = { _, _, _, _ -> },
    threadUrlOverride: String? = null,
    dependencies: ThreadScreenDependencies = ThreadScreenDependencies(),
    onRegisteredThreadUrlClick: (String) -> Boolean = { false },
    aiCommand: FutachaAiCommand? = null,
    onAiCommandConsumed: (FutachaAiCommand) -> Unit = {},
    modifier: Modifier = Modifier
): ThreadScreenContentArgs {
    return assembleThreadScreenContentArgs(
        board = board,
        threadId = threadId,
        threadTitle = threadTitle,
        initialReplyCount = initialReplyCount,
        threadUrlOverride = threadUrlOverride,
        onBack = onBack,
        onScrollPositionPersist = onScrollPositionPersist,
        onScrollPositionPersistImmediately = onScrollPositionPersistImmediately,
        screenContext = resolveScreenContext(screenContract),
        dependencies = resolveThreadScreenDependencies(
            dependencies = dependencies
        ),
        longRunningScope = dependencies.longRunningScope,
        onRegisteredThreadUrlClick = onRegisteredThreadUrlClick,
        aiCommand = aiCommand,
        onAiCommandConsumed = onAiCommandConsumed,
        modifier = modifier
    )
}

internal fun buildThreadScreenContentArgs(
    board: BoardSummary,
    history: List<ThreadHistoryEntry>,
    threadId: String,
    threadTitle: String?,
    initialReplyCount: Int?,
    threadUrlOverride: String? = null,
    onBack: () -> Unit,
    historyCallbacks: ScreenHistoryCallbacks = ScreenHistoryCallbacks(),
    onHistoryEntrySelected: (ThreadHistoryEntry) -> Unit = historyCallbacks.onHistoryEntrySelected,
    onHistoryEntryDismissed: (ThreadHistoryEntry) -> Unit = historyCallbacks.onHistoryEntryDismissed,
    onHistoryCleared: () -> Unit = historyCallbacks.onHistoryCleared,
    onHistoryEntryUpdated: (ThreadHistoryEntry) -> Unit = historyCallbacks.onHistoryEntryUpdated,
    onHistoryRefresh: suspend () -> Unit = historyCallbacks.onHistoryRefresh,
    onScrollPositionPersist: (threadId: String, index: Int, offset: Int, postId: String?) -> Unit = { _, _, _, _ -> },
    onScrollPositionPersistImmediately: (threadId: String, index: Int, offset: Int, postId: String?) -> Unit = { _, _, _, _ -> },
    dependencies: ThreadScreenDependencies = ThreadScreenDependencies(),
    repository: BoardRepository? = dependencies.repository,
    httpClient: FutachaHttp? = dependencies.httpClient,
    fileSystem: com.valoser.futacha.shared.util.FileSystem? = dependencies.fileSystem,
    cookieRepository: com.valoser.futacha.shared.repository.CookieRepository? = dependencies.cookieRepository,
    stateStore: com.valoser.futacha.shared.state.AppStateStore? = dependencies.stateStore,
    autoSavedThreadRepository: com.valoser.futacha.shared.repository.SavedThreadRepository? = dependencies.autoSavedThreadRepository,
    preferencesState: ScreenPreferencesState,
    preferencesCallbacks: ScreenPreferencesCallbacks = ScreenPreferencesCallbacks(),
    onRegisteredThreadUrlClick: (String) -> Boolean = { false },
    aiCommand: FutachaAiCommand? = null,
    onAiCommandConsumed: (FutachaAiCommand) -> Unit = {},
    modifier: Modifier = Modifier
): ThreadScreenContentArgs {
    return buildThreadScreenContentArgsFromContract(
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
        threadId = threadId,
        threadTitle = threadTitle,
        initialReplyCount = initialReplyCount,
        threadUrlOverride = threadUrlOverride,
        onBack = onBack,
        onScrollPositionPersist = onScrollPositionPersist,
        onScrollPositionPersistImmediately = onScrollPositionPersistImmediately,
        dependencies = dependencies.withOverrides(
            repository = repository,
            httpClient = httpClient,
            fileSystem = fileSystem,
            cookieRepository = cookieRepository,
            stateStore = stateStore,
            autoSavedThreadRepository = autoSavedThreadRepository
        ),
        onRegisteredThreadUrlClick = onRegisteredThreadUrlClick,
        aiCommand = aiCommand,
        onAiCommandConsumed = onAiCommandConsumed,
        modifier = modifier
    )
}
