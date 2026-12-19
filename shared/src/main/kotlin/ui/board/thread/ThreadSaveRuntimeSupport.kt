@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.repository.IndexedAutoSave
import com.valoser.futacha.shared.state.room.StoreFactory
import com.valoser.futacha.shared.model.SaveProgress
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.service.ThreadSaveService
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.ui.board.fileSystem
import com.valoser.futacha.shared.ui.board.httpClient


internal data class ThreadSaveRuntime(
    val saveService: ThreadSaveService,
    val manualCallbacks: ThreadManualSaveRunnerCallbacks,
    val autoCallbacks: ThreadAutoSaveRunnerCallbacks
)

internal fun buildThreadSaveRuntime(
    saveService: ThreadSaveService,
    resolveIndexedAutoSave: suspend (threadId: String, boardId: String) -> IndexedAutoSave?
): ThreadSaveRuntime {
    return ThreadSaveRuntime(
        saveService = saveService,
        manualCallbacks = buildThreadManualSaveRunnerCallbacks(saveService),
        autoCallbacks = buildThreadAutoSaveRunnerCallbacks(saveService, resolveIndexedAutoSave)
    )
}

internal fun buildThreadSaveRuntime(
    httpClient: FutachaHttp,
    fileSystem: FileSystem
): ThreadSaveRuntime {
    // Read-only lookup of the auto-save index; the index file is replaced atomically.
    val autoSaveIndex = StoreFactory.savedThreadRepository(fileSystem, baseDirectory = AUTO_SAVE_DIRECTORY)
    return buildThreadSaveRuntime(
        ThreadSaveService(
            httpClient = httpClient,
            fileSystem = fileSystem
        ),
        resolveIndexedAutoSave = { threadId, boardId -> autoSaveIndex.resolveIndexedAutoSave(threadId, boardId) }
    )
}

internal fun buildOptionalThreadSingleMediaSaveRunnerCallbacks(
    httpClient: FutachaHttp?,
    fileSystem: FileSystem?,
    flatSave: () -> Boolean = { false }
): ThreadSingleMediaSaveRunnerCallbacks? {
    if (httpClient == null || fileSystem == null) {
        return null
    }
    return buildThreadSingleMediaSaveRunnerCallbacks(
        httpClient = httpClient,
        fileSystem = fileSystem,
        flatSave = flatSave
    )
}

internal suspend fun indexSavedThreadOrLog(
    repository: SavedThreadRepository?,
    savedThread: SavedThread?,
    logTag: String,
    failureMessage: String?
) : Result<Unit>? {
    if (repository == null || savedThread == null || failureMessage == null) {
        return null
    }
    // A save of the thread shown begins when it is asked (or due), with nothing slow before it.
    return repository.addThreadToIndex(savedThread, startedAtMillis = savedThread.savedAt)
        .onFailure { Logger.e(logTag, failureMessage, it) }
}

internal fun CoroutineScope.launchThreadSaveProgressCollector(
    saveService: ThreadSaveService,
    onProgress: (SaveProgress?) -> Unit
): Job {
    return launch {
        saveService.saveProgress.collect { progress ->
            onProgress(progress)
        }
    }
}

internal fun resolveTrackedJobAfterCompletion(
    trackedJob: Job?,
    runningJob: Job?
): Job? {
    return if (runningJob != null && trackedJob == runningJob) {
        null
    } else {
        trackedJob
    }
}

internal data class ThreadSaveProgressDialogCallbacks(
    val onDismissRequest: () -> Unit,
    val onCancelRequest: () -> Unit
)

internal fun buildThreadSaveProgressDialogCallbacks(
    onDismissRequest: () -> Unit,
    onCancelRequest: () -> Unit
): ThreadSaveProgressDialogCallbacks {
    return ThreadSaveProgressDialogCallbacks(
        onDismissRequest = onDismissRequest,
        onCancelRequest = onCancelRequest
    )
}
