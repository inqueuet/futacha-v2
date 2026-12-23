package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.board.BoardManagementScreenDependencies
import com.valoser.futacha.shared.ui.board.CatalogScreenDependencies
import com.valoser.futacha.shared.ui.board.ScreenServiceDependencies
import com.valoser.futacha.shared.ui.board.ThreadScreenDependencies
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.CoroutineScope

internal fun buildScreenServiceDependencies(
    stateStore: AppStateStore? = null,
    autoSavedThreadRepository: SavedThreadRepository? = null,
    cookieRepository: CookieRepository? = null,
    fileSystem: FileSystem? = null,
    httpClient: FutachaHttp? = null,
    compatibilityStore: ClassicStore? = null
): ScreenServiceDependencies {
    return ScreenServiceDependencies(
        stateStore = stateStore,
        autoSavedThreadRepository = autoSavedThreadRepository,
        cookieRepository = cookieRepository,
        fileSystem = fileSystem,
        httpClient = httpClient,
        compatibilityStore = compatibilityStore
    )
}

internal fun buildBoardManagementScreenDependencies(
    cookieRepository: CookieRepository?,
    fileSystem: FileSystem?,
    autoSavedThreadRepository: SavedThreadRepository?,
    httpClient: FutachaHttp? = null
): BoardManagementScreenDependencies {
    return BoardManagementScreenDependencies(
        services = buildScreenServiceDependencies(
            autoSavedThreadRepository = autoSavedThreadRepository,
            cookieRepository = cookieRepository,
            fileSystem = fileSystem,
            httpClient = httpClient
        )
    )
}

internal fun buildCatalogScreenDependencies(
    board: BoardSummary,
    sharedRepository: BoardRepository,
    stateStore: AppStateStore,
    autoSavedThreadRepository: SavedThreadRepository?,
    cookieRepository: CookieRepository?,
    httpClient: FutachaHttp?,
    shouldUseLightweightMode: Boolean = false
): CatalogScreenDependencies {
    return CatalogScreenDependencies(
        repository = resolveFutachaBoardRepository(board, sharedRepository),
        resolveCatalogHeadMetadata = !shouldUseLightweightMode,
        services = buildScreenServiceDependencies(
            stateStore = stateStore,
            autoSavedThreadRepository = autoSavedThreadRepository,
            cookieRepository = cookieRepository,
            httpClient = httpClient
        )
    )
}

internal fun buildThreadScreenDependencies(
    board: BoardSummary,
    sharedRepository: BoardRepository,
    httpClient: FutachaHttp?,
    fileSystem: FileSystem?,
    cookieRepository: CookieRepository?,
    stateStore: AppStateStore,
    autoSavedThreadRepository: SavedThreadRepository?,
    compatibilityStore: ClassicStore? = null,
    longRunningScope: com.valoser.futacha.shared.ui.LastingWork? = null
): ThreadScreenDependencies {
    return ThreadScreenDependencies(
        repository = resolveFutachaBoardRepository(board, sharedRepository),
        longRunningScope = longRunningScope,
        services = buildScreenServiceDependencies(
            stateStore = stateStore,
            autoSavedThreadRepository = autoSavedThreadRepository,
            cookieRepository = cookieRepository,
            fileSystem = fileSystem,
            httpClient = httpClient,
            compatibilityStore = compatibilityStore
        )
    )
}
