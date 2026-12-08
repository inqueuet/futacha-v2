package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.analytics.CrashReporter
import com.valoser.futacha.shared.analytics.analyticsBoardKind
import com.valoser.futacha.shared.analytics.analyticsFailureCategory
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.service.ThreadSaveService
import com.valoser.futacha.shared.service.ThreadSaveStorageOptions
import com.valoser.futacha.shared.service.buildThreadStorageId
import kotlinx.coroutines.CancellationException

internal data class ThreadManualSaveRunnerConfig(
    val threadId: String,
    val boardId: String,
    val boardName: String,
    val boardUrl: String,
    val title: String,
    val expiresAtLabel: String?,
    val posts: List<Post>,
    val isTruncated: Boolean,
    val truncationReason: String?,
    val baseSaveLocation: SaveLocation?,
    val baseDirectory: String
)

internal fun buildThreadManualSaveRunnerConfig(
    threadId: String,
    boardId: String,
    boardName: String,
    boardUrl: String,
    title: String,
    expiresAtLabel: String?,
    posts: List<Post>,
    isTruncated: Boolean = false,
    truncationReason: String? = null,
    baseSaveLocation: SaveLocation?,
    baseDirectory: String
): ThreadManualSaveRunnerConfig {
    return ThreadManualSaveRunnerConfig(
        threadId = threadId,
        boardId = boardId,
        boardName = boardName,
        boardUrl = boardUrl,
        title = title,
        expiresAtLabel = expiresAtLabel,
        posts = posts,
        isTruncated = isTruncated,
        truncationReason = truncationReason,
        baseSaveLocation = baseSaveLocation,
        baseDirectory = baseDirectory
    )
}

internal sealed interface ThreadManualSaveRunResult {
    data class Success(val savedThread: SavedThread) : ThreadManualSaveRunResult
    data class Failure(
        val error: Throwable,
        val isUnexpected: Boolean
    ) : ThreadManualSaveRunResult
}

internal data class ThreadManualSaveRunnerCallbacks(
    val saveThread: suspend (ThreadManualSaveRunnerConfig) -> Result<SavedThread>
)

internal fun buildManualThreadSaveStorageOptions(
    boardId: String,
    threadId: String
): ThreadSaveStorageOptions = ThreadSaveStorageOptions(
    storageIdOverride = buildThreadStorageId(boardId, threadId),
    clearExistingOutput = false,
    reuseExistingMedia = true,
    pruneUnreferencedExistingMedia = true
)

internal fun buildThreadManualSaveRunnerCallbacks(
    saveService: ThreadSaveService
): ThreadManualSaveRunnerCallbacks {
    return ThreadManualSaveRunnerCallbacks(
        saveThread = { config ->
            saveService.saveThread(
                threadId = config.threadId,
                boardId = config.boardId,
                boardName = config.boardName,
                boardUrl = config.boardUrl,
                title = config.title,
                expiresAtLabel = config.expiresAtLabel,
                posts = config.posts,
                isTruncated = config.isTruncated,
                truncationReason = config.truncationReason,
                baseSaveLocation = config.baseSaveLocation,
                baseDirectory = config.baseDirectory,
                writeMetadata = true,
                storageOptions = buildManualThreadSaveStorageOptions(config.boardId, config.threadId)
            )
        }
    )
}

internal suspend fun performThreadManualSave(
    config: ThreadManualSaveRunnerConfig,
    callbacks: ThreadManualSaveRunnerCallbacks
): ThreadManualSaveRunResult {
    CrashReporter.log("thread_save_started source=manual board_kind=${analyticsBoardKind(config.boardUrl)}")
    return try {
        run {
            callbacks.saveThread(config)
        }
            .fold(
                onSuccess = {
                    CrashReporter.setKey("last_thread_save_result", "success")
                    CrashReporter.setKey("last_thread_save_status", it.status.name.lowercase())
                    ThreadManualSaveRunResult.Success(it)
                },
                onFailure = {
                    val category = analyticsFailureCategory(it)
                    CrashReporter.log("thread_save_failed source=manual category=$category")
                    CrashReporter.recordNonFatal(
                        error = it,
                        keys = mapOf(
                            "last_thread_save_result" to "failure",
                            "last_thread_save_category" to category
                        )
                    )
                    ThreadManualSaveRunResult.Failure(it, isUnexpected = false)
                }
            )
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        val category = analyticsFailureCategory(error)
        CrashReporter.log("thread_save_failed source=manual category=$category unexpected=true")
        CrashReporter.recordNonFatal(
            error = error,
            keys = mapOf(
                "last_thread_save_result" to "failure",
                "last_thread_save_category" to category
            )
        )
        ThreadManualSaveRunResult.Failure(error, isUnexpected = true)
    }
}
