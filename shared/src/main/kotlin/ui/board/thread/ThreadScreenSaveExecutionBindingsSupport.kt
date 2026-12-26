package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import com.valoser.futacha.shared.util.cleanUpAfter
import com.valoser.futacha.shared.util.launchAlwaysCleaning
import com.valoser.futacha.shared.state.room.StoreFactory
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SaveProgress
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.service.ThreadSaveService
import com.valoser.futacha.shared.service.runProtectedThreadSave
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.parser.resolveThreadTitle
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import kotlin.time.Clock
import com.valoser.futacha.shared.ui.board.fileSystem
import com.valoser.futacha.shared.ui.board.httpClient
internal data class ThreadScreenAutoSaveStateBindings(
    val currentAutoSaveJob: () -> Job?,
    val setAutoSaveJob: (Job?) -> Unit,
    val currentLastAutoSaveTimestampMillis: () -> Long,
    val setLastAutoSaveTimestampMillis: (Long) -> Unit,
    val currentLastAutoSavePosts: () -> String? = { null },
    val setLastAutoSavePosts: (String?) -> Unit = {},
    val currentIsShowingOfflineCopy: () -> Boolean
)

internal data class ThreadScreenAutoSaveDependencies(
    val autoSaveRepository: SavedThreadRepository?,
    val httpClient: FutachaHttp?,
    val fileSystem: FileSystem?,
    val threadId: String,
    val threadTitle: String?,
    val board: BoardSummary,
    val effectiveBoardUrl: String,
    val currentTimeMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    val buildPostsFingerprint: (List<Post>) -> String = ::buildThreadAutoSavePostsFingerprint,
    val buildSaveRuntime: (FutachaHttp, FileSystem) -> ThreadSaveRuntime = ::buildThreadSaveRuntime,
    val performAutoSave: suspend (
        ThreadAutoSaveRunnerConfig,
        ThreadAutoSaveRunnerCallbacks,
        suspend (SavedThread) -> Unit,
        suspend (SavedThread) -> Unit
    ) -> ThreadAutoSaveRunResult = ::performThreadAutoSave,
    val indexSavedThread: suspend (SavedThreadRepository?, SavedThread?, String?) -> Result<Unit>? = { repository, savedThread, failureMessage ->
        indexSavedThreadOrLog(repository, savedThread, THREAD_AUTO_SAVE_TAG, failureMessage)
    },
    val onFailureLog: (String, Throwable) -> Unit = { message, failure ->
        com.valoser.futacha.shared.util.Logger.e(THREAD_AUTO_SAVE_TAG, message, failure)
    }
)

internal data class ThreadScreenAutoSaveBindings(
    val startAutoSave: (ThreadPage) -> Unit
)

internal data class ThreadScreenSaveExecutionBindingsBundle(
    val autoSaveBindings: ThreadScreenAutoSaveBindings,
    val manualSaveBindings: ThreadScreenManualSaveBindings,
    val singleMediaSaveBindings: ThreadScreenSingleMediaSaveBindings
)

internal data class ThreadScreenManualSaveStateBindings(
    val currentManualSaveJob: () -> Job?,
    val setManualSaveJob: (Job?) -> Unit,
    val setIsManualSaveInProgress: (Boolean) -> Unit,
    val currentIsManualSaveInProgress: () -> Boolean,
    val currentIsSingleMediaSaveInProgress: () -> Boolean,
    val setSaveProgress: (SaveProgress?) -> Unit,
    val currentUiState: () -> ThreadUiState
)

internal data class ThreadScreenManualSaveDependencies(
    val manualSaveRepository: SavedThreadRepository?,
    val httpClient: FutachaHttp?,
    val fileSystem: FileSystem?,
    val threadId: String,
    val threadTitle: String?,
    val board: BoardSummary,
    val effectiveBoardUrl: String,
    val manualSaveDirectory: String,
    val manualSaveLocation: SaveLocation?,
    val resolvedManualSaveDirectory: String?,
    val requiresManualLocationSelection: Boolean,
    val shouldRequireManualSaveDirectoryChange: Boolean,
    val buildSaveRuntime: (FutachaHttp, FileSystem) -> ThreadSaveRuntime = ::buildThreadSaveRuntime,
    val launchProgressCollector: CoroutineScope.(ThreadSaveService, (SaveProgress?) -> Unit) -> Job = { saveService, onProgress ->
        launchThreadSaveProgressCollector(saveService, onProgress)
    },
    @com.valoser.futacha.shared.util.OutlivesTheScreen val performManualSave: suspend (
        ThreadManualSaveRunnerConfig,
        ThreadManualSaveRunnerCallbacks,
        suspend (SavedThread) -> Unit
    ) -> ThreadManualSaveRunResult = ::performThreadManualSave,
    val indexSavedThread: suspend (SavedThreadRepository?, SavedThread?, String?) -> Result<Unit>? = { repository, savedThread, failureMessage ->
        indexSavedThreadOrLog(repository, savedThread, THREAD_AUTO_SAVE_TAG, failureMessage)
    }
)

internal data class ThreadScreenManualSaveCallbacks(
    val showMessage: (String) -> Unit,
    val applySaveErrorState: (ThreadManualSaveErrorState) -> Unit,
    val openSaveDirectoryPicker: (() -> Unit)? = null,
    val openSaveSettings: (() -> Unit)? = null
)

internal data class ThreadScreenManualSaveBindings(
    val handleThreadSaveRequest: () -> Unit,
    val saveToLocation: (SaveLocation) -> Unit
)

internal fun buildThreadScreenManualSaveBindings(
    lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    stateBindings: ThreadScreenManualSaveStateBindings,
    dependencies: ThreadScreenManualSaveDependencies,
    callbacks: ThreadScreenManualSaveCallbacks
): ThreadScreenManualSaveBindings {
    return ThreadScreenManualSaveBindings(
        saveToLocation = { location ->
            val directory = (location as? SaveLocation.Path)?.path ?: dependencies.manualSaveDirectory
            buildThreadScreenManualSaveBindings(
                lastingWork, stateBindings,
                dependencies.copy(
                    manualSaveLocation = location,
                    manualSaveDirectory = directory,
                    resolvedManualSaveDirectory = (location as? SaveLocation.Path)?.let {
                        dependencies.fileSystem?.resolveAbsolutePath(it.path)
                    },
                    manualSaveRepository = dependencies.fileSystem?.let {
                        StoreFactory.savedThreadRepository(it, baseDirectory = directory, baseSaveLocation = location)
                    },
                    requiresManualLocationSelection = false,
                    shouldRequireManualSaveDirectoryChange = false
                ), callbacks
            ).handleThreadSaveRequest()
        },
        handleThreadSaveRequest = save@{
            when (resolveThreadSaveAvailability(
                isAnySaveInProgress = stateBindings.currentIsManualSaveInProgress() || stateBindings.currentIsSingleMediaSaveInProgress(),
                requiresManualLocationSelection = dependencies.requiresManualLocationSelection,
                hasStorageDependencies = dependencies.httpClient != null && dependencies.fileSystem != null,
                isThreadReady = stateBindings.currentUiState() is ThreadUiState.Success
            )) {
                ThreadSaveAvailability.Busy -> {
                    callbacks.showMessage(buildThreadSaveBusyMessage())
                    return@save
                }
                ThreadSaveAvailability.LocationRequired -> {
                    callbacks.showMessage(buildThreadSaveLocationRequiredMessage())
                    callbacks.openSaveDirectoryPicker?.invoke()
                    return@save
                }
                ThreadSaveAvailability.Unavailable -> {
                    callbacks.showMessage(buildThreadSaveUnavailableMessage())
                    return@save
                }
                ThreadSaveAvailability.NotReady -> {
                    callbacks.showMessage(buildThreadSaveNotReadyMessage())
                    return@save
                }
                ThreadSaveAvailability.Ready -> Unit
            }

            if (dependencies.shouldRequireManualSaveDirectoryChange) {
                callbacks.showMessage(buildThreadSaveDefaultAndroidDirectoryMessage())
                callbacks.openSaveSettings?.invoke()
                return@save
            }

            val currentState = stateBindings.currentUiState() as? ThreadUiState.Success ?: run {
                callbacks.showMessage(buildThreadSaveNotReadyMessage())
                return@save
            }
            val client = dependencies.httpClient ?: run {
                callbacks.showMessage(buildThreadSaveUnavailableMessage())
                return@save
            }
            val localFileSystem = dependencies.fileSystem ?: run {
                callbacks.showMessage(buildThreadSaveUnavailableMessage())
                return@save
            }

            stateBindings.setIsManualSaveInProgress(true)
            // The save's end says once what happened. The cancel button only cancels: a save cancelled after its commit
            // point says it saved (the button used to say 「キャンセルしました」 before the save had ended).
            var told = false
            fun tell(message: String) {
                told = true
                callbacks.showMessage(message)
            }
            // Indexes a written save and words its message; run where no cancel cuts it short (the save's whenWritten).
            suspend fun indexAndDescribe(savedThread: SavedThread): String {
                val successState = buildThreadManualSaveSuccessState(
                    savedThread = savedThread,
                    manualSaveDirectory = dependencies.manualSaveDirectory,
                    manualSaveLocation = dependencies.manualSaveLocation,
                    resolvedManualSaveDirectory = dependencies.resolvedManualSaveDirectory
                )
                val indexResult = dependencies.indexSavedThread(
                    dependencies.manualSaveRepository,
                    savedThread,
                    buildThreadManualSaveIndexFailureMessage(dependencies.threadId)
                )
                return resolveThreadManualSaveCompletionMessage(successState = successState, indexResult = indexResult)
            }
            // The flag and the tracked job are put back however the save ends, also cancelled before it ran.
            val nextJob = lastingWork.launchAlwaysCleaning(cleanUp = { job ->
                stateBindings.setSaveProgress(null)
                stateBindings.setIsManualSaveInProgress(false)
                if (!told) tell(buildThreadSaveCancelledMessage())
                stateBindings.setManualSaveJob(
                    resolveTrackedJobAfterCompletion(trackedJob = stateBindings.currentManualSaveJob(), runningJob = job)
                )
            }) {
                var progressJob: Job? = null
                // The message of a save whose record was written: set where no cancel or timeout cuts it short.
                var committedMessage: String? = null
                try {
                    val saveRuntime = dependencies.buildSaveRuntime(client, localFileSystem)
                    progressJob = dependencies.launchProgressCollector(
                        this,
                        saveRuntime.saveService
                    ) { progress ->
                        stateBindings.setSaveProgress(progress)
                    }
                    val page = currentState.page
                    val resolvedTitle = resolveThreadTitle(page.posts.firstOrNull(), dependencies.threadTitle)
                    val manualSaveConfig = buildThreadManualSaveRunnerConfig(
                        threadId = dependencies.threadId,
                        boardId = dependencies.board.id,
                        boardName = dependencies.board.name,
                        boardUrl = dependencies.effectiveBoardUrl,
                        title = resolvedTitle,
                        expiresAtLabel = page.expiresAtLabel,
                        posts = page.posts,
                        isTruncated = page.isTruncated,
                        truncationReason = page.truncationReason,
                        baseSaveLocation = dependencies.manualSaveLocation,
                        baseDirectory = dependencies.manualSaveDirectory
                    )
                    val ran = runProtectedThreadSave(
                        title = resolvedTitle,
                        progress = saveRuntime.saveService.saveProgress,
                        ended = { result ->
                            when (result) {
                                is ThreadManualSaveRunResult.Success -> com.valoser.futacha.shared.service.ProtectedSaveEnd.of(result.savedThread)
                                is ThreadManualSaveRunResult.Failure -> com.valoser.futacha.shared.service.ProtectedSaveEnd.NOT_SAVED
                                // Timed out: saved when its record was written before the time ran out.
                                null -> if (committedMessage != null) com.valoser.futacha.shared.service.ProtectedSaveEnd.SAVED else com.valoser.futacha.shared.service.ProtectedSaveEnd.NOT_SAVED
                            }
                        }
                    ) {
                        withTimeoutOrNull(THREAD_MANUAL_SAVE_TIMEOUT_MS) {
                            dependencies.performManualSave(
                                manualSaveConfig,
                                saveRuntime.manualCallbacks
                            ) { savedThread -> committedMessage = indexAndDescribe(savedThread) }
                        }
                    }
                    val saveResult = when (ran) {
                        is com.valoser.futacha.shared.service.ProtectedThreadSave.Ran -> ran.answer ?: run {
                            // The time ran out after the record was written: it is saved and indexed, and says so.
                            committedMessage?.let { message ->
                                stateBindings.setSaveProgress(null)
                                tell(message)
                                return@launchAlwaysCleaning
                            }
                            ThreadManualSaveRunResult.Failure(
                                error = IllegalStateException("保存がタイムアウトしました"),
                                isUnexpected = false
                            )
                        }
                        // Another save runs (one at a time across every screen): a plain notice, not an error.
                        is com.valoser.futacha.shared.service.ProtectedThreadSave.AnotherSaveRunning -> {
                            stateBindings.setSaveProgress(null)
                            tell(ran.message)
                            return@launchAlwaysCleaning
                        }
                    }
                    when (saveResult) {
                        is ThreadManualSaveRunResult.Success,
                        is ThreadManualSaveRunResult.Failure -> when (
                            val outcome = resolveThreadManualSaveUiOutcome(
                                saveResult = saveResult,
                                threadId = dependencies.threadId,
                                manualSaveDirectory = dependencies.manualSaveDirectory,
                                manualSaveLocation = dependencies.manualSaveLocation,
                                resolvedManualSaveDirectory = dependencies.resolvedManualSaveDirectory
                            )
                        ) {
                            is ThreadManualSaveUiOutcome.Success -> {
                                // Indexed by the save's whenWritten; a save that did not run it (a test's) is indexed here.
                                val message = committedMessage ?: indexAndDescribe(outcome.savedThread)
                                stateBindings.setSaveProgress(null)
                                tell(message)
                            }
                            is ThreadManualSaveUiOutcome.Failure -> {
                                stateBindings.setSaveProgress(null)
                                told = true
                                callbacks.applySaveErrorState(outcome.errorState)
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    // Cancelled after the record was written: saved and indexed, and it says so.
                    committedMessage?.let(::tell)
                    throw e
                } catch (failure: Throwable) {
                    told = true
                    callbacks.applySaveErrorState(resolveThreadManualSaveErrorState(failure, isUnexpected = true))
                } finally {
                    progressJob?.cancel()
                }
            }
            // Dispatched, not run here: the job is the tracked one before its block (and its clean-up) runs.
            stateBindings.setManualSaveJob(nextJob)
        }
    )
}

internal data class ThreadScreenSingleMediaSaveStateBindings(
    val currentSingleMediaSaveJob: () -> Job?,
    val setSingleMediaSaveJob: (Job?) -> Unit,
    val setIsSingleMediaSaveInProgress: (Boolean) -> Unit,
    val currentIsManualSaveInProgress: () -> Boolean,
    val currentIsSingleMediaSaveInProgress: () -> Boolean
)

internal data class ThreadScreenSingleMediaSaveDependencies(
    val saveRunnerCallbacks: ThreadSingleMediaSaveRunnerCallbacks?,
    val boardId: String,
    val threadId: String,
    val manualSaveLocation: SaveLocation?,
    val manualSaveDirectory: String,
    val resolvedManualSaveDirectory: String?,
    val requiresManualLocationSelection: Boolean,
    val shouldRequireManualSaveDirectoryChange: Boolean,
    val hasStorageDependencies: Boolean,
    val onOpenSaveDirectoryPicker: (() -> Unit)? = null,
    val saveTimeoutMillis: Long = THREAD_SINGLE_MEDIA_SAVE_TIMEOUT_MS,
    @com.valoser.futacha.shared.util.OutlivesTheScreen val performSingleMediaSave: suspend (ThreadSingleMediaSaveRunnerConfig, ThreadSingleMediaSaveRunnerCallbacks) -> ThreadSingleMediaSaveRunResult = ::performThreadSingleMediaSave
)

internal data class ThreadScreenSingleMediaSaveCallbacks(
    val showOptionalMessage: (String?) -> Unit,
    val applySaveErrorState: (ThreadManualSaveErrorState) -> Unit,
    val showMessage: (String) -> Unit,
    val openSaveSettings: (() -> Unit)? = null,
    val onSaved: (com.valoser.futacha.shared.service.SavedMediaFile, SaveLocation) -> Unit = { _, _ -> }
)

internal data class ThreadScreenSingleMediaSaveBindings(
    val savePreviewMedia: (MediaPreviewEntry) -> Unit,
    val saveToLocation: (MediaPreviewEntry, SaveLocation) -> Unit
)

internal fun buildThreadScreenSingleMediaSaveBindings(
    lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    stateBindings: ThreadScreenSingleMediaSaveStateBindings,
    dependencies: ThreadScreenSingleMediaSaveDependencies,
    callbacks: ThreadScreenSingleMediaSaveCallbacks
): ThreadScreenSingleMediaSaveBindings {
    return ThreadScreenSingleMediaSaveBindings(
        saveToLocation = { entry, location ->
            buildThreadScreenSingleMediaSaveBindings(
                lastingWork, stateBindings,
                dependencies.copy(
                    manualSaveLocation = location,
                    manualSaveDirectory = (location as? SaveLocation.Path)?.path ?: dependencies.manualSaveDirectory,
                    resolvedManualSaveDirectory = (location as? SaveLocation.Path)?.path,
                    requiresManualLocationSelection = false,
                    shouldRequireManualSaveDirectoryChange = false
                ), callbacks
            ).savePreviewMedia(entry)
        },
        savePreviewMedia = savePreviewMedia@{ entry ->
            if (dependencies.shouldRequireManualSaveDirectoryChange) {
                callbacks.showMessage(buildThreadSaveDefaultAndroidDirectoryMessage())
                callbacks.openSaveSettings?.invoke()
                return@savePreviewMedia
            }
            val saveRequestState = resolveThreadMediaSaveRequestState(
                isAnySaveInProgress = stateBindings.currentIsManualSaveInProgress() || stateBindings.currentIsSingleMediaSaveInProgress(),
                isRemoteMedia = com.valoser.futacha.shared.service.isSupportedMediaSaveSource(entry.url),
                requiresManualLocationSelection = dependencies.requiresManualLocationSelection,
                hasStorageDependencies = dependencies.hasStorageDependencies
            )
            if (!saveRequestState.canStartSave) {
                callbacks.showOptionalMessage(saveRequestState.message)
                if (saveRequestState.shouldOpenSaveDirectoryPicker) {
                    dependencies.onOpenSaveDirectoryPicker?.invoke()
                }
                return@savePreviewMedia
            }

            val saveRunnerCallbacks = dependencies.saveRunnerCallbacks ?: return@savePreviewMedia
            stateBindings.currentSingleMediaSaveJob()?.cancel()
            stateBindings.setIsSingleMediaSaveInProgress(true)
            // The flag and the tracked job are put back however the save ends, also cancelled before it ran.
            val nextJob = lastingWork.launchAlwaysCleaning(cleanUp = { job ->
                if (stateBindings.currentSingleMediaSaveJob() == job) {
                    stateBindings.setIsSingleMediaSaveInProgress(false)
                }
                stateBindings.setSingleMediaSaveJob(
                    resolveTrackedJobAfterCompletion(trackedJob = stateBindings.currentSingleMediaSaveJob(), runningJob = job)
                )
            }) {
                try {
                    val written = kotlinx.coroutines.flow.MutableStateFlow<com.valoser.futacha.shared.service.SavedMediaFile?>(null)
                    when (
                        val outcome = resolveThreadSingleMediaSaveUiOutcome(
                            saveResult = withSilenceLimitOrNull(dependencies.saveTimeoutMillis.coerceAtLeast(1L)) {
                                dependencies.performSingleMediaSave(
                                    buildThreadSingleMediaSaveRunnerConfig(
                                        mediaUrl = entry.url,
                                        boardId = dependencies.boardId,
                                        threadId = dependencies.threadId,
                                        baseSaveLocation = dependencies.manualSaveLocation,
                                        baseDirectory = dependencies.manualSaveDirectory
                                    ).copy(whenWritten = { written.value = it }),
                                    saveRunnerCallbacks
                                )
                            } ?: written.value?.let { ThreadSingleMediaSaveRunResult.Success(it) } ?: ThreadSingleMediaSaveRunResult.Failure(
                                error = IllegalStateException("メディア保存がタイムアウトしました"),
                                isUnexpected = false
                            ),
                            manualSaveDirectory = dependencies.manualSaveDirectory,
                            manualSaveLocation = dependencies.manualSaveLocation,
                            resolvedManualSaveDirectory = dependencies.resolvedManualSaveDirectory
                        )
                    ) {
                        is ThreadSingleMediaSaveUiOutcome.Success -> {
                            callbacks.showMessage(outcome.successState.message)
                            outcome.savedMedia?.let { saved ->
                                callbacks.onSaved(saved, dependencies.manualSaveLocation ?: SaveLocation.Path(dependencies.manualSaveDirectory))
                            }
                        }
                        is ThreadSingleMediaSaveUiOutcome.Failure -> {
                            callbacks.applySaveErrorState(outcome.errorState)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                }
            }
            // Dispatched, not run here: the job is the tracked one before its block (and its clean-up) runs.
            stateBindings.setSingleMediaSaveJob(nextJob)
        }
    )
}

internal fun buildThreadScreenAutoSaveBindings(
    coroutineScope: CoroutineScope,
    minIntervalMillis: Long,
    stateBindings: ThreadScreenAutoSaveStateBindings,
    dependencies: ThreadScreenAutoSaveDependencies
): ThreadScreenAutoSaveBindings {
    return ThreadScreenAutoSaveBindings(
        startAutoSave = start@{ page ->
            val repository = dependencies.autoSaveRepository ?: return@start
            val client = dependencies.httpClient ?: return@start
            val localFileSystem = dependencies.fileSystem ?: return@start
            val now = dependencies.currentTimeMillis()
            if (
                resolveThreadAutoSaveAvailability(
                    pageThreadId = page.threadId,
                    expectedThreadId = dependencies.threadId,
                    isShowingOfflineCopy = stateBindings.currentIsShowingOfflineCopy(),
                    hasAutoSaveRepository = true,
                    hasHttpClient = true,
                    hasFileSystem = true,
                    isAutoSaveInProgress = stateBindings.currentAutoSaveJob()?.isActive == true,
                    lastAutoSaveTimestampMillis = stateBindings.currentLastAutoSaveTimestampMillis(),
                    nowMillis = now,
                    minIntervalMillis = minIntervalMillis
                ) != ThreadAutoSaveAvailability.Ready
            ) {
                return@start
            }
            val postsSnapshot = page.posts
            val postsFingerprint = dependencies.buildPostsFingerprint(postsSnapshot)
            if (stateBindings.currentLastAutoSavePosts() == postsFingerprint) {
                return@start
            }
            val nextJob = coroutineScope.launch(start = CoroutineStart.LAZY) {
                val runningJob = coroutineContext[Job]
                val attemptStartedAt = dependencies.currentTimeMillis()
                // The save written into the thread's folder (its record replaced), until it is indexed: a cancel after
                // the record was written still indexes it (the index kept the earlier counts and size, or no row).
                var writtenNotIndexed: SavedThread? = null
                try {
                    val saveRuntime = dependencies.buildSaveRuntime(client, localFileSystem)
                    val resolvedTitle = resolveThreadTitle(page.posts.firstOrNull(), dependencies.threadTitle)
                    val autoSaveResult = dependencies.performAutoSave(
                        buildThreadAutoSaveRunnerConfig(
                            threadId = dependencies.threadId,
                            boardId = dependencies.board.id,
                            boardName = dependencies.board.name,
                            boardUrl = dependencies.effectiveBoardUrl,
                            title = resolvedTitle,
                            expiresAtLabel = page.expiresAtLabel,
                            posts = page.posts,
                            isTruncated = page.isTruncated,
                            truncationReason = page.truncationReason,
                            previousTimestampMillis = stateBindings.currentLastAutoSaveTimestampMillis(),
                            attemptStartedAtMillis = attemptStartedAt,
                            completionTimestampMillis = attemptStartedAt
                        ),
                        saveRuntime.autoCallbacks,
                        { },
                        { savedThread -> writtenNotIndexed = savedThread }
                    )
                    val completedAt = dependencies.currentTimeMillis()
                    val applyState = buildThreadAutoSaveUiApplyState(
                        completionState = autoSaveResult.completionState.copy(
                            nextTimestampMillis = completedAt
                        ),
                        threadId = dependencies.threadId
                    )
                    stateBindings.setLastAutoSaveTimestampMillis(applyState.nextTimestampMillis)
                    val indexResult = dependencies.indexSavedThread(
                        repository,
                        applyState.savedThread,
                        applyState.indexFailureMessage
                    )
                    writtenNotIndexed = null
                    if (applyState.savedThread != null && indexResult?.isSuccess != false) {
                        stateBindings.setLastAutoSavePosts(
                            threadAutoSaveMemory(
                                previous = stateBindings.currentLastAutoSavePosts(),
                                fingerprint = postsFingerprint,
                                savedIncompleteMediaCount = applyState.savedThread.incompleteMediaCount
                            )
                        )
                    }
                    if (applyState.failureMessage != null && applyState.failure != null) {
                        dependencies.onFailureLog(applyState.failureMessage, applyState.failure)
                    }
                } catch (cancelled: CancellationException) {
                    writtenNotIndexed?.let { written -> cleanUpAfter(cancelled) { dependencies.indexAfterALateCancel(repository, written) } }
                    throw cancelled
                } finally {
                    stateBindings.setAutoSaveJob(
                        resolveTrackedJobAfterCompletion(
                            trackedJob = stateBindings.currentAutoSaveJob(),
                            runningJob = runningJob
                        )
                    )
                }
            }
            stateBindings.setAutoSaveJob(nextJob)
            nextJob.start()
        }
    )
}

/** Indexes an auto-save whose record was written when a cancel came before its index (run by `cleanUpAfter`). */
private suspend fun ThreadScreenAutoSaveDependencies.indexAfterALateCancel(repository: SavedThreadRepository, written: SavedThread) {
    // Failure logged by the index step; nothing else can be done for a screen being left.
    val _ = indexSavedThread(repository, written, buildThreadAutoSaveIndexFailureMessage(threadId))
}

internal fun buildThreadScreenSaveExecutionBindingsBundle(
    coroutineScope: CoroutineScope,
    manualSaveCoroutineScope: com.valoser.futacha.shared.ui.LastingWork,
    lastingWork: com.valoser.futacha.shared.ui.LastingWork = manualSaveCoroutineScope,
    minIntervalMillis: Long,
    autoSaveStateBindings: ThreadScreenAutoSaveStateBindings,
    autoSaveDependencies: ThreadScreenAutoSaveDependencies,
    manualSaveStateBindings: ThreadScreenManualSaveStateBindings,
    manualSaveDependencies: ThreadScreenManualSaveDependencies,
    manualSaveCallbacks: ThreadScreenManualSaveCallbacks,
    singleMediaSaveStateBindings: ThreadScreenSingleMediaSaveStateBindings,
    singleMediaSaveDependencies: ThreadScreenSingleMediaSaveDependencies,
    singleMediaSaveCallbacks: ThreadScreenSingleMediaSaveCallbacks
): ThreadScreenSaveExecutionBindingsBundle {
    return ThreadScreenSaveExecutionBindingsBundle(
        autoSaveBindings = buildThreadScreenAutoSaveBindings(
            coroutineScope = coroutineScope,
            minIntervalMillis = minIntervalMillis,
            stateBindings = autoSaveStateBindings,
            dependencies = autoSaveDependencies
        ),
        manualSaveBindings = buildThreadScreenManualSaveBindings(
            lastingWork = manualSaveCoroutineScope,
            stateBindings = manualSaveStateBindings,
            dependencies = manualSaveDependencies,
            callbacks = manualSaveCallbacks
        ),
        singleMediaSaveBindings = buildThreadScreenSingleMediaSaveBindings(
            lastingWork = lastingWork,
            stateBindings = singleMediaSaveStateBindings,
            dependencies = singleMediaSaveDependencies,
            callbacks = singleMediaSaveCallbacks
        )
    )
}
