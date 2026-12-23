package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.CoroutineScope

interface ScreenServiceDependenciesOwner {
    val services: ScreenServiceDependencies
}

val ScreenServiceDependenciesOwner.stateStore: AppStateStore?
    get() = services.stateStore

val ScreenServiceDependenciesOwner.autoSavedThreadRepository: SavedThreadRepository?
    get() = services.autoSavedThreadRepository

val ScreenServiceDependenciesOwner.cookieRepository: CookieRepository?
    get() = services.cookieRepository

val ScreenServiceDependenciesOwner.fileSystem: FileSystem?
    get() = services.fileSystem

val ScreenServiceDependenciesOwner.httpClient: FutachaHttp?
    get() = services.httpClient

val ScreenServiceDependenciesOwner.compatibilityStore: ClassicStore?
    get() = services.compatibilityStore

data class ScreenServiceDependencies(
    val stateStore: AppStateStore? = null,
    val autoSavedThreadRepository: SavedThreadRepository? = null,
    val cookieRepository: CookieRepository? = null,
    val fileSystem: FileSystem? = null,
    val httpClient: FutachaHttp? = null,
    val compatibilityStore: ClassicStore? = null
)

data class BoardManagementScreenDependencies(
    override val services: ScreenServiceDependencies = ScreenServiceDependencies()
) : ScreenServiceDependenciesOwner

data class CatalogScreenDependencies(
    val repository: BoardRepository? = null,
    val resolveCatalogHeadMetadata: Boolean = true,
    override val services: ScreenServiceDependencies = ScreenServiceDependencies()
) : ScreenServiceDependenciesOwner

data class ThreadScreenDependencies(
    val repository: BoardRepository? = null,
    val longRunningScope: com.valoser.futacha.shared.ui.LastingWork? = null,
    override val services: ScreenServiceDependencies = ScreenServiceDependencies()
) : ScreenServiceDependenciesOwner

internal fun BoardManagementScreenDependencies.withOverrides(
    cookieRepository: CookieRepository? = this.cookieRepository,
    fileSystem: FileSystem? = this.fileSystem,
    autoSavedThreadRepository: SavedThreadRepository? = this.autoSavedThreadRepository,
    compatibilityStore: ClassicStore? = this.compatibilityStore
): BoardManagementScreenDependencies {
    return copy(
        services = services.copy(
            cookieRepository = cookieRepository,
            fileSystem = fileSystem,
            autoSavedThreadRepository = autoSavedThreadRepository,
            compatibilityStore = compatibilityStore
        )
    )
}

internal fun CatalogScreenDependencies.withOverrides(
    repository: BoardRepository? = this.repository,
    stateStore: AppStateStore? = this.stateStore,
    autoSavedThreadRepository: SavedThreadRepository? = this.autoSavedThreadRepository,
    cookieRepository: CookieRepository? = this.cookieRepository,
    fileSystem: FileSystem? = this.fileSystem,
    httpClient: FutachaHttp? = this.httpClient,
    compatibilityStore: ClassicStore? = this.compatibilityStore
): CatalogScreenDependencies {
    return copy(
        repository = repository,
        services = services.copy(
            stateStore = stateStore,
            autoSavedThreadRepository = autoSavedThreadRepository,
            cookieRepository = cookieRepository,
            fileSystem = fileSystem,
            httpClient = httpClient,
            compatibilityStore = compatibilityStore
        )
    )
}

internal fun ThreadScreenDependencies.withOverrides(
    repository: BoardRepository? = this.repository,
    httpClient: FutachaHttp? = this.httpClient,
    fileSystem: FileSystem? = this.fileSystem,
    cookieRepository: CookieRepository? = this.cookieRepository,
    stateStore: AppStateStore? = this.stateStore,
    autoSavedThreadRepository: SavedThreadRepository? = this.autoSavedThreadRepository,
    compatibilityStore: ClassicStore? = this.compatibilityStore
): ThreadScreenDependencies {
    return copy(
        repository = repository,
        services = services.copy(
            stateStore = stateStore,
            autoSavedThreadRepository = autoSavedThreadRepository,
            cookieRepository = cookieRepository,
            fileSystem = fileSystem,
            httpClient = httpClient,
            compatibilityStore = compatibilityStore
        )
    )
}
