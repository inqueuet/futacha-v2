package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.ui.EndsAfter
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.model.SaveLocation.Companion.toRawString
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.ui.findFutachaVisitedHistoryEntry
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.watch.WatchReadAloudStatusStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.ExperimentalTime
import com.valoser.futacha.shared.ui.board.LocalFutabaThreadColors
import com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.SaveResultDialog
import com.valoser.futacha.shared.ui.board.ScreenContract
import com.valoser.futacha.shared.ui.board.ScreenHistoryCallbacks
import com.valoser.futacha.shared.ui.board.ScreenPreferencesCallbacks
import com.valoser.futacha.shared.ui.board.ScreenPreferencesState
import com.valoser.futacha.shared.ui.board.ThreadScreenDependencies
import com.valoser.futacha.shared.ui.board.autoSavedThreadRepository
import com.valoser.futacha.shared.ui.board.buildScreenContract
import com.valoser.futacha.shared.ui.board.compatibilityStore
import com.valoser.futacha.shared.ui.board.cookieRepository
import com.valoser.futacha.shared.ui.board.fileSystem
import com.valoser.futacha.shared.ui.board.history
import com.valoser.futacha.shared.ui.board.historyCallbacks
import com.valoser.futacha.shared.ui.board.httpClient
import com.valoser.futacha.shared.ui.board.isThreadSummaryFeatureEnabled
import com.valoser.futacha.shared.ui.board.onHistoryCleared
import com.valoser.futacha.shared.ui.board.onHistoryEntryDismissed
import com.valoser.futacha.shared.ui.board.onHistoryEntrySelected
import com.valoser.futacha.shared.ui.board.onHistoryEntryUpdated
import com.valoser.futacha.shared.ui.board.onHistoryExport
import com.valoser.futacha.shared.ui.board.onHistoryExportSelected
import com.valoser.futacha.shared.ui.board.onHistoryExportThenClear
import com.valoser.futacha.shared.ui.board.onHistoryImport
import com.valoser.futacha.shared.ui.board.onHistoryImportSelected
import com.valoser.futacha.shared.ui.board.onHistoryLoadImportPreview
import com.valoser.futacha.shared.ui.board.onHistoryRefresh
import com.valoser.futacha.shared.ui.board.preferencesCallbacks
import com.valoser.futacha.shared.ui.board.preferencesState
import com.valoser.futacha.shared.ui.board.rememberFutabaThreadColorScheme
import com.valoser.futacha.shared.ui.board.rememberFutabaThreadColors
import com.valoser.futacha.shared.ui.board.rememberFutachaSharedRepository
import com.valoser.futacha.shared.ui.board.rememberManualSaveDestinationLauncher
import com.valoser.futacha.shared.ui.board.rememberPhotoSaveDestination
import com.valoser.futacha.shared.ui.board.stateStore
import com.valoser.futacha.shared.ui.board.MediaType
import com.valoser.futacha.shared.ui.board.withOverrides
import com.valoser.futacha.shared.util.StateRef
internal const val WATCH_READ_ALOUD_PROGRESS_UPDATE_STEP = 5
/** How long a read-aloud command waits for segments of a loaded page before it is dropped. */

internal enum class ThreadAiCommandLoadPhase { Loading, Loaded, Failed }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalTime::class)
@Composable
fun ThreadScreen(
    board: BoardSummary,
    screenContract: ScreenContract,
    threadId: String,
    threadTitle: String?,
    initialReplyCount: Int?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onScrollPositionPersist: (threadId: String, index: Int, offset: Int, postId: String?) -> Unit = { _, _, _, _ -> },
    onScrollPositionPersistImmediately: (threadId: String, index: Int, offset: Int, postId: String?) -> Unit = { _, _, _, _ -> },
    threadUrlOverride: String? = null,
    dependencies: ThreadScreenDependencies = ThreadScreenDependencies(),
    onRegisteredThreadUrlClick: (String) -> Boolean = { false },
    aiCommand: FutachaAiCommand? = null,
    onAiCommandConsumed: (FutachaAiCommand) -> Unit = {}
) {
    ThreadScreenContent(
        args = buildThreadScreenContentArgsFromContract(
            board = board,
            screenContract = screenContract,
            threadId = threadId,
            threadTitle = threadTitle,
            initialReplyCount = initialReplyCount,
            onBack = onBack,
            onScrollPositionPersist = onScrollPositionPersist,
            onScrollPositionPersistImmediately = onScrollPositionPersistImmediately,
            threadUrlOverride = threadUrlOverride,
            dependencies = dependencies,
            onRegisteredThreadUrlClick = onRegisteredThreadUrlClick,
            aiCommand = aiCommand,
            onAiCommandConsumed = onAiCommandConsumed,
            modifier = modifier
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalTime::class)
@Composable
fun ThreadScreen(
    board: BoardSummary,
    history: List<ThreadHistoryEntry>,
    threadId: String,
    threadTitle: String?,
    initialReplyCount: Int?,
    modifier: Modifier = Modifier,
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
    httpClient: com.valoser.futacha.shared.network.http.FutachaHttp? = dependencies.httpClient,
    fileSystem: FileSystem? = dependencies.fileSystem,
    cookieRepository: CookieRepository? = dependencies.cookieRepository,
    stateStore: com.valoser.futacha.shared.state.AppStateStore? = dependencies.stateStore,
    autoSavedThreadRepository: SavedThreadRepository? = dependencies.autoSavedThreadRepository,
    preferencesState: ScreenPreferencesState,
    preferencesCallbacks: ScreenPreferencesCallbacks = ScreenPreferencesCallbacks(),
    onRegisteredThreadUrlClick: (String) -> Boolean = { false },
    aiCommand: FutachaAiCommand? = null,
    onAiCommandConsumed: (FutachaAiCommand) -> Unit = {}
) {
    ThreadScreen(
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
        onBack = onBack,
        onScrollPositionPersist = onScrollPositionPersist,
        onScrollPositionPersistImmediately = onScrollPositionPersistImmediately,
        threadUrlOverride = threadUrlOverride,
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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalTime::class, FlowPreview::class)
@Composable
private fun ThreadScreenContent(
    args: ThreadScreenContentArgs
) {
    val compositionLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val preparedSetup = rememberThreadScreenPreparedSetupBundle(args)
    val setupHandles = rememberThreadScreenPreparedSetupHandles(preparedSetup)
    val contextHandles = setupHandles.contextHandles
    val board = contextHandles.board
    val history = contextHandles.history
    val threadId = contextHandles.threadId
    val threadTitle = contextHandles.threadTitle
    val initialReplyCount = contextHandles.initialReplyCount
    val threadUrlOverride = contextHandles.threadUrlOverride
    val requestedOnBack = contextHandles.onBack
    val onScrollPositionPersist = contextHandles.onScrollPositionPersist
    val onScrollPositionPersistImmediately = contextHandles.onScrollPositionPersistImmediately
    val requestedOnHistoryEntrySelected = contextHandles.onHistoryEntrySelected
    val onHistoryEntryDismissed = contextHandles.onHistoryEntryDismissed
    val onHistoryCleared = contextHandles.onHistoryCleared
    val onHistoryEntryUpdated = contextHandles.onHistoryEntryUpdated
    val onHistoryRefresh = contextHandles.onHistoryRefresh
    val onHistoryExport = contextHandles.onHistoryExport
    val onHistoryExportThenClear = contextHandles.onHistoryExportThenClear
    val onHistoryExportSelected = contextHandles.onHistoryExportSelected
    val onHistoryLoadImportPreview = contextHandles.onHistoryLoadImportPreview
    val onHistoryImport = contextHandles.onHistoryImport
    val onHistoryImportSelected = contextHandles.onHistoryImportSelected
    val httpClient = contextHandles.httpClient
    val fileSystem = contextHandles.fileSystem
    val cookieRepository = contextHandles.cookieRepository
    val stateStore = contextHandles.stateStore
    val compatibilityStore = contextHandles.compatibilityStore
    val preferencesState = contextHandles.preferencesState
    val preferencesCallbacks = contextHandles.preferencesCallbacks
    val modifier = contextHandles.modifier
    val runtimeStateRefs = setupHandles.runtimeStateRefs
    val readAloudStateRefs = setupHandles.readAloudStateRefs
    val saveJobStateRefs = setupHandles.saveJobStateRefs
    val interactionStateRefs = setupHandles.interactionStateRefs
    val formStateRefs = setupHandles.formStateRefs
    val refreshStateRefs = setupHandles.refreshStateRefs
    val searchStateRefs = setupHandles.searchStateRefs
    var resolvedThreadUrlOverride by runtimeStateRefs.resolvedThreadUrlOverride
    ThreadUrlOverrideSyncEffect(
        threadUrlOverride = threadUrlOverride,
        resolvedThreadUrlOverride = resolvedThreadUrlOverride,
        onResolvedThreadUrlOverrideChanged = { resolvedThreadUrlOverride = it }
    )
    val screenSetupHandles = setupHandles.setupHandles
    val activeRepository = rememberFutachaSharedRepository(screenSetupHandles.activeRepository)
    val effectiveBoardUrl = screenSetupHandles.effectiveBoardUrl
    val uiState = runtimeStateRefs.uiState
    val runtimeHandles = setupHandles.runtimeHandles
    val snackbarHostState = runtimeHandles.snackbarHostState
    val notices = com.valoser.futacha.shared.ui.board.rememberFutachaNotices(snackbarHostState)
    val coroutineScope = runtimeHandles.coroutineScope
    val externalUrlLauncher = runtimeHandles.externalUrlLauncher
    // Leaving this thread while a reply is posting cancels the request (see runUnlessPosting).
    // The reply send in flight: what it took from the form (kept apart from edits made since, for the draft store).
    var replyAttempt by remember { mutableStateOf<com.valoser.futacha.shared.ui.board.FutachaSendAttempt?>(null) }
    // Where a reply send is recorded while it goes (filled by the reply form's draft persistence).
    val replySendRecord = remember { com.valoser.futacha.shared.ui.board.FutachaSendRecord() }
    val isReplySending = replyAttempt != null
    com.valoser.futacha.shared.ui.ReportPostingInFlight(isReplySending)
    val notifyReplySending: () -> Unit = {
        coroutineScope.launch { snackbarHostState.showSnackbar(THREAD_REPLY_SENDING_MESSAGE) }
    }
    val onBack: () -> Unit = {
        runUnlessPosting(isReplySending, notifyReplySending, Unit) { requestedOnBack() }
    }
    val onHistoryEntrySelected: (ThreadHistoryEntry) -> Unit = { entry ->
        runUnlessPosting(isReplySending, notifyReplySending, Unit) { requestedOnHistoryEntrySelected(entry) }
    }
    val handleUrlClick: (String) -> Unit = { url ->
        runUnlessPosting(isReplySending, notifyReplySending, Unit) { runtimeHandles.handleUrlClick(url) }
    }
    val archiveSearchJson = runtimeHandles.archiveSearchJson
    val persistentBindings = screenSetupHandles.persistentBindings
    val lastUsedDeleteKey = persistentBindings.lastUsedDeleteKey
    val updateLastUsedDeleteKey = persistentBindings.updateLastUsedDeleteKey
    val textSpeaker = runtimeHandles.textSpeaker
    val speechPreferences = androidx.compose.runtime.rememberUpdatedState(LocalFutachaSharedFeatures.current?.preferences.orEmpty())
    val quoteVoiceSpeaker = remember(textSpeaker) {
        QuoteVoiceSpeaker(textSpeaker, { com.valoser.futacha.shared.audio.speechSettingsFromPreferences(speechPreferences.value) }) { base ->
            if (futachaQuoteLowVoice(speechPreferences.value)) quoteVoiceSettings(base) else base
        }
    }
    var readAloudJob by readAloudStateRefs.job
    var readAloudStatus by readAloudStateRefs.status
    var sheetOverlayState by readAloudStateRefs.sheetOverlayState
    var currentReadAloudIndex by readAloudStateRefs.currentIndex
    var readAloudCancelRequestedByUser by readAloudStateRefs.cancelRequestedByUser
    val autoSaveRepository = screenSetupHandles.autoSaveRepository
    val manualSaveRepository = screenSetupHandles.manualSaveRepository
    var autoSaveJob by saveJobStateRefs.autoSaveJob
    var manualSaveJob by saveJobStateRefs.manualSaveJob
    var singleMediaSaveJob by saveJobStateRefs.singleMediaSaveJob
    var refreshThreadJob by saveJobStateRefs.refreshThreadJob
    var isManualSaveInProgress by saveJobStateRefs.isManualSaveInProgress
    var isSingleMediaSaveInProgress by saveJobStateRefs.isSingleMediaSaveInProgress
    val lastAutoSaveTimestamp = saveJobStateRefs.lastAutoSaveTimestamp
    val lastAutoSavePosts = saveJobStateRefs.lastAutoSavePosts
    var isShowingOfflineCopy by saveJobStateRefs.isShowingOfflineCopy
    // "更新前に戻す" shows an older accepted page. Auto-saving it would replace the
    // newer saved copy and prune its media, so it is skipped until the next load.
    val isShowingRestoredSnapshot = (uiState.value as? ThreadUiState.Success)?.isRestoredSnapshot == true
    val drawerState = runtimeHandles.drawerState
    val isDrawerOpen by runtimeHandles.isDrawerOpen
    var actionInProgress by interactionStateRefs.actionInProgress
    var lastBusyActionNoticeAtMillis by interactionStateRefs.lastBusyActionNoticeAtMillis
    val saidaneOverrides = interactionStateRefs.saidaneOverrides
    // Server label each override replaced; once a refresh brings a different
    // one, the server value is shown again instead of the stale local count.
    val saidaneOverrideBaseLabels = remember(threadId) { mutableMapOf<String, String?>() }
    var postOverlayState by interactionStateRefs.postOverlayState
    var isReplyDialogVisible by interactionStateRefs.isReplyDialogVisible
    var selectedThreadFilterOptions by formStateRefs.selectedThreadFilterOptions
    var selectedThreadSortOption by formStateRefs.selectedThreadSortOption
    var threadFilterKeyword by formStateRefs.threadFilterKeyword
    val threadFilterCache = formStateRefs.threadFilterCache
    val persistedSelfPostIdentifiers = persistentBindings.persistedSelfPostIdentifiers
    val selfPostIdentifierSet = persistentBindings.selfPostIdentifierSet
    val isSelfPost = persistentBindings.isSelfPost
    var modalOverlayState by interactionStateRefs.modalOverlayState
    val saveResultMessageState = remember(threadId, board.id) { com.valoser.futacha.shared.ui.toshiaki.ToshiakiResultMessageState() }
    // Setting any new text drops the saved file of the message before it: a later failure said 「保存しました」 with it.
    var saveResultMessage by saveResultMessageState
    val shareSavedFile = com.valoser.futacha.shared.ui.toshiaki.rememberCompatShareLauncher()
    val withSaveDestination = rememberManualSaveDestinationLauncher(
        location = preferencesState.manualSaveLocation,
        onSelected = {
            if (preferencesCallbacks.onSaveFolderPicked(it)) {
                preferencesCallbacks.onSaveDirectorySelectionChanged(com.valoser.futacha.shared.util.SaveDirectorySelection.PICKER)
                com.valoser.futacha.shared.ui.board.SaveFolderRecord.RECORDED
            } else com.valoser.futacha.shared.ui.board.SaveFolderRecord.NOT_RECORDED
        },
        preferredFileManagerPackage = preferencesState.preferredFileManagerPackage
    )
    var saveLocationGuideTarget by remember {
        mutableStateOf<ThreadSaveLocationGuideTarget?>(null)
    }
    var ngFilteringEnabled by interactionStateRefs.ngFilteringEnabled
    val ngHeaders = persistentBindings.ngHeaders
    val ngWords = persistentBindings.ngWords
    var replyName by formStateRefs.replyName
    var replyEmail by formStateRefs.replyEmail
    var replySubject by formStateRefs.replySubject
    var replyComment by formStateRefs.replyComment
    var replyPassword by formStateRefs.replyPassword
    var replyImageData by formStateRefs.replyImageData
    var replyPendingInput by formStateRefs.replyPendingInput
    // The reply's attachment comes back with its text after the process ends or the screen returns (KeptAttachment).
    var replyImageComingBack by remember(board.id, threadId) { mutableStateOf(false) }
    com.valoser.futacha.shared.ui.board.KeptAttachment(
        fileSystem = fileSystem,
        screenKey = "thread:${board.id}/$threadId",
        formKey = com.valoser.futacha.shared.ui.board.thread.futachaPostFormKey(isReply = true, effectiveBoardUrl),
        attachment = replyImageData,
        onRestored = { replyImageData = it },
        onComingBack = { replyImageComingBack = it },
        onNotRead = { coroutineScope.launch { notices(com.valoser.futacha.shared.ui.board.KEPT_ATTACHMENT_NOT_READ_NOTICE) } },
        onNotKept = { coroutineScope.launch { notices(com.valoser.futacha.shared.ui.board.KEPT_ATTACHMENT_NOT_KEPT_NOTICE) } },
    )
    val readAloudStateBindings = buildThreadScreenReadAloudStateBindings(
        ThreadScreenReadAloudStateInputs(
            currentJob = { readAloudJob },
            currentStatus = { readAloudStatus },
            currentIndex = { currentReadAloudIndex },
            currentCancelRequestedByUser = { readAloudCancelRequestedByUser },
            setJob = { readAloudJob = it },
            setStatus = { readAloudStatus = it },
            setIndex = { currentReadAloudIndex = it },
            setCancelRequestedByUser = { readAloudCancelRequestedByUser = it }
        )
    )
    val stateRuntimeBindingsBundle = buildThreadScreenStateRuntimeBindingsBundle(
        runtimeJobInputs = ThreadScreenRuntimeJobInputs(
            readAloudStateBindings = readAloudStateBindings,
            onStopPlayback = textSpeaker::stop,
            onPausePlayback = textSpeaker::interrupt,
            currentAutoSaveJob = { autoSaveJob },
            setAutoSaveJob = { autoSaveJob = it },
            currentManualSaveJob = { manualSaveJob },
            setManualSaveJob = { manualSaveJob = it },
            currentSingleMediaSaveJob = { singleMediaSaveJob },
            setSingleMediaSaveJob = { singleMediaSaveJob = it },
            currentRefreshThreadJob = { refreshThreadJob },
            setRefreshThreadJob = { refreshThreadJob = it },
            setIsManualSaveInProgress = { isManualSaveInProgress = it },
            setIsSingleMediaSaveInProgress = { isSingleMediaSaveInProgress = it },
            onDismissReadAloudOverlay = {
                sheetOverlayState = dismissThreadReadAloudOverlay(sheetOverlayState)
            }
        ),
        messageNgInputs = ThreadScreenMessageNgInputs(
            coroutineScope = coroutineScope,
            showSnackbar = notices,
            screenPreferencesCallbacks = preferencesCallbacks,
            stateStore = stateStore,
            onFallbackHeadersChanged = persistentBindings.onFallbackHeadersChanged,
            onFallbackWordsChanged = persistentBindings.onFallbackWordsChanged,
            currentHeaders = { ngHeaders },
            currentWords = { ngWords },
            isFilteringEnabled = { ngFilteringEnabled },
            setFilteringEnabled = { ngFilteringEnabled = it }
        ),
        formInputs = ThreadScreenFormInputs(
            currentFilterOptions = { selectedThreadFilterOptions },
            currentFilterSortOption = { selectedThreadSortOption },
            currentFilterKeyword = { threadFilterKeyword },
            setFilterOptions = { selectedThreadFilterOptions = it },
            setFilterSortOption = { selectedThreadSortOption = it },
            setFilterKeyword = { threadFilterKeyword = it },
            currentReplyName = { replyName },
            currentReplyEmail = { replyEmail },
            currentReplySubject = { replySubject },
            currentReplyComment = { replyComment },
            currentReplyPassword = { replyPassword },
            currentReplyImageData = { replyImageData },
            currentReplyPendingInput = { replyPendingInput },
            setReplyName = { replyName = it },
            setReplyEmail = { replyEmail = it },
            setReplySubject = { replySubject = it },
            setReplyComment = { replyComment = it },
            setReplyPassword = { replyPassword = it },
            setReplyImageData = { replyImageData = it },
            setReplyPendingInput = { replyPendingInput = it },
            isReplyDialogVisible = { isReplyDialogVisible },
            setReplyDialogVisible = { isReplyDialogVisible = it }
        )
    )
    val stateRuntimeHandles = resolveThreadScreenStateRuntimeHandles(stateRuntimeBindingsBundle)
    val messageRuntime = stateRuntimeHandles.messageRuntime
    val showMessage = messageRuntime.showMessage
    val showOptionalMessage = messageRuntime.showOptionalMessage
    val applyThreadSaveErrorState = messageRuntime.applySaveErrorState
    val readAloudRuntimeBindings = stateRuntimeHandles.readAloudRuntimeBindings
    val cancelActiveReadAloud = readAloudRuntimeBindings.cancelActive
    val stopReadAloud = readAloudRuntimeBindings.stop
    val jobBindings = stateRuntimeHandles.jobBindings
    val threadNgMutationCallbacks = stateRuntimeHandles.threadNgMutationCallbacks
    val threadFilterBinding = stateRuntimeHandles.threadFilterBinding
    val replyDialogBinding = stateRuntimeHandles.replyDialogBinding
    ThreadReplyDialogAutofillEffect(
        isReplyDialogVisible = isReplyDialogVisible,
        lastUsedDeleteKey = lastUsedDeleteKey,
        replyDialogBinding = replyDialogBinding
    )
    var isRefreshing by refreshStateRefs.isRefreshing
    var manualRefreshGeneration by refreshStateRefs.manualRefreshGeneration
    var isHistoryRefreshing by refreshStateRefs.isHistoryRefreshing
    var saveProgress by saveJobStateRefs.saveProgress
    val isPrivacyFilterEnabled = screenSetupHandles.isPrivacyFilterEnabled
    val currentState = uiState.value
    val initialHistoryEntry = screenSetupHandles.initialHistoryEntry
    val newPostTracker = remember(effectiveBoardUrl, threadId) {
        ThreadNewPostTracker(knownViewedPostCount(initialHistoryEntry), initialHistoryEntry?.lastViewedSnapshot?.lastPostId)
    }
    val lazyListState = runtimeHandles.lazyListState
    val actionStateBindings = ThreadScreenActionStateBindings(
        currentActionInProgress = { actionInProgress },
        setActionInProgress = { actionInProgress = it },
        currentLastBusyNoticeAtMillis = { lastBusyActionNoticeAtMillis },
        setLastBusyNoticeAtMillis = { lastBusyActionNoticeAtMillis = it }
    )
    val actionDependencies = ThreadScreenActionDependencies(
        busyNoticeIntervalMillis = ACTION_BUSY_NOTICE_INTERVAL_MS,
        showMessage = showMessage,
        onDebugLog = { message -> Logger.d(THREAD_ACTION_LOG_TAG, message) },
        onInfoLog = { message -> Logger.i(THREAD_ACTION_LOG_TAG, message) },
        onErrorLog = { message, error -> Logger.e(THREAD_ACTION_LOG_TAG, message, error) }
    )
    val historyRefreshStateBindings = ThreadScreenHistoryRefreshStateBindings(
        currentIsHistoryRefreshing = { isHistoryRefreshing },
        setIsHistoryRefreshing = { isHistoryRefreshing = it }
    )
    val threadHiding = remember(board.id, threadId) { FutachaThreadHiding() }
    var displayedPostsLayout by remember(threadId) { mutableStateOf(ThreadDisplayedPostsLayout(reported = false)) }
    var readAloudForeground by remember { mutableStateOf(true) }
    var readAloudScrollJob by remember { mutableStateOf<Job?>(null) }
    com.valoser.futacha.shared.ui.toshiaki.ToshiakiForegroundLifecycleEffect { foreground ->
        readAloudForeground = foreground
        if (!foreground) readAloudScrollJob?.cancel()
    }
    val readAloudCallbacks = ThreadScreenReadAloudCallbacks(
        showMessage = showMessage,
        showOptionalMessage = showOptionalMessage,
        scrollToPostIndex = { postIndex ->
            // Segments index the displayed posts; the list has summary/notice
            // rows ahead of them.
            // A background Compose frame clock is paused. Speech must never await its animation.
            readAloudScrollJob?.cancel()
            if (readAloudForeground) readAloudScrollJob = coroutineScope.launch {
                lazyListState.animateScrollToItem(displayedPostsLayout.itemsBeforePosts.coerceAtLeast(0) + postIndex)
            }
        },
        speakText = quoteVoiceSpeaker::speak,
        hintNextTexts = quoteVoiceSpeaker::hintNext,
        cancelActiveReadAloud = cancelActiveReadAloud,
        interruptActiveReadAloud = { interruptThreadReadAloud(readAloudStateBindings, textSpeaker::interrupt) }
    )
    var hasRestoredInitialScroll by refreshStateRefs.hasRestoredInitialScroll
    val offlineLookupContext = screenSetupHandles.offlineLookupContext
    val offlineSources = screenSetupHandles.offlineSources
    val originalAsyncRuntimeBindings = buildThreadScreenAsyncRuntimeBindingsBundle(
        ThreadScreenAsyncRuntimeInputs(
            currentAutoSaveJob = { autoSaveJob },
            setAutoSaveJob = { autoSaveJob = it },
            currentLastAutoSaveTimestampMillis = { lastAutoSaveTimestamp.value },
            setLastAutoSaveTimestampMillis = { lastAutoSaveTimestamp.value = it },
            currentLastAutoSavePosts = { lastAutoSavePosts.value },
            setLastAutoSavePosts = { lastAutoSavePosts.value = it },
            currentIsShowingOfflineCopy = { isShowingOfflineCopy },
            currentManualSaveJob = { manualSaveJob },
            setManualSaveJob = { manualSaveJob = it },
            setIsManualSaveInProgress = { isManualSaveInProgress = it },
            currentIsManualSaveInProgress = { isManualSaveInProgress },
            currentIsSingleMediaSaveInProgress = { isSingleMediaSaveInProgress },
            setSaveProgress = { saveProgress = it },
            currentUiState = { uiState.value },
            showMessage = showMessage,
            applySaveErrorState = applyThreadSaveErrorState,
            onOpenSaveDirectoryPicker = {
                saveLocationGuideTarget = ThreadSaveLocationGuideTarget.DirectoryPicker
            },
            onOpenSaveSettings = {
                saveLocationGuideTarget = ThreadSaveLocationGuideTarget.SaveSettings
            },
            currentSingleMediaSaveJob = { singleMediaSaveJob },
            setSingleMediaSaveJob = { singleMediaSaveJob = it },
            setIsSingleMediaSaveInProgress = { isSingleMediaSaveInProgress = it },
            showOptionalMessage = showOptionalMessage,
            currentRefreshThreadJob = { refreshThreadJob },
            setRefreshThreadJob = { refreshThreadJob = it },
            currentManualRefreshGeneration = { manualRefreshGeneration },
            setManualRefreshGeneration = { manualRefreshGeneration = it },
            setIsRefreshing = { isRefreshing = it },
            setUiState = { nextState ->
                if (nextState is ThreadUiState.Success) {
                    newPostTracker.onPostsLoaded(nextState.page.posts, complete = !nextState.page.isTruncated)
                }
                uiState.value = nextState
            },
            setResolvedThreadUrlOverride = { resolvedThreadUrlOverride = it },
            setIsShowingOfflineCopy = { isShowingOfflineCopy = it },
            onHistoryEntryUpdated = onHistoryEntryUpdated,
            onRestoreManualRefreshScroll = { successUiState, savedIndex, savedOffset ->
                restoreThreadScrollPositionSafely(
                    listState = lazyListState,
                    savedIndex = savedIndex,
                    savedOffset = savedOffset,
                    totalItems = countThreadContentItems(
                        page = successUiState.page,
                        embeddedHtml = successUiState.embeddedHtml,
                        hasSummary = isThreadSummaryFeatureEnabled(preferencesState)
                    ),
                    onFailure = { message, _ ->
                        Logger.w(THREAD_SCREEN_TAG, message)
                    }
                )
            }
        )
    )
    val saveError: (ThreadManualSaveErrorState) -> Unit = { failure ->
        saveResultMessage = failure.message
        if (failure.shouldOpenDirectoryPicker) {
            saveLocationGuideTarget = ThreadSaveLocationGuideTarget.DirectoryPicker
        }
    }
    val asyncRuntimeBindingsBundle = originalAsyncRuntimeBindings.copy(
        manualSaveCallbacks = originalAsyncRuntimeBindings.manualSaveCallbacks.copy(
            showMessage = { saveResultMessage = it }, applySaveErrorState = saveError
        ),
        singleMediaSaveCallbacks = originalAsyncRuntimeBindings.singleMediaSaveCallbacks.copy(
            showMessage = { saveResultMessage = it },
            showOptionalMessage = { if (it != null) saveResultMessage = it },
            applySaveErrorState = saveError,
            onSaved = { saved, location ->
                saveResultMessageState.attach(com.valoser.futacha.shared.ui.toshiaki.ToshiakiSaveResultAction.Share(saved, location))
            }
        )
    )
    val asyncBindingsBundle = rememberThreadScreenAsyncBindingsBundle(
        coroutineScope = coroutineScope,
        manualSaveCoroutineScope = args.longRunningScope ?: compositionLastingWork,
        activeRepository = activeRepository,
        history = history,
        threadId = threadId,
        threadTitle = threadTitle,
        board = board,
        effectiveBoardUrl = effectiveBoardUrl,
        resolvedThreadUrlOverride = resolvedThreadUrlOverride,
        archiveSearchJson = archiveSearchJson,
        offlineLookupContext = offlineLookupContext,
        offlineSources = offlineSources,
        httpClient = httpClient,
        fileSystem = fileSystem,
        autoSaveRepository = autoSaveRepository,
        manualSaveRepository = manualSaveRepository,
        compatibilityStore = compatibilityStore,
        asyncRuntimeBindingsBundle = asyncRuntimeBindingsBundle,
        preferencesState = preferencesState
    )
    val asyncHandles = resolveThreadScreenAsyncHandles(asyncBindingsBundle)
    val threadDeleteByUserActionCallbacks = asyncHandles.threadDeleteByUserActionCallbacks
    val threadReplyActionCallbacks = asyncHandles.threadReplyActionCallbacks
    val autoSaveBindings = asyncHandles.autoSaveBindings
    val manualSaveBindings = asyncHandles.manualSaveBindings
    val choosePhotoSaveDestination = rememberPhotoSaveDestination(
        httpClient, fileSystem, LocalFutachaSharedFeatures.current?.preferences.orEmpty(), LocalFutachaSharedFeatures.current?.store
    ) { saveResultMessage = it }
    val singleMediaSaveBindings = asyncHandles.singleMediaSaveBindings.copy(
        savePreviewMedia = { entry ->
            if (!isManualSaveInProgress && !isSingleMediaSaveInProgress) {
                choosePhotoSaveDestination(entry.url) {
                    withSaveDestination { location ->
                        if (location == null) asyncHandles.singleMediaSaveBindings.savePreviewMedia(entry)
                        else asyncHandles.singleMediaSaveBindings.saveToLocation(entry, location)
                    }
                }
            }
        }
    )
    // Counts thread loads for the "更新前に戻す" snapshot (FutachaThreadFeatureHost).
    var threadLoadGeneration by remember(threadId) { mutableLongStateOf(0L) }
    val loadBindings = asyncHandles.loadBindings.let { bindings ->
        bindings.copy(
            startManualRefresh = { index, offset ->
                threadLoadGeneration += 1L
                bindings.startManualRefresh(index, offset)
            },
            refreshThread = {
                threadLoadGeneration += 1L
                bindings.refreshThread()
            }
        )
    }
    val startManualRefresh = loadBindings.startManualRefresh
    val handleThreadSaveRequest: () -> Unit = {
        if (!isManualSaveInProgress && !isSingleMediaSaveInProgress) {
            withSaveDestination { location ->
                if (location == null) manualSaveBindings.handleThreadSaveRequest()
                else manualSaveBindings.saveToLocation(location)
            }
        }
    }
    val runtimeLifecycleBindings = buildThreadScreenLifecycleBindings(
        coroutineScope = coroutineScope,
        resolvePauseMessage = readAloudRuntimeBindings.pause,
        onShowPauseMessage = snackbarHostState::showSnackbar,
        onStopReadAloud = stopReadAloud,
        onCloseTextSpeaker = textSpeaker::close,
        onResetJobsForThreadChange = { jobBindings.resetForThreadChange() },
        onCancelAllJobs = {
            // A save the person asked for (the page, one picture or video) outlives this composition: it is lasting work.
            autoSaveJob?.cancel()
            refreshThreadJob?.cancel()
        },
        isDrawerOpen = { isDrawerOpen },
        onCloseDrawer = drawerState::close,
        isSearchActive = { searchStateRefs.isSearchActive.value },
        onExitSearch = { searchStateRefs.isSearchActive.value = false },
        onBack = onBack,
        onRefreshThread = loadBindings.refreshThread
    )
    val pauseReadAloud = runtimeLifecycleBindings.pauseReadAloud
    // The dispose steps run with the newest bindings, not those of the composition the effect started in.
    val latestLifecycleBindings by rememberUpdatedState(runtimeLifecycleBindings)
    DisposableEffect(textSpeaker) {
        onDispose {
            latestLifecycleBindings.onTextSpeakerDispose()
        }
    }
    LaunchedEffect(threadId) {
        runtimeLifecycleBindings.onThreadChanged()
    }
    DisposableEffect(Unit) {
        onDispose {
            latestLifecycleBindings.onScreenDispose()
        }
    }
    BackHandler {
        runtimeLifecycleBindings.onBackPressed()
    }

    val appUnlocked = com.valoser.futacha.shared.ui.LocalFutachaAppUnlocked.current
    LaunchedEffect(appUnlocked) { if (!appUnlocked) stopReadAloud() }
    val speechAppLock = com.valoser.futacha.shared.ui.LocalFutachaAppLockHolder.current
    // A lock stops the speaker of the newest composition (a replaced speaker read on under the lock).
    val latestStopReadAloud by rememberUpdatedState(stopReadAloud)
    LaunchedEffect(speechAppLock) {
        // App-lock changes must stop speech even while UI recomposition is paused.
        // The app lock stops a reading in the background too (the screen's frames are paused there).
        @Suppress("CollectWhileStopped")
        speechAppLock?.sessionUnlocked?.collect { unlocked -> if (!unlocked) latestStopReadAloud() }
    }
    val refreshThread = loadBindings.refreshThread

    // Keyed on the repository too: on Android the first frame can use the
    // "通信機能を初期化中です" placeholder (process-death restore, deep link), and the
    // first load must run again once the real repository replaces it.
    LaunchedEffect(effectiveBoardUrl, threadId, activeRepository) {
        runtimeLifecycleBindings.onInitialRefresh()
    }

    var isSearchActive by searchStateRefs.isSearchActive
    val searchQueryState = searchStateRefs.searchQuery
    // Worked out from the query again, never saved a second time: the saved state holds the query once.
    var debouncedThreadSearchQuery by remember(threadId) {
        mutableStateOf(resolveThreadDebouncedSearchQuery(searchQueryState.value))
    }
    LaunchedEffect(searchQueryState) {
        snapshotFlow { searchQueryState.value }
            .map(::resolveThreadDebouncedSearchQuery)
            .distinctUntilChanged()
            .debounce(::resolveThreadSearchDebounceMillis)
            .collect { debouncedThreadSearchQuery = it }
    }
    var currentSearchResultIndex by searchStateRefs.currentSearchResultIndex
    val shouldPrepareReadAloudForAiCommand = when (args.aiCommand?.action) {
        FutachaAiAction.StartThreadReadAloud,
        FutachaAiAction.NextThreadReadAloud,
        FutachaAiAction.PreviousThreadReadAloud -> true
        else -> false
    }
    val postTextCache = remember(threadId) { ThreadPostTextCache() }
    val isReadAloudActive by remember { derivedStateOf { readAloudStatus != ReadAloudStatus.Idle } }
    val derivedRuntimeState = rememberThreadScreenDerivedRuntimeState(
        currentState,
        initialReplyCount,
        threadTitle,
        sheetOverlayState.isReadAloudControlsVisible,
        ReadAloudStatus.Idle,
        shouldPrepareReadAloudForCommand = shouldPrepareReadAloudForAiCommand || isReadAloudActive,
        lazyListState,
        isOfflineCopy = isShowingOfflineCopy,
        isSearchActive,
        debouncedThreadSearchQuery,
        searchPosts = displayedPostsLayout.takeIf { it.reported }?.posts,
        postTextCache = postTextCache,
        displayedPostsLayout = displayedPostsLayout
    )
    val derivedUiState = derivedRuntimeState.derivedUiState
    val currentSuccessState = derivedUiState.successState
    // Posts hidden by NG leave the attachment list and the viewer's paging (re-audit M33; ふたばー風 does the same).
    val ngHiddenPostIds = displayedPostsLayout.ngHiddenPostIds
    val feedbackFeatures = LocalFutachaSharedFeatures.current
    val feedbackPage = (currentState as? ThreadUiState.Success)?.page
    val feedbackVisibleIds = remember(displayedPostsLayout.posts) { displayedPostsLayout.posts.mapTo(HashSet()) { it.id } }
    ThreadOpeningSummaryEffect(
        "${board.id}/$threadId", knownViewedPostCount(initialHistoryEntry), feedbackPage?.posts, selfPostIdentifierSet,
        ngHiddenPostIds + displayedPostsLayout.collapsedPostIds,
        enabled = feedbackFeatures?.rawValue(THREAD_OPEN_SUMMARY_KEY) != "OFF",
        live = currentState is ThreadUiState.Success && !currentState.isArchived && !currentState.confirmedGone && !isShowingOfflineCopy &&
            !isShowingRestoredSnapshot && !LocalFutachaStaticThreadView.current &&
            feedbackPage?.posts?.all { it.id in feedbackVisibleIds || it.id in ngHiddenPostIds || it.id in displayedPostsLayout.collapsedPostIds } == true,
        truncated = feedbackPage?.let { it.isTruncated || !it.quoteReferencesComplete } == true,
        baselineLastPostId = initialHistoryEntry?.lastViewedSnapshot?.lastPostId,
        onNotice = showMessage
    )
    ThreadViewedObservationEffect(feedbackFeatures?.appStateStore, board.id, threadId, feedbackPage,
        live = currentState is ThreadUiState.Success && !currentState.isArchived &&
            !currentState.confirmedGone && !isShowingOfflineCopy && !isShowingRestoredSnapshot && !LocalFutachaStaticThreadView.current)
    ThreadStatusObservationEffect(feedbackFeatures?.appStateStore, board.id, board.url, threadId, feedbackPage,
        live = currentState is ThreadUiState.Success && !currentState.isArchived && !currentState.confirmedGone && !isShowingOfflineCopy &&
            !isShowingRestoredSnapshot && !LocalFutachaStaticThreadView.current,
        gone = !LocalFutachaStaticThreadView.current && !isShowingRestoredSnapshot &&
            ((currentState as? ThreadUiState.Error)?.confirmedGone == true || ((currentState as? ThreadUiState.Success)?.let { it.isArchived || it.confirmedGone } == true)))

    val mediaPosts = remember(derivedUiState.currentPosts, ngHiddenPostIds) {
        if (ngHiddenPostIds.isEmpty()) derivedUiState.currentPosts
        else derivedUiState.currentPosts.filterNot { it.id in ngHiddenPostIds }
    }
    val latestMediaPreviewPosts = rememberUpdatedState(mediaPosts)
    var mediaPreviewCollection by remember(threadId) {
        mutableStateOf(
            MediaPreviewCollection(
                entries = emptyList(),
                indexByKey = emptyMap()
            )
        )
    }
    var mediaPreviewCollectionPosts by remember(threadId) {
        mutableStateOf<List<Post>?>(null)
    }
    val mediaPreviewCollectionMutex = remember(threadId) { Mutex() }
    val ensureMediaPreviewCollection: suspend () -> MediaPreviewCollection = {
        mediaPreviewCollectionMutex.withLock {
            val currentPosts = latestMediaPreviewPosts.value
            if (mediaPreviewCollectionPosts === currentPosts) {
                mediaPreviewCollection
            } else {
                buildStableMediaPreviewCollection(
                    currentPosts = { latestMediaPreviewPosts.value },
                    buildCollection = { posts ->
                        withContext(AppDispatchers.parsing) {
                            buildMediaPreviewCollection(posts)
                        }
                    }
                ).let { stable ->
                    mediaPreviewCollectionPosts = stable.posts
                    mediaPreviewCollection = stable.collection
                    stable.collection
                }
            }
        }
    }
    val mediaPreviewEntries = mediaPreviewCollection.entries
    var mediaPreviewState by searchStateRefs.mediaPreviewState
    // These belong to the preview open now, which is not kept across a process ending: kept there too, they opened the
    // attachment list when an unrelated picture was closed afterwards (re-audit L41).
    var restoreGalleryAfterMediaPreview by remember { mutableStateOf(false) }
    var restoreGalleryAfterAttachmentAction by remember { mutableStateOf(false) }
    val setMediaPreviewState: (ThreadMediaPreviewState) -> Unit = { nextState ->
        val isDismissingPreview = mediaPreviewState.previewMediaIndex != null && nextState.previewMediaIndex == null
        mediaPreviewState = nextState
        if (isDismissingPreview && restoreGalleryAfterMediaPreview) {
            restoreGalleryAfterMediaPreview = false
            modalOverlayState = openThreadGalleryOverlay(modalOverlayState)
        }
    }
    LaunchedEffect(derivedUiState.currentPosts) {
        if (mediaPreviewCollectionPosts !== null && mediaPreviewCollectionPosts !== derivedUiState.currentPosts) {
            if (mediaPreviewState.previewMediaIndex != null) {
                // The viewer is open: rebuild now and keep showing the same media.
                val previousEntries = mediaPreviewCollection.entries
                val rebuilt = ensureMediaPreviewCollection()
                setMediaPreviewState(relocateThreadMediaPreviewState(mediaPreviewState, previousEntries, rebuilt))
                return@LaunchedEffect
            }
            mediaPreviewCollectionPosts = null
            mediaPreviewCollection = MediaPreviewCollection(
                entries = emptyList(),
                indexByKey = emptyMap()
            )
        }
    }

    val currentPageForAutoSave = derivedUiState.currentPage
    val isCurrentThreadInHistory = findFutachaVisitedHistoryEntry(
        history = history,
        threadId = threadId,
        boardId = board.id,
        boardUrl = effectiveBoardUrl
    ) != null
    LaunchedEffect(isCurrentThreadInHistory) {
        if (!isCurrentThreadInHistory) autoSaveJob?.cancel()
    }
    val autoSaveBlockedByVisibleCopy = isShowingOfflineCopy || isShowingRestoredSnapshot
    val autoSaveEffectState = rememberThreadAutoSaveEffectState(
        currentPageForAutoSave = currentPageForAutoSave,
        threadId = threadId,
        isShowingOfflineCopy = autoSaveBlockedByVisibleCopy,
        autoSaveRepository = autoSaveRepository.takeIf { isCurrentThreadInHistory },
        httpClient = httpClient,
        fileSystem = fileSystem,
        autoSaveJob = autoSaveJob,
        lastAutoSaveTimestampMillis = lastAutoSaveTimestamp.value
    )
    ThreadAutoSaveLaunchEffect(
        threadId = threadId,
        currentPageForAutoSave = currentPageForAutoSave,
        isShowingOfflineCopy = autoSaveBlockedByVisibleCopy,
        httpClient = httpClient,
        fileSystem = fileSystem,
        autoSaveEffectState = autoSaveEffectState,
        lastAutoSaveTimestampMillis = lastAutoSaveTimestamp.value,
        onStartAutoSave = autoSaveBindings.startAutoSave
    )

    val resolvedReplyCount = derivedUiState.resolvedReplyCount
    val resolvedThreadTitle = derivedUiState.resolvedThreadTitle
    val statusLabel = derivedUiState.statusLabel
    val readAloudSegments = derivedRuntimeState.readAloudSegments
    val readAloudDependencies = threadScreenReadAloudDependencies(readAloudSegments, threadHiding::mayBeRead)
    ThreadReadAloudWatchEffects(board.id, effectiveBoardUrl, threadId, readAloudSegments,
        currentStatus = { readAloudStatus }, currentIndex = { currentReadAloudIndex },
        setIndex = { currentReadAloudIndex = it })
    DisposableEffect(board.id, effectiveBoardUrl, threadId) {
        onDispose {
            WatchReadAloudStatusStore.clearIfMatches(
                boardId = board.id,
                boardUrl = effectiveBoardUrl,
                threadId = threadId
            )
        }
    }
    // Watch pause/stop reach this screen directly, also while the activity is
    // stopped (recomposition paused) or locked, instead of waiting in the AI
    // command queue for the UI (C-4/D7).
    val currentRemotePause by rememberUpdatedState(pauseReadAloud)
    val currentRemotePauseRef = StateRef({ currentRemotePause })
    val currentRemoteStop by rememberUpdatedState(stopReadAloud)
    val currentRemoteStopRef = StateRef({ currentRemoteStop })
    ThreadReadAloudRemoteControlEffect(
        board = board,
        currentRemotePauseRef = currentRemotePauseRef,
        currentRemoteStopRef = currentRemoteStopRef,
        effectiveBoardUrl = effectiveBoardUrl,
        threadId = threadId,
    )
    val firstVisibleSegmentIndex = derivedRuntimeState.firstVisibleSegmentIndex

    val currentPage = derivedUiState.currentPage
    LaunchedEffect(currentPage) {
        val posts = currentPage?.posts ?: return@LaunchedEffect
        if (saidaneOverrides.isEmpty()) return@LaunchedEffect
        dropSupersededSaidaneOverrides(posts, saidaneOverrides, saidaneOverrideBaseLabels)
    }
    val searchMatches = derivedRuntimeState.searchMatches
    val postHighlightRanges = derivedRuntimeState.postHighlightRanges
    val jumpHighlightState = remember(threadId) { com.valoser.futacha.shared.ui.TimedShowState<String>() }
    var jumpHighlightedPostId by jumpHighlightState
    with(jumpHighlightState) { EndsAfter { 2_500 } }
    var postScrollRequestSequence by remember(threadId) { mutableLongStateOf(0L) }
    var postScrollRequest by remember(threadId) { mutableStateOf<ThreadPostScrollRequest?>(null) }
    val requestPostScroll: (Post) -> Unit = { post ->
        jumpHighlightedPostId = post.id
        postScrollRequestSequence += 1L
        postScrollRequest = ThreadPostScrollRequest(
            post = post,
            requestId = postScrollRequestSequence
        )
    }
    val threadContentItemCount = countThreadContentItems(
        page = currentPage,
        embeddedHtml = currentSuccessState?.embeddedHtml.orEmpty(),
        hasSummary = isThreadSummaryFeatureEnabled(preferencesState)
    )
    val initialScrollRestoreState = rememberThreadInitialScrollRestoreState(
        hasRestoredInitialScroll,
        initialHistoryEntry,
        threadContentItemCount.takeIf { it > 0 }
    )
    ThreadInitialScrollRestoreEffect(
        threadId = threadId,
        restoreState = initialScrollRestoreState,
        lazyListState = lazyListState,
        displayedPostsLayout = displayedPostsLayout,
        onRestoreCompleted = { hasRestoredInitialScroll = true },
        onRestoreFailed = { message, _ ->
            Logger.w(THREAD_SCREEN_TAG, message)
        },
        // The local copy shown first may lack the saved post; restore again on
        // the network page instead of persisting a wrong position (C5).
        isProvisionalContent = isShowingOfflineCopy && refreshThreadJob?.isActive == true,
        currentPage = currentPage
    )
    val jumpRows = displayedPostsLayout.posts
    // 12-8: the post the continue-reading shortcut opened the thread at; the read-aloud continues from it once its
    // segments are there (they are built when the read-aloud controls open).
    var readAloudContinuePostId by remember(board.id, threadId) { mutableStateOf<String?>(null) }
    ThreadSearchJumpEffect(
        threadUrl = {
            com.valoser.futacha.shared.site.siteCanonicalBoardUrlOf(effectiveBoardUrl)
                ?.let { com.valoser.futacha.shared.site.siteThreadUrlOnBoard(it, threadId) }
                ?: resolvedThreadUrlOverride.orEmpty()
        },
        rows = jumpRows,
        ready = {
            currentState is ThreadUiState.Error ||
                (currentState is ThreadUiState.Success && !isRefreshing &&
                    (!initialScrollRestoreState.shouldRestore || jumpRows.isEmpty()) &&
                    currentState.page.posts.all {
                        it.id in feedbackVisibleIds || it.id in ngHiddenPostIds ||
                            it.id in displayedPostsLayout.collapsedPostIds
                    })
        },
        onUnavailable = { coroutineScope.launch { snackbarHostState.showSnackbar(THREAD_SEARCH_JUMP_UNAVAILABLE) } },
        matchesPost = { request, post -> request.matchesPost(post) },
        onJump = { requestPostScroll(jumpRows[it]) },
        onContinueReadAloud = { index ->
            val post = jumpRows[index]
            requestPostScroll(post)
            readAloudContinuePostId = post.id
        }
    )
    ThreadSearchIndexEffects(
        searchQuery = debouncedThreadSearchQuery,
        threadId = threadId,
        searchMatches = searchMatches,
        currentSearchResultIndex = currentSearchResultIndex,
        onCurrentSearchResultIndexChanged = { currentSearchResultIndex = it }
    )
    ThreadScrollPersistenceEffect(
        threadId = threadId,
        lazyListState = lazyListState,
        displayedPostsLayout = displayedPostsLayout,
        onScrollPositionPersist = onScrollPositionPersist,
        onScrollPositionPersistImmediately = onScrollPositionPersistImmediately,
        scrollPersistenceReady = resolveThreadScrollPersistenceReady(
            hasRestoredInitialScroll = hasRestoredInitialScroll,
            hasInitialHistoryEntry = initialHistoryEntry != null,
            actualContentItemCount = threadContentItemCount
        )
    )
    val overlayStateBindings = ThreadScreenOverlayStateBindings(
        currentModalOverlayState = { modalOverlayState },
        setModalOverlayState = { modalOverlayState = it },
        currentSheetOverlayState = { sheetOverlayState },
        setSheetOverlayState = { sheetOverlayState = it },
        currentPostOverlayState = { postOverlayState },
        setPostOverlayState = { postOverlayState = it }
    )
    val interactionUiBindings = buildThreadScreenInteractionUiWiring(
        ThreadScreenInteractionUiWiringInputs(
            lastingWork = args.longRunningScope ?: compositionLastingWork,
            coroutineScope = coroutineScope,
            lazyListState = lazyListState,
            drawerState = drawerState,
            notices = notices,
            overlayStateBindings = overlayStateBindings,
            mediaPreviewState = { mediaPreviewState },
            setMediaPreviewState = setMediaPreviewState,
            mediaPreviewEntries = { mediaPreviewEntries },
            ensureMediaPreviewCollection = ensureMediaPreviewCollection,
            actionStateBindings = actionStateBindings,
            actionDependencies = actionDependencies,
            historyRefreshStateBindings = historyRefreshStateBindings,
            onHistoryRefresh = onHistoryRefresh,
            onHistoryExport = onHistoryExport,
            onHistoryExportThenClear = onHistoryExportThenClear,
            onHistoryExportSelected = onHistoryExportSelected,
            onHistoryLoadImportPreview = onHistoryLoadImportPreview,
            onHistoryImport = onHistoryImport,
            onHistoryImportSelected = onHistoryImportSelected,
            readAloudStateBindings = readAloudStateBindings,
            readAloudCallbacks = readAloudCallbacks,
            readAloudDependencies = readAloudDependencies,
            replyDialogBinding = replyDialogBinding,
            currentIsRefreshing = { isRefreshing },
            onScrollToPostIndex = { postIndex ->
                currentSuccessState?.page?.posts?.getOrNull(postIndex)?.let(requestPostScroll)
            },
            currentUiState = { uiState.value },
            currentSearchIndex = { currentSearchResultIndex },
            currentDisplayedPostsLayout = { displayedPostsLayout },
            currentNewPostIds = { newPostTracker.newPostIds },
            currentSearchQuery = { searchQueryState.value },
            setCurrentSearchIndex = { currentSearchResultIndex = it },
            currentSearchMatches = { searchMatches },
            onSearchMatchScrollRequested = { match -> requestPostScroll(match.post) },
            onHistoryEntrySelected = onHistoryEntrySelected,
            onHistoryEntryDismissed = onHistoryEntryDismissed,
            onHistoryCleared = onHistoryCleared,
            onBack = onBack,
            lastUsedDeleteKey = lastUsedDeleteKey,
            currentSaidaneLabel = { post ->
                saidaneOverrides[post.id] ?: post.saidaneLabel
            },
            isSelfPost = isSelfPost,
            onSaidaneLabelUpdated = { post, updatedLabel ->
                val _ = saidaneOverrideBaseLabels.getOrPut(post.id) { post.saidaneLabel }
                saidaneOverrides[post.id] = updatedLabel
            },
            repository = activeRepository,
            effectiveBoardUrl = effectiveBoardUrl,
            threadId = threadId,
            onStartRefresh = startManualRefresh,
            onHandleThreadSaveRequest = handleThreadSaveRequest,
            onShowMessage = showMessage,
            onOpenExternalApp = {
                externalUrlLauncher(buildThreadExternalAppUrl(effectiveBoardUrl, threadId))
            },
            onTogglePrivacy = {
                val enabled = !isPrivacyFilterEnabled
                coroutineScope.launch {
                    if (stateStore?.setPrivacyFilterEnabled(enabled) == false) showMessage(com.valoser.futacha.shared.state.SETTING_NOT_SAVED_NOTICE)
                }
            },
            setSearchQuery = { searchQueryState.value = it },
            setSearchActive = { isSearchActive = it },
            singleMediaSaveBindings = singleMediaSaveBindings,
            currentSuccessState = currentSuccessState,
            threadFilterBinding = threadFilterBinding,
            firstVisibleSegmentIndex = firstVisibleSegmentIndex,
            pauseReadAloud = pauseReadAloud,
            stopReadAloud = stopReadAloud,
            threadNgMutationCallbacks = threadNgMutationCallbacks,
            currentManualSaveJob = { manualSaveJob },
            setSaveProgress = { saveProgress = it },
            preferencesCallbacks = preferencesCallbacks,
            cookieRepository = cookieRepository
        )
    )
    val interactionUiHandles = resolveThreadScreenInteractionUiHandles(interactionUiBindings)
    val mediaBindings = interactionUiHandles.mediaBindings
    LaunchedEffect(mediaPreviewEntries.size) {
        mediaBindings.normalizePreviewState()
    }
    val actionBindings = interactionUiHandles.actionBindings
    val handleHistoryRefresh = interactionUiHandles.handleHistoryRefresh
    val startReadAloud = interactionUiHandles.startReadAloud
    val seekReadAloudToIndex = interactionUiHandles.seekReadAloudToIndex
    LaunchedEffect(readAloudContinuePostId, readAloudSegments, derivedRuntimeState.readAloudSegmentsReady) {
        val postId = readAloudContinuePostId ?: return@LaunchedEffect
        val index = resolveReadAloudContinueIndex(
            postId, readAloudSegments, derivedRuntimeState.readAloudSegmentsReady, readAloudStatus
        ) ?: return@LaunchedEffect
        readAloudContinuePostId = null
        if (index >= 0) seekReadAloudToIndex(index, false)
    }
    // 9-4: the media session's buttons (notification, lock screen, Bluetooth, the watch's media controls) reach
    // this screen while it reads or is paused, like the watch's own commands above.
    com.valoser.futacha.shared.ui.ReadAloudMediaControlEffect(
        key = Triple(board.id, effectiveBoardUrl, threadId),
        state = {
            val playing = when (readAloudStatus) {
                is ReadAloudStatus.Speaking -> true
                is ReadAloudStatus.Paused -> false
                ReadAloudStatus.Idle -> null
            }
            playing?.let {
                com.valoser.futacha.shared.audio.ReadAloudMediaControl.State(
                    title = threadTitle?.takeIf { title -> title.isNotBlank() } ?: "No.$threadId",
                    boardName = board.name,
                    isPlaying = it,
                    index = currentReadAloudIndex,
                    total = readAloudSegments.size,
                    threadUrl = com.valoser.futacha.shared.audio.readAloudThreadUrl(effectiveBoardUrl, threadId),
                    // 12-8: the post being read, for the continue-reading shortcut (ふたちゃ mode only).
                    postId = when (val status = readAloudStatus) {
                        is ReadAloudStatus.Speaking -> status.segment.postId
                        is ReadAloudStatus.Paused -> status.segment.postId
                        ReadAloudStatus.Idle -> null
                    } ?: readAloudSegments.getOrNull(currentReadAloudIndex)?.postId
                )
            }
        },
        onPlay = { if (readAloudStatus !is ReadAloudStatus.Speaking) startReadAloud() },
        onPause = { if (readAloudStatus is ReadAloudStatus.Speaking) currentRemotePause() },
        onStop = { currentRemoteStop() },
        onNext = { seekReadAloudToIndex((currentReadAloudIndex + 1).coerceAtMost(readAloudSegments.lastIndex), true) },
        onPrevious = { seekReadAloudToIndex((currentReadAloudIndex - 1).coerceAtLeast(0), true) }
    )
    val handleMenuEntry = interactionUiHandles.handleMenuEntry
    val searchNavigationCallbacks = interactionUiHandles.searchNavigationCallbacks
    val postActionHandlers = interactionUiHandles.postActionHandlers
    val handleSaidaneAction = postActionHandlers.onSaidane
    val handleDelRequest = postActionHandlers.onDelRequest
    val openDeleteDialog = postActionHandlers.onOpenDeleteDialog
    val openQuoteSelection = postActionHandlers.onOpenQuoteSelection
    val handleNgRegistration = postActionHandlers.onNgRegister
    val performRefresh = interactionUiHandles.performRefresh
    val aiCommandLoadPhase = when (currentState) {
        ThreadUiState.Loading -> ThreadAiCommandLoadPhase.Loading
        is ThreadUiState.Error -> ThreadAiCommandLoadPhase.Failed
        is ThreadUiState.Success -> ThreadAiCommandLoadPhase.Loaded
    }
    val aiCommandAppLock = com.valoser.futacha.shared.ui.LocalFutachaAppLockHolder.current
    FutachaThreadAiCommandEffect(
        aiCommandAppLock = aiCommandAppLock,
        aiCommandLoadPhase = aiCommandLoadPhase,
        args = args,
        board = board,
        cookieRepository = cookieRepository,
        currentReadAloudIndexRef = StateRef({ currentReadAloudIndex }, { currentReadAloudIndex = it }),
        currentSearchResultIndexRef = StateRef({ currentSearchResultIndex }, { currentSearchResultIndex = it }),
        derivedRuntimeState = derivedRuntimeState,
        drawerState = drawerState,
        handleMenuEntry = handleMenuEntry,
        isSearchActiveRef = StateRef({ isSearchActive }, { isSearchActive = it }),
        lastUsedDeleteKey = lastUsedDeleteKey,
        modalOverlayStateRef = StateRef({ modalOverlayState }, { modalOverlayState = it }),
        pauseReadAloud = pauseReadAloud,
        performRefresh = performRefresh,
        readAloudSegments = readAloudSegments,
        replyDialogBinding = replyDialogBinding,
        searchNavigationCallbacks = searchNavigationCallbacks,
        searchQueryState = searchQueryState,
        seekReadAloudToIndex = seekReadAloudToIndex,
        sheetOverlayStateRef = StateRef({ sheetOverlayState }, { sheetOverlayState = it }),
        showMessage = showMessage,
        startReadAloud = startReadAloud,
        stopReadAloud = stopReadAloud,
        threadId = threadId,
        currentState = currentState,
    )
    val uiBindings = interactionUiHandles.uiBindings
    val scrollToPost = remember(currentSuccessState, lazyListState, coroutineScope, preferencesState) {
        buildThreadPostIndexAction(
            currentPosts = currentSuccessState?.page?.posts.orEmpty(),
            onScrollToPostIndex = { index ->
                // Filters, tree order and the AI summary row change what the list
                // shows; jump by the displayed layout when it is known (C9).
                val allPosts = currentSuccessState?.page?.posts.orEmpty()
                val targetItem = resolveThreadLazyListIndexForDisplayedPost(
                    postId = allPosts.getOrNull(index)?.id,
                    allPosts = allPosts,
                    layout = displayedPostsLayout
                ) ?: resolveThreadLazyListIndexForPost(
                    postIndex = index,
                    page = currentSuccessState?.page,
                    embeddedHtml = currentSuccessState?.embeddedHtml.orEmpty(),
                    hasSummary = isThreadSummaryFeatureEnabled(preferencesState)
                )
                coroutineScope.launch {
                    lazyListState.animateScrollToItem(targetItem)
                }
            }
        )
    }
    val openAttachmentActionsForPost = remember(currentSuccessState?.page?.posts, postOverlayState) {
        { post: Post ->
            val target = buildThreadAttachmentActionTarget(post, canJumpToPost = true)
            if (target != null) {
                postOverlayState = openThreadAttachmentActionOverlay(
                    currentState = postOverlayState,
                    target = target
                )
            }
        }
    }
    val onMediaLongPress = remember(postOverlayState) {
        { post: Post, url: String, mediaType: MediaType ->
            val target = buildThreadAttachmentActionTarget(
                post = post,
                preferredUrl = url,
                preferredMediaType = mediaType,
                canJumpToPost = false
            )
            if (target != null) {
                postOverlayState = openThreadAttachmentActionOverlay(
                    currentState = postOverlayState,
                    target = target
                )
            }
        }
    }
    val galleryCallbacks = remember(
        preferencesState.threadGalleryTapAction,
        currentSuccessState?.page?.posts,
        modalOverlayState,
        postOverlayState,
        mediaBindings
    ) {
        val openMediaFromGallery: (Post) -> Unit = { post ->
            buildMediaPreviewEntry(post)?.let { entry ->
                modalOverlayState = dismissThreadGalleryOverlay(modalOverlayState)
                restoreGalleryAfterMediaPreview = true
                mediaBindings.onMediaClick(entry.url, entry.mediaType)
            }
        }
        val primaryAction = when (preferencesState.threadGalleryTapAction) {
            ThreadGalleryTapAction.OpenMedia -> openMediaFromGallery
            ThreadGalleryTapAction.JumpToPost -> scrollToPost
        }
        buildThreadScreenGalleryCallbacks(
            onDismiss = {
                restoreGalleryAfterMediaPreview = false
                restoreGalleryAfterAttachmentAction = false
                modalOverlayState = dismissThreadGalleryOverlay(modalOverlayState)
            },
            onImageClick = primaryAction,
            onImageLongPress = { post ->
                modalOverlayState = dismissThreadGalleryOverlay(modalOverlayState)
                restoreGalleryAfterAttachmentAction = true
                openAttachmentActionsForPost(post)
            },
            onPostClick = { post ->
                restoreGalleryAfterMediaPreview = false
                restoreGalleryAfterAttachmentAction = false
                scrollToPost(post)
            }
        )
    }

    val appColorScheme = MaterialTheme.colorScheme
    val futabaThreadColorScheme = rememberFutabaThreadColorScheme(
        palette = preferencesState.themePalette,
        base = appColorScheme
    )
    val futabaThreadColors = rememberFutabaThreadColors(
        palette = preferencesState.themePalette,
        base = appColorScheme
    )
    val historyDrawerCallbacks = interactionUiHandles.historyDrawerCallbacks
    val readAloudIndicatorSegment = { (readAloudStatus as? ReadAloudStatus.Speaking)?.segment }
    val overlayActionCallbacks = buildThreadScreenOverlayActionCallbacks(
        ThreadScreenOverlayActionInputs(
            currentPostOverlayState = { postOverlayState },
            setPostOverlayState = { postOverlayState = it },
            isSelfPost = isSelfPost,
            effectiveBoardUrl = effectiveBoardUrl,
            threadId = threadId,
            updateLastUsedDeleteKey = updateLastUsedDeleteKey,
            showMessage = showMessage,
            refreshThread = refreshThread,
            actionBindings = actionBindings,
            threadDeleteByUserActionCallbacks = threadDeleteByUserActionCallbacks,
        )
    )
    val hostBindingsBundle = buildThreadScreenHostBindingsBundle(
        ThreadScreenHostRuntimeInputs(
            modifier = modifier,
            coroutineScope = coroutineScope,
            drawerState = drawerState,
            snackbarHostState = snackbarHostState,
            effectiveBoardUrl = effectiveBoardUrl,
            threadId = threadId,
            history = history,
            historyDrawerCallbacks = historyDrawerCallbacks,
            galleryCallbacks = galleryCallbacks,
            isHistoryRefreshing = isHistoryRefreshing,
            boardName = board.name,
            resolvedThreadTitle = resolvedThreadTitle,
            resolvedReplyCount = resolvedReplyCount,
            statusLabel = statusLabel,
            isSearchActive = isSearchActive,
            searchQueryState = searchQueryState,
            currentSearchResultIndex = currentSearchResultIndex,
            totalSearchMatches = searchMatches.size,
            uiState = uiState.value,
            refreshThread = refreshThread,
            threadFilterBinding = threadFilterBinding,
            threadDisplayMode = preferencesState.threadDisplayMode,
            persistedSelfPostIdentifiers = persistedSelfPostIdentifiers,
            ngHeaders = ngHeaders,
            ngWords = ngWords,
            ngFilteringEnabled = ngFilteringEnabled,
            threadFilterCache = threadFilterCache,
            postTextCache = postTextCache,
            lazyListState = lazyListState,
            searchScrollRequest = postScrollRequest,
            onDisplayedPostsChanged = { layout -> displayedPostsLayout = layout },
            hiding = threadHiding,
            newPostIds = newPostTracker.newPostIds,
            saidaneOverrides = saidaneOverrides,
            selfPostIdentifierSet = selfPostIdentifierSet,
            postHighlightRanges = postHighlightRanges,
            postOverlayState = postOverlayState,
            setPostOverlayState = { postOverlayState = it },
            onSaidaneClick = handleSaidaneAction,
            onMediaClick = mediaBindings.onMediaClick,
            onMediaLongPress = onMediaLongPress,
            onUrlClick = handleUrlClick,
            onRefresh = performRefresh,
            isRefreshing = isRefreshing,
            sheetOverlayState = sheetOverlayState,
            modalOverlayState = modalOverlayState,
            replyDialogState = replyDialogBinding.currentState,
            mediaPreviewState = mediaPreviewState,
            mediaPreviewEntries = mediaPreviewEntries,
            galleryPosts = currentSuccessState?.page?.posts?.let { posts ->
                if (ngHiddenPostIds.isEmpty()) posts else mediaPosts
            },
            isSingleMediaSaveInProgress = isSingleMediaSaveInProgress,
            readAloudSegments = readAloudSegments,
            currentReadAloudIndex = { currentReadAloudIndex },
            firstVisibleSegmentIndex = firstVisibleSegmentIndex,
            readAloudStatus = { readAloudStatus },
            isPrivacyFilterEnabled = isPrivacyFilterEnabled,
            saveProgress = { saveProgress },
            preferencesState = preferencesState,
            uiBindings = uiBindings,
            filterUiState = threadFilterBinding.currentState,
            fileSystem = fileSystem,
            autoSavedThreadRepository = autoSaveRepository,
            cookieRepository = cookieRepository,
            appColorScheme = appColorScheme,
            overlayActionCallbacks = overlayActionCallbacks,
            onDismissAttachmentActionSheet = {
                postOverlayState = dismissThreadAttachmentActionOverlay(postOverlayState)
                if (restoreGalleryAfterAttachmentAction) {
                    restoreGalleryAfterAttachmentAction = false
                    modalOverlayState = openThreadGalleryOverlay(modalOverlayState)
                }
            },
            onPreviewAttachment = { target ->
                postOverlayState = dismissThreadAttachmentActionOverlay(postOverlayState)
                if (restoreGalleryAfterAttachmentAction) {
                    restoreGalleryAfterAttachmentAction = false
                    restoreGalleryAfterMediaPreview = true
                }
                val previewEntry = buildMediaPreviewEntry(target.post)
                if (previewEntry != null) {
                    mediaBindings.onMediaClick(previewEntry.url, previewEntry.mediaType)
                } else {
                    mediaBindings.onMediaClick(target.url, target.mediaType)
                }
            },
            onJumpToAttachmentPost = { target ->
                postOverlayState = dismissThreadAttachmentActionOverlay(postOverlayState)
                restoreGalleryAfterAttachmentAction = false
                restoreGalleryAfterMediaPreview = false
                scrollToPost(target.post)
            },
            onSaveAttachment = { target ->
                postOverlayState = dismissThreadAttachmentActionOverlay(postOverlayState)
                buildMediaPreviewEntry(
                    post = target.post,
                    preferredUrl = target.url,
                    preferredMediaType = target.mediaType
                )?.let(singleMediaSaveBindings.savePreviewMedia)
                if (restoreGalleryAfterAttachmentAction) {
                    restoreGalleryAfterAttachmentAction = false
                    modalOverlayState = openThreadGalleryOverlay(modalOverlayState)
                }
            },
            onOpenAttachmentExternally = { target ->
                postOverlayState = dismissThreadAttachmentActionOverlay(postOverlayState)
                restoreGalleryAfterAttachmentAction = false
                restoreGalleryAfterMediaPreview = false
                handleUrlClick(target.url)
            },
            onQuoteFromActionSheet = openQuoteSelection,
            onNgRegisterFromActionSheet = handleNgRegistration,
            onSaidaneFromActionSheet = handleSaidaneAction,
            onDelRequestFromActionSheet = handleDelRequest,
            onDeleteFromActionSheet = openDeleteDialog,
            onDismissCookieRecoveryGuide = {
                modalOverlayState = dismissThreadCookieRecoveryGuideOverlay(modalOverlayState)
            },
            onOpenCookieManagerFromRecoveryGuide = {
                modalOverlayState = openThreadCookieManagementOverlay(modalOverlayState)
            },
            actionInProgress = actionInProgress,
            readAloudIndicatorSegment = readAloudIndicatorSegment,
            isDrawerOpen = { isDrawerOpen },
            onReplySubmit = {
                // A picture on its way back is not left out of a send pressed meanwhile.
                if (replyImageComingBack) coroutineScope.launch { notices(com.valoser.futacha.shared.ui.picker.POST_FORM_STILL_WORKING) }
                else handleThreadScreenReplySubmit(
                    ThreadScreenReplySubmitDependencies(
                        replyDialogBinding = replyDialogBinding,
                        effectiveBoardUrl = effectiveBoardUrl,
                        threadId = threadId,
                        boardId = board.id,
                        coroutineScope = coroutineScope,
                        lastingWork = args.longRunningScope ?: compositionLastingWork,
                        stateStore = stateStore,
                        updateLastUsedDeleteKey = updateLastUsedDeleteKey,
                        actionBindings = actionBindings,
                        threadReplyActionCallbacks = threadReplyActionCallbacks,
                        refreshThread = refreshThread,
                        snackbarHostState = snackbarHostState,
                        onOpenCookieManager = cookieRepository?.let {
                            {
                                modalOverlayState = openThreadCookieRecoveryGuideOverlay(modalOverlayState)
                            }
                        },
                        showMessage = showMessage,
                        onSendingChanged = { replyAttempt = it },
                        sendRecord = replySendRecord,
                    )
                )
            }
        )
    )

    FutachaThreadFeatureHost(
        board = board, threadId = threadId, threadTitle = resolvedThreadTitle, currentState = currentState, isCachedPage = isShowingOfflineCopy,
        loadGeneration = threadLoadGeneration,
        listState = lazyListState, repository = activeRepository,
        onRestore = {
            uiState.value = it.copy(isRestoredSnapshot = true)
        }, onRefresh = refreshThread,
        onOpenThread = onHistoryEntrySelected, onShowPost = { post ->
            postOverlayState = dismissThreadPostActionOverlay(postOverlayState)
            threadFilterBinding.setState(clearThreadFilterUiState(threadFilterBinding.currentState()))
            requestPostScroll(post)
        }, onClose = onBack,
        onOpenDrawer = { coroutineScope.launch { drawerState.open() } },
        onReply = { hostBindingsBundle.scaffoldBindings.actionBarCallbacks.onAction(com.valoser.futacha.shared.model.ThreadMenuEntryId.Reply) },
        effectiveBoardUrl = effectiveBoardUrl,
        isActionInProgress = { actionInProgress },
        setActionInProgress = { actionInProgress = it },
        replyDraft = replyDialogBinding,
        replySending = { replyAttempt },
        replySendRecord = replySendRecord,
    ) {
    CompositionLocalProvider(LocalFutabaThreadColors provides futabaThreadColors, LocalJumpHighlightedPostId provides jumpHighlightedPostId) {
        MaterialTheme(
            colorScheme = futabaThreadColorScheme,
            typography = MaterialTheme.typography,
            shapes = MaterialTheme.shapes
        ) {
            ThreadScreenScaffoldHost(
                bindings = hostBindingsBundle.scaffoldBindings
            ) {
                ThreadScreenContentHost(
                    bindings = hostBindingsBundle.contentBindings,
                    modifier = Modifier.matchParentSize()
                )
            }
            ThreadScreenOverlayHost(
                bindings = hostBindingsBundle.overlayBindings,
                httpClient = httpClient,
                onMessage = { saveResultMessage = it },
                onShowPreviewPost = { entry ->
                    currentSuccessState?.page?.posts?.firstOrNull { it.id == entry.postId }?.let { post ->
                        restoreGalleryAfterMediaPreview = false
                        setMediaPreviewState(dismissThreadMediaPreview(mediaPreviewState))
                        threadFilterBinding.setState(clearThreadFilterUiState(threadFilterBinding.currentState()))
                        requestPostScroll(post)
                    }
                }
            )
            saveResultMessage?.let { result ->
                val savedFile = saveResultMessageState.action as? com.valoser.futacha.shared.ui.toshiaki.ToshiakiSaveResultAction.Share
                SaveResultDialog(
                    message = result,
                    show = saveResultMessageState.shows,
                    transientSuccess = savedFile != null,
                    onDismiss = { saveResultMessage = null },
                    onShare = savedFile?.let { (saved, savedLocation) ->
                        val location = savedLocation ?: SaveLocation.Path(com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY)
                        val share: () -> Unit = {
                            coroutineScope.launch {
                                try {
                                    val path = fileSystem?.resolveSavedFile(location, saved.relativePath)?.getOrThrow()
                                        ?: error("保存したファイルを開けません")
                                    shareSavedFile("", if (saved.mediaType == com.valoser.futacha.shared.service.SavedMediaType.VIDEO) "video/*" else "image/*", path)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (failure: Throwable) {
                                    saveResultMessage = "共有できませんでした: ${failure.message}"
                                }
                            }
                        }
                        share
                    }
                )
            }
            saveLocationGuideTarget?.let { target ->
                ThreadSaveLocationGuideDialog(
                    target = target,
                    onDismiss = { saveLocationGuideTarget = null },
                    onConfirm = {
                        saveLocationGuideTarget = null
                        when (target) {
                            ThreadSaveLocationGuideTarget.DirectoryPicker ->
                                preferencesCallbacks.onOpenSaveDirectoryPicker?.invoke()
                            ThreadSaveLocationGuideTarget.SaveSettings ->
                                modalOverlayState = openThreadGlobalSettingsOverlay(modalOverlayState)
                        }
                    }
                )
            }
        }
    }
}

}

internal enum class ThreadSaveLocationGuideTarget {
    DirectoryPicker,
    SaveSettings
}
