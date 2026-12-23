package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.analytics.CrashReporter
import com.valoser.futacha.shared.analytics.analyticsBoardKind
import com.valoser.futacha.shared.analytics.analyticsFailureCategory
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.service.ThreadSaveService
import kotlinx.coroutines.CancellationException
import com.valoser.futacha.shared.ui.board.buildManualThreadSaveStorageOptions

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
    /** Saves; the second argument runs once the save's record is written (the service's whenWritten). */
    @com.valoser.futacha.shared.util.OutlivesTheScreen val saveThread: suspend (ThreadManualSaveRunnerConfig, suspend (SavedThread) -> Unit) -> Result<SavedThread>
)

internal fun buildThreadManualSaveRunnerCallbacks(
    saveService: ThreadSaveService
): ThreadManualSaveRunnerCallbacks {
    return ThreadManualSaveRunnerCallbacks(
        saveThread = { config, whenWritten ->
            com.valoser.futacha.shared.util.resultCatching { saveService.saveThread(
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
                storageOptions = buildManualThreadSaveStorageOptions(
                    saveService.fileSystem, config.boardId, config.threadId, config.baseSaveLocation, config.baseDirectory
                ),
                whenWritten = whenWritten
            ) }
        }
    )
}

@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun performThreadManualSave(
    config: ThreadManualSaveRunnerConfig,
    callbacks: ThreadManualSaveRunnerCallbacks,
    whenWritten: suspend (SavedThread) -> Unit
): ThreadManualSaveRunResult {
    CrashReporter.log("thread_save_started source=manual board_kind=${analyticsBoardKind(config.boardUrl)}")
    return try {
        run {
            callbacks.saveThread(config, whenWritten)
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
