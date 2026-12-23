package com.valoser.futacha.shared.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.service.HistoryRefresher
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.network.http.FutachaHttp

internal data class FutachaCoreRuntimeState(
    val repositoryHolder: RepositoryHolder,
    val effectiveAutoSavedThreadRepository: SavedThreadRepository?,
    val historyRefresher: HistoryRefresher
)

@Composable
internal fun rememberFutachaCoreRuntimeState(
    stateStore: AppStateStore,
    httpClient: FutachaHttp?,
    sharedRepository: BoardRepository?,
    sharedHistoryRefresher: HistoryRefresher?,
    fileSystem: FileSystem?,
    cookieRepository: CookieRepository?,
    autoSavedThreadRepository: SavedThreadRepository?,
    shouldUseLightweightMode: Boolean,
    onRepositoryCloseFailure: (Throwable) -> Unit,
    onHistoryRefresherCloseFailure: (Throwable) -> Unit = {}
): FutachaCoreRuntimeState {
    val catalogFetchSettingsProvider = remember(stateStore) {
        buildCatalogFetchSettingsProvider(stateStore)
    }
    val repositoryHolder = remember(sharedRepository, httpClient, cookieRepository, catalogFetchSettingsProvider) {
        buildFutachaRepositoryHolder(
            FutachaRepositoryHolderInputs(
                existingRepository = sharedRepository,
                httpClient = httpClient,
                cookieRepository = cookieRepository,
                catalogFetchSettingsProvider = catalogFetchSettingsProvider,
                // The Android host may render the first screen while its Ktor
                // graph is still being created on Dispatchers.IO.  Do not let
                // the null-client branch construct a second FutachaHttp from
                // Compose/Main; the holder will be rebuilt when the shared
                // client becomes available.  A failing fake also makes an
                // accidental network action during this short window visible
                // instead of silently serving fixture data.
                createOwnedRepository = {
                    FakeBoardRepository {
                        error("通信機能を初期化中です")
                    }
                }
            )
        )
    }
    val effectiveAutoSavedThreadRepository = remember(fileSystem, autoSavedThreadRepository) {
        buildFutachaAutoSavedThreadRepository(
            FutachaAutoSavedThreadRepositoryInputs(
                fileSystem = fileSystem,
                existingRepository = autoSavedThreadRepository
            )
        )
    }
    val historyRefresher = remember(
        repositoryHolder.repository,
        sharedHistoryRefresher,
        effectiveAutoSavedThreadRepository,
        httpClient,
        fileSystem,
        shouldUseLightweightMode
    ) {
        buildFutachaHistoryRefresher(
            FutachaHistoryRefresherInputs(
                existingHistoryRefresher = sharedHistoryRefresher,
                stateStore = stateStore,
                repository = repositoryHolder.repository,
                autoSavedThreadRepository = effectiveAutoSavedThreadRepository,
                httpClient = httpClient,
                fileSystem = fileSystem,
                shouldUseLightweightMode = shouldUseLightweightMode
            )
        )
    }

    val latestOnRepositoryCloseFailure by rememberUpdatedState(onRepositoryCloseFailure)
    DisposableEffect(repositoryHolder) {
        onDispose {
            closeOwnedFutachaRepository(repositoryHolder, latestOnRepositoryCloseFailure)
        }
    }

    val latestOnHistoryRefresherCloseFailure by rememberUpdatedState(onHistoryRefresherCloseFailure)
    DisposableEffect(historyRefresher) {
        onDispose {
            runCatching { historyRefresher.close() }.onFailure(latestOnHistoryRefresherCloseFailure)
        }
    }

    return remember(
        repositoryHolder,
        effectiveAutoSavedThreadRepository,
        historyRefresher
    ) {
        FutachaCoreRuntimeState(
            repositoryHolder = repositoryHolder,
            effectiveAutoSavedThreadRepository = effectiveAutoSavedThreadRepository,
            historyRefresher = historyRefresher
        )
    }
}
