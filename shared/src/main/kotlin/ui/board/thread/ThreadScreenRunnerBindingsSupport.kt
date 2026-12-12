package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.serialization.json.Json
import com.valoser.futacha.shared.ui.board.compatibilityStore
import com.valoser.futacha.shared.ui.board.fileSystem
import com.valoser.futacha.shared.ui.board.httpClient

internal data class ThreadScreenRunnerBindings(
    val loadRunnerCallbacks: ThreadLoadRunnerCallbacks,
    val loadRunnerConfig: ThreadLoadRunnerConfig,
    val singleMediaSaveRunnerCallbacks: ThreadSingleMediaSaveRunnerCallbacks?,
    val deleteByUserActionCallbacks: ThreadDeleteByUserActionCallbacks,
    val replyActionCallbacks: ThreadReplyActionCallbacks
)

internal fun buildThreadScreenRunnerBindings(
    repository: BoardRepository,
    httpClient: FutachaHttp?,
    fileSystem: FileSystem?,
    threadId: String,
    threadTitle: String?,
    boardName: String = "",
    boardUrl: String,
    effectiveBoardUrl: String,
    threadUrlOverride: String?,
    archiveSearchJson: Json,
    offlineLookupContext: OfflineThreadLookupContext,
    offlineSources: List<OfflineThreadSource>,
    currentThreadUrlOverride: () -> String?,
    onWarning: (String) -> Unit = {},
    onInfo: (String) -> Unit = {},
    flatSingleMediaSave: () -> Boolean = { false },
    compatibilityStore: ClassicStore? = null
): ThreadScreenRunnerBindings {
    return ThreadScreenRunnerBindings(
        loadRunnerCallbacks = buildThreadLoadRunnerCallbacks(
            repository = repository,
            httpClient = httpClient,
            fileSystem = fileSystem,
            threadId = threadId,
            threadTitle = threadTitle,
            boardName = boardName,
            boardUrl = boardUrl,
            archiveSearchJson = archiveSearchJson,
            offlineLookupContext = offlineLookupContext,
            offlineSources = offlineSources,
            currentThreadUrlOverride = currentThreadUrlOverride,
            onWarning = onWarning,
            onInfo = onInfo,
            compatibilityStore = compatibilityStore
        ),
        loadRunnerConfig = buildThreadLoadRunnerConfig(
            threadId = threadId,
            effectiveBoardUrl = effectiveBoardUrl,
            threadUrlOverride = threadUrlOverride,
            allowOfflineFallback = true,
            archiveFallbackTimeoutMillis = ARCHIVE_FALLBACK_TIMEOUT_MS,
            offlineFallbackTimeoutMillis = OFFLINE_FALLBACK_TIMEOUT_MS
        ),
        singleMediaSaveRunnerCallbacks = buildOptionalThreadSingleMediaSaveRunnerCallbacks(
            flatSave = flatSingleMediaSave,
            httpClient = httpClient,
            fileSystem = fileSystem
        ),
        deleteByUserActionCallbacks = buildThreadDeleteByUserActionCallbacks(repository),
        replyActionCallbacks = buildThreadReplyActionCallbacks(repository)
    )
}
