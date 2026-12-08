package com.valoser.futacha

import com.valoser.futacha.shared.watch.WATCH_PHONE_STATUS_PATH
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.google.android.gms.tasks.Task
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.FutachaAiCommandBridge
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.toThreadPage
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.service.CatalogWatchAlertMatch
import com.valoser.futacha.shared.service.HistoryRefresher
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.watch.WATCH_ALERT_KEY
import com.valoser.futacha.shared.watch.WATCH_ALERT_PATH
import com.valoser.futacha.shared.watch.WATCH_READ_ALOUD_STATUS_KEY
import com.valoser.futacha.shared.watch.WATCH_READ_ALOUD_STATUS_PATH
import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_ACK_KEY
import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_KEY
import com.valoser.futacha.shared.watch.WATCH_PROTOCOL_VERSION
import com.valoser.futacha.shared.watch.WATCH_PROTOCOL_VERSION_KEY
import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_PATH
import com.valoser.futacha.shared.watch.WATCH_UPDATED_AT_KEY
import com.valoser.futacha.shared.watch.WATCH_WATCH_CAPABILITY
import com.valoser.futacha.shared.watch.WatchAlert
import com.valoser.futacha.shared.watch.WatchAlertMatch
import com.valoser.futacha.shared.watch.WatchCommand
import com.valoser.futacha.shared.watch.WatchCommandType
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchReadAloudStatusStore
import com.valoser.futacha.shared.watch.WatchReadAloudStatusUpdate
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.withoutFieldsTheWatchDoesNotShow
import com.valoser.futacha.shared.watch.WatchSnapshotBuilder
import com.valoser.futacha.shared.watch.WatchThreadKey
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.shared.watch.ThreadReadAloudRemoteControl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlin.coroutines.resume
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.TimeUnit

class WatchSyncManager(
    private val context: Context,
    private val stateStore: AppStateStore,
    private val historyRefresher: HistoryRefresher,
    private val autoSavedThreadRepository: SavedThreadRepository,
    private val fileSystem: FileSystem,
    private val scope: CoroutineScope,
    private val isModernProfileActive: () -> Boolean = { true },
    private val currentModernProfileGeneration: () -> Long? = {
        if (isModernProfileActive()) 0L else null
    },
    private val runIfModernProfileGenerationCurrent: suspend (
        generation: Long,
        commit: suspend () -> Unit
    ) -> Boolean = { _, commit ->
        if (isModernProfileActive()) {
            commit()
            true
        } else {
            false
        }
    },
    /** Number of started MainActivity instances; null keeps the old "queue immediately" behavior. */
    private val startedMainActivities: kotlinx.coroutines.flow.StateFlow<Int>? = null
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val snapshotBuilder = WatchSnapshotBuilder()
    private val previousReplyCountsMutex = Mutex()
    private val previousReplyCounts = mutableMapOf<WatchThreadKey, Int>()
    private val snapshotAckOrder = WatchSnapshotAckOrder()
    private val snapshotRequestMutex = Mutex()
    private val pendingSnapshotAckMutex = Mutex()
    private val pendingSnapshotAcks = LinkedHashMap<String, PendingSnapshotAck>()
    private val handledCommandIdsMutex = Mutex()
    private val handledCommandIds = LinkedHashSet<String>()
    private val watchRefreshRequestMutex = Mutex()
    private val previewMetadataSuppressedUntilElapsedMillis = AtomicLong(0L)
    private val lastReadAloudStatusSentElapsedMillis = AtomicLong(0L)
    private val lastReadAloudStatusSent = AtomicReference<WatchReadAloudStatus?>(null)
    private val hasLoggedUnavailableWearDataLayer = AtomicBoolean(false)
    private var isSnapshotRequestInFlight = false
    private var shouldSendSnapshotAfterCurrentRequest = false
    private var pendingSnapshotRequestIncludesPreview = false
    private var isWatchRefreshInFlight = false
    private var lastWatchRefreshStartedElapsedMillis = 0L
    private val isStartCheckInFlight = AtomicBoolean(false)
    private val isStarted = AtomicBoolean(false)
    private var startCheckJob: Job? = null
    // Guards snapshotCollectorJob/readAloudCollectorJob and isStarted so a
    // cancelled collector's late finally cannot reset a newer start().
    private val collectorLock = Any()
    private var snapshotCollectorJob: Job? = null
    private var readAloudCollectorJob: Job? = null
    private val watchRefreshJobLock = Any()
    private var watchRefreshJob: Job? = null
    // One ordered consumer for command payloads: a coroutine per payload let a
    // stop overtake the start sent before it (D5/C-14).
    private class WatchCommandPayload(val bytes: ByteArray, val sourceNodeId: String?)
    private val commandPayloads = Channel<WatchCommandPayload>(capacity = WATCH_COMMAND_PAYLOAD_QUEUE_CAPACITY)
    private val isCommandConsumerStarted = AtomicBoolean(false)
    private val lastQueuedPlaybackCommandElapsedMillis = AtomicLong(Long.MIN_VALUE)
    private val uiCommandQueue = WatchUiCommandQueue(
        scope = scope,
        startedActivities = startedMainActivities,
        enqueue = { command, maxAgeMillis -> FutachaAiCommandBridge.enqueue(command, maxAgeMillis = maxAgeMillis) },
        nowElapsedMillis = SystemClock::elapsedRealtime,
        onExpired = { senders -> scope.launch { sendDroppedCommandNotice(senders) } }
    )

    /** Tells the watches whose commands were dropped while no phone screen was open. */
    private suspend fun sendDroppedCommandNotice(senders: Set<String?>) {
        if (!canUseWearDataLayer()) return
        val appContext = context.applicationContext
        val payload = buildWatchPhoneStatusPayload(
            phoneNowMillis = System.currentTimeMillis(),
            watchSentAtMillis = 0L,
            isSupported = true,
            droppedCommand = true
        )
        watchDroppedCommandTargetIds(senders) { v2WatchNodes().map(Node::getId) }.forEach { nodeId ->
            Wearable.getMessageClient(appContext)
                .sendMessage(nodeId, WATCH_PHONE_STATUS_PATH, payload)
                .awaitOrNull(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS)
        }
    }

    /**
     * [watchKnownReachable]: the caller already knows a watch with the v2 app is reachable (the capability event that
     * says so), and no lookup is made. Since the sync stops when the last watch goes (audit 20) this start is the only
     * thing that brings it back: with its own lookup, one timeout left the collectors stopped until the next
     * capability change or until the watch app was opened (Phase 11 audit B4).
     */
    fun start(watchKnownReachable: Boolean = false) {
        if (!isModernProfileActive()) return
        if (!canUseWearDataLayer()) return
        if (isStarted.get()) return
        if (watchKnownReachable) {
            startCollectors()
            return
        }
        if (!isStartCheckInFlight.compareAndSet(false, true)) return
        val nextStartCheckJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                // Only a watch with the v2 app (Phase 9, 9-1) is served.
                val reachable = watchReachableForStart {
                    Wearable.getCapabilityClient(context.applicationContext)
                        .getCapability(WATCH_WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
                        .awaitOrNull(WATCH_DATA_LAYER_CONNECTION_CHECK_TIMEOUT_MILLIS)
                        ?.nodes
                        ?.isNotEmpty()
                }
                if (reachable) {
                    startCollectors()
                }
            } finally {
                isStartCheckInFlight.set(false)
                if (startCheckJob == coroutineContext[Job]) {
                    startCheckJob = null
                }
            }
        }
        startCheckJob = nextStartCheckJob
        nextStartCheckJob.start()
    }

    @OptIn(FlowPreview::class)
    private fun startCollectors() {
        if (!isModernProfileActive()) return
        synchronized(collectorLock) {
            if (!isStarted.compareAndSet(false, true)) return
            snapshotCollectorJob = launchSnapshotCollector()
            readAloudCollectorJob = launchReadAloudCollector()
        }
    }

    @OptIn(FlowPreview::class)
    private fun launchSnapshotCollector(): Job =
        scope.launch {
            try {
                combine(
                    stateStore.observedBoards,
                    stateStore.observedHistory
                        .map { history ->
                            // The watch is sent the most recent threads only: they are picked once here and shared
                            // by the change check, the previews and the builder (audit 21).
                            val top = history.watchTopHistory()
                            WatchHistorySnapshotInput(
                                history = top,
                                fingerprint = top.watchSnapshotFingerprint()
                            )
                        }
                        .distinctUntilChanged { previous, next ->
                            previous.fingerprint == next.fingerprint
                        }
                        .map { it.history },
                    stateStore.watchWords
                ) { boards, history, watchWords ->
                    WatchSnapshotInputs(
                        boards = boards,
                        history = history,
                        watchWords = watchWords
                    )
                }
                    .debounce(WATCH_SNAPSHOT_DEBOUNCE_MILLIS)
                    .distinctUntilChanged()
                    .retryWhen { cause, attempt ->
                        if (cause is CancellationException) throw cause
                        val delayMillis = watchSnapshotRetryDelayMillis(attempt)
                        Logger.e(
                            TAG,
                            "Watch snapshot stream failed; retrying in ${delayMillis}ms (attempt=${attempt + 1})",
                            cause
                        )
                        delay(delayMillis)
                        true
                    }
                    // A newer input cancels the retries of the previous one: only the latest is sent again (audit 09).
                    .collectLatest { inputs ->
                        try {
                            val snapshot = buildSnapshot(
                                boards = inputs.boards,
                                history = inputs.history,
                                watchWords = inputs.watchWords,
                                readAloudStatus = WatchReadAloudStatusStore.status.value
                            )
                            val sent = retryLatestWatchSend(WATCH_SNAPSHOT_SEND_MAX_ATTEMPTS, ::watchSnapshotRetryDelayMillis) {
                                sendSnapshot(snapshot)
                            }
                            if (!sent) Logger.w(TAG, "Automatic watch snapshot was not written after $WATCH_SNAPSHOT_SEND_MAX_ATTEMPTS attempts")
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Throwable) {
                            Logger.w(TAG, "Failed to send automatic watch snapshot: ${error.message}")
                        }
                    }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                Logger.e(TAG, "Watch snapshot stream stopped unexpectedly", error)
            } finally {
                // stop() followed by start() replaces the collector before
                // this cancelled one unwinds. Only the current collector may
                // mark the manager stopped; otherwise a later start() would
                // launch a duplicate next to the live one.
                val finishedJob = coroutineContext[Job]
                synchronized(collectorLock) {
                    if (snapshotCollectorJob === finishedJob) {
                        snapshotCollectorJob = null
                        readAloudCollectorJob?.cancel()
                        readAloudCollectorJob = null
                        isStarted.set(false)
                    }
                }
            }
        }

    @OptIn(FlowPreview::class)
    private fun launchReadAloudCollector(): Job =
        scope.launch {
            var hasObservedInitialStatus = false
            WatchReadAloudStatusStore.status
                .debounce(WATCH_READ_ALOUD_STATUS_DEBOUNCE_MILLIS)
                .distinctUntilChanged()
                .collect { status ->
                    if (!hasObservedInitialStatus) {
                        hasObservedInitialStatus = true
                        if (status == null) return@collect
                    }
                    val nowElapsedMillis = SystemClock.elapsedRealtime()
                    if (!shouldSendWatchReadAloudStatusUpdate(
                            status = status,
                            lastSentStatus = lastReadAloudStatusSent.get(),
                            lastSentElapsedMillis = lastReadAloudStatusSentElapsedMillis.get(),
                            nowElapsedMillis = nowElapsedMillis,
                            minIntervalMillis = WATCH_READ_ALOUD_STATUS_MIN_INTERVAL_MILLIS
                        )
                    ) {
                        return@collect
                    }
                    if (sendReadAloudStatusUpdate(status)) {
                        lastReadAloudStatusSentElapsedMillis.set(nowElapsedMillis)
                        lastReadAloudStatusSent.set(status)
                    }
                }
        }

    fun stop() {
        startCheckJob?.cancel()
        startCheckJob = null
        synchronized(collectorLock) {
            snapshotCollectorJob?.cancel()
            readAloudCollectorJob?.cancel()
            snapshotCollectorJob = null
            readAloudCollectorJob = null
            isStarted.set(false)
        }
        synchronized(watchRefreshJobLock) {
            watchRefreshJob?.cancel()
            watchRefreshJob = null
        }
    }

    suspend fun stopAndAwait(timeoutMillis: Long = WATCH_STOP_TIMEOUT_MILLIS) {
        val jobs = listOfNotNull(
            startCheckJob,
            synchronized(collectorLock) { snapshotCollectorJob },
            synchronized(collectorLock) { readAloudCollectorJob },
            synchronized(watchRefreshJobLock) { watchRefreshJob }
        ).distinct()
        stop()
        if (jobs.isNotEmpty()) {
            withTimeoutOrNull(timeoutMillis.coerceAtLeast(1L)) {
                jobs.joinAll()
            }
        }
    }

    fun requestSnapshot() {
        if (!isModernProfileActive()) return
        requestSnapshot(includePreviewThreadPages = true)
    }

    /** The send runs in this manager's scope; the job is returned so a background run can wait for it to end. */
    /** Whether the watch got its own alert (Gemini 12-07 r2 R2-M07: the result, not only that a send started). */
    fun sendWatchAlert(matches: List<CatalogWatchAlertMatch>): kotlinx.coroutines.Deferred<Boolean>? {
        if (!isModernProfileActive() || matches.isEmpty() || !canUseWearDataLayer()) return null
        return scope.async {
            try {
                sendWatchAlertInternal(matches)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w(TAG, "Failed to send watch alert: ${error.message}")
                false
            }
        }
    }

    private fun requestSnapshot(includePreviewThreadPages: Boolean) {
        if (!isModernProfileActive() || !canUseWearDataLayer()) return
        scope.launch {
            val shouldStart = snapshotRequestMutex.withLock {
                if (isSnapshotRequestInFlight) {
                    shouldSendSnapshotAfterCurrentRequest = true
                    pendingSnapshotRequestIncludesPreview =
                        pendingSnapshotRequestIncludesPreview || includePreviewThreadPages
                    false
                } else {
                    isSnapshotRequestInFlight = true
                    pendingSnapshotRequestIncludesPreview = false
                    true
                }
            }
            if (shouldStart) {
                drainSnapshotRequests(includePreviewThreadPages)
            }
        }
    }

    private suspend fun drainSnapshotRequests(initialIncludesPreview: Boolean) {
        var shouldContinue = true
        var includePreviewThreadPages = initialIncludesPreview
        try {
            while (shouldContinue) {
                runCatching {
                    withTimeout(WATCH_SNAPSHOT_REQUEST_TIMEOUT_MILLIS) {
                        sendCurrentSnapshot(includePreviewThreadPages)
                    }
                }.onFailure { error ->
                    if (error is CancellationException && error !is TimeoutCancellationException) {
                        throw error
                    }
                }
                val nextRequestIncludesPreview = snapshotRequestMutex.withLock {
                    val pending = shouldSendSnapshotAfterCurrentRequest
                    val pendingIncludesPreview = pendingSnapshotRequestIncludesPreview
                    shouldSendSnapshotAfterCurrentRequest = false
                    pendingSnapshotRequestIncludesPreview = false
                    if (!pending) {
                        isSnapshotRequestInFlight = false
                    }
                    shouldContinue = pending
                    pendingIncludesPreview
                }
                includePreviewThreadPages = nextRequestIncludesPreview
            }
        } finally {
            // If we exit abnormally (e.g. scope cancellation) the in-flight flag
            // must be cleared, or every future requestSnapshot() becomes a no-op.
            if (shouldContinue) {
                withContext(NonCancellable) {
                    snapshotRequestMutex.withLock {
                        shouldSendSnapshotAfterCurrentRequest = false
                        pendingSnapshotRequestIncludesPreview = false
                        isSnapshotRequestInFlight = false
                    }
                }
            }
        }
    }

    /** [sourceNodeId] is the watch that sent it; a dropped command is reported back to that watch only (audit 11). */
    fun handleCommandPayload(payload: ByteArray, sourceNodeId: String? = null) {
        if (!isModernProfileActive() || payload.isEmpty() || payload.size > WATCH_COMMAND_PAYLOAD_MAX_BYTES) return
        ensureCommandConsumer()
        if (commandPayloads.trySend(WatchCommandPayload(payload, sourceNodeId)).isFailure) {
            Logger.w(TAG, "Dropped watch command because the command queue is full")
        }
    }

    private fun ensureCommandConsumer() {
        if (!isCommandConsumerStarted.compareAndSet(false, true)) return
        scope.launch {
            for (payload in commandPayloads) {
                try {
                    processCommandPayload(payload.bytes, payload.sourceNodeId)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    Logger.w(TAG, "Watch command failed: ${error::class.simpleName.orEmpty()}")
                }
            }
        }
    }

    private suspend fun processCommandPayload(payload: ByteArray, sourceNodeId: String?) {
        val command = runCatching {
            withContext(Dispatchers.Default) {
                json.decodeFromString(WatchCommand.serializer(), payload.decodeToString())
            }
        }.getOrNull() ?: return
        if (isDuplicateCommand(command)) {
            return
        }
        handleCommand(command, sourceNodeId)
    }

    fun handleSnapshotAckPayload(payload: ByteArray) {
        if (!isModernProfileActive() || payload.isEmpty() || payload.size > WATCH_SNAPSHOT_ACK_PAYLOAD_MAX_BYTES) return
        val ackId = payload.decodeToString().takeIf { it.isNotBlank() } ?: return
        scope.launch {
            completeSnapshotAck(ackId)
        }
    }

    private suspend fun handleCommand(command: WatchCommand, sourceNodeId: String?) {
        when (command.type) {
            WatchCommandType.Refresh -> {
                handleRefreshCommand()
            }
            WatchCommandType.OpenThreadOnPhone -> {
                enqueueOpenThreadCommand(command, sourceNodeId)
            }
            WatchCommandType.SelectBoard -> {
                enqueueOpenBoardCommand(command, sourceNodeId)
            }
            WatchCommandType.StartReadAloudOnPhone -> {
                enqueueThreadActionCommand(command, FutachaAiAction.StartThreadReadAloud, sourceNodeId)
            }
            WatchCommandType.PauseReadAloudOnPhone -> {
                handlePlaybackReductionCommand(
                    command,
                    ThreadReadAloudRemoteControl.Command.Pause,
                    FutachaAiAction.PauseThreadReadAloud,
                    sourceNodeId
                )
            }
            WatchCommandType.StopReadAloudOnPhone -> {
                handlePlaybackReductionCommand(
                    command,
                    ThreadReadAloudRemoteControl.Command.Stop,
                    FutachaAiAction.StopThreadReadAloud,
                    sourceNodeId
                )
            }
            WatchCommandType.NextReadAloudOnPhone -> {
                enqueueThreadActionCommand(command, FutachaAiAction.NextThreadReadAloud, sourceNodeId)
            }
            WatchCommandType.PreviousReadAloudOnPhone -> {
                enqueueThreadActionCommand(command, FutachaAiAction.PreviousThreadReadAloud, sourceNodeId)
            }
        }
    }

    private fun handleRefreshCommand() {
        // A second Refresh while one is running must not cancel it: the
        // replacement would observe the still-unwinding in-flight state (or
        // the 2 minute throttle) and only send a snapshot, so the watch would
        // lose the refresh it asked for. Coalesce into the running refresh,
        // which sends a fresh snapshot when it finishes, and answer now with
        // the current snapshot.
        val launched = synchronized(watchRefreshJobLock) {
            when (resolveWatchRefreshCommandAction(isRefreshJobActive = watchRefreshJob?.isActive == true)) {
                WatchRefreshCommandAction.CoalesceIntoRunningRefresh -> null
                WatchRefreshCommandAction.LaunchRefresh -> launchWatchRefresh().also { watchRefreshJob = it }
            }
        }
        if (launched == null) {
            requestSnapshot(includePreviewThreadPages = false)
        }
    }

    private fun launchWatchRefresh(): Job =
        scope.launch {
            val expectedGeneration = currentModernProfileGeneration() ?: return@launch
            var didStartRefresh = false
            try {
                didStartRefresh = beginWatchRefreshIfAllowed()
                if (!didStartRefresh) {
                    return@launch
                }
                runCatching {
                    withTimeout(WATCH_REFRESH_TIMEOUT_MILLIS) {
                        historyRefresher.refresh(
                            autoSaveBudgetMillis = WATCH_REFRESH_AUTO_SAVE_BUDGET_MILLIS,
                            maxThreadsPerRun = WATCH_REFRESH_MAX_THREADS_PER_RUN,
                            maxAutoSavesPerRun = WATCH_REFRESH_MAX_AUTO_SAVES_PER_RUN,
                            historyCommitGate = { commit ->
                                runIfModernProfileGenerationCurrent(expectedGeneration, commit)
                            },
                            autoSaveCommitGate = { commit ->
                                runIfModernProfileGenerationCurrent(expectedGeneration, commit)
                            }
                        )
                    }
                }.onFailure { error ->
                    if (error is CancellationException && error !is TimeoutCancellationException) {
                        throw error
                    }
                }
            } finally {
                if (didStartRefresh) {
                    finishWatchRefresh()
                }
                requestSnapshot(includePreviewThreadPages = false)
                val finishedJob = coroutineContext[Job]
                synchronized(watchRefreshJobLock) {
                    if (watchRefreshJob === finishedJob) {
                        watchRefreshJob = null
                    }
                }
            }
        }

    private suspend fun isDuplicateCommand(command: WatchCommand): Boolean {
        val commandId = command.commandId
            ?.takeIf { it.isNotBlank() && it.encodeToByteArray().size <= WATCH_COMMAND_ID_MAX_BYTES }
            ?: return false
        return handledCommandIdsMutex.withLock {
            if (!handledCommandIds.add(commandId)) {
                true
            } else {
                while (handledCommandIds.size > WATCH_HANDLED_COMMAND_ID_MAX_COUNT) {
                    val oldestCommandId = handledCommandIds.firstOrNull() ?: break
                    handledCommandIds.remove(oldestCommandId)
                }
                false
            }
        }
    }

    private fun enqueueOpenBoardCommand(command: WatchCommand, sourceNodeId: String?) {
        val boardId = command.boardId?.takeIf { it.isNotBlank() }
        val boardUrl = command.boardUrl?.takeIf { it.isNotBlank() }
        if (boardId == null && boardUrl == null) return
        enqueueWhenUiStarted(
            FutachaAiCommand(
                action = FutachaAiAction.OpenBoard,
                parameters = buildMap {
                    boardId?.let { put("boardId", it) }
                    boardUrl?.let { put("boardUrl", it) }
                    command.commandId?.takeIf { it.isNotBlank() }?.let { put("commandId", it) }
                },
                source = "wear-os"
            ),
            sourceNodeId
        )
    }

    /**
     * Pause/stop act now on the thread screen that is still composed (also in
     * the background or behind the app lock) instead of waiting for the UI
     * (C-4/D7). They are queued as well only when a queued start/seek could
     * otherwise run after them, which keeps the watch's order.
     */
    private suspend fun handlePlaybackReductionCommand(
        command: WatchCommand,
        remoteCommand: ThreadReadAloudRemoteControl.Command,
        action: FutachaAiAction,
        sourceNodeId: String?
    ) {
        val boardId = command.boardId?.takeIf { it.isNotBlank() } ?: return
        val threadId = command.threadId?.takeIf { it.isNotBlank() } ?: return
        val handled = withContext(Dispatchers.Main.immediate) {
            ThreadReadAloudRemoteControl.dispatch(remoteCommand, boardId, command.boardUrl, threadId)
        }
        val hasRecentQueuedPlayback = isWithinWatchUiCommandMaxAge(
            queuedElapsedMillis = lastQueuedPlaybackCommandElapsedMillis.get(),
            nowElapsedMillis = SystemClock.elapsedRealtime()
        )
        if (!handled && !hasRecentQueuedPlayback) {
            // No screen of that thread exists, so nothing of it is playing.
            return
        }
        if (hasRecentQueuedPlayback) {
            enqueueThreadActionCommand(command, action, sourceNodeId)
        }
    }

    /**
     * Enqueue synchronously in receive order. The command expires after
     * [WATCH_UI_COMMAND_MAX_AGE_MILLIS]: when no started activity picks it up
     * soon (background start blocked, app locked), it must not open a thread or
     * start reading hours later (C-4). It reaches the app's collector only once
     * an activity has started, because that collector also runs in the
     * background (C4-1).
     */
    private fun enqueueWhenUiStarted(aiCommand: FutachaAiCommand, sourceNodeId: String?) {
        if (!uiCommandQueue.submit(aiCommand, sourceNodeId)) {
            Logger.w(TAG, "Dropped watch command because AI command queue is full: action=${aiCommand.action.id}")
            return
        }
        if (aiCommand.action == FutachaAiAction.StartThreadReadAloud ||
            aiCommand.action == FutachaAiAction.NextThreadReadAloud ||
            aiCommand.action == FutachaAiAction.PreviousThreadReadAloud
        ) {
            lastQueuedPlaybackCommandElapsedMillis.set(SystemClock.elapsedRealtime())
        }
        // Opening the UI is a best-effort navigation aid; Android may block a
        // background activity start, and the queued command then expires.
        val isUiStarted = (startedMainActivities?.value ?: 0) > 0
        if (!isUiStarted && (aiCommand.action == FutachaAiAction.OpenThread ||
                aiCommand.action == FutachaAiAction.OpenBoard ||
                aiCommand.action == FutachaAiAction.StartThreadReadAloud)
        ) {
            openMainActivity()
        }
    }

    private fun enqueueOpenThreadCommand(command: WatchCommand, sourceNodeId: String?) {
        enqueueThreadActionCommand(command, FutachaAiAction.OpenThread, sourceNodeId)
    }

    private fun enqueueThreadActionCommand(
        command: WatchCommand,
        action: FutachaAiAction,
        sourceNodeId: String?
    ) {
        val boardId = command.boardId?.takeIf { it.isNotBlank() } ?: return
        val boardUrl = command.boardUrl?.takeIf { it.isNotBlank() } ?: return
        val threadId = command.threadId?.takeIf { it.isNotBlank() } ?: return
        enqueueWhenUiStarted(
            FutachaAiCommand(
                action = action,
                parameters = mapOf(
                    "boardId" to boardId,
                    "boardUrl" to boardUrl,
                    "threadId" to threadId
                ) + command.commandId
                    ?.takeIf { it.isNotBlank() }
                    ?.let { mapOf("commandId" to it) }
                    .orEmpty(),
                source = "wear-os"
            ),
            sourceNodeId
        )
    }

    private fun openMainActivity(): Boolean {
        val intent = Intent(context, MainActivity::class.java)
            // CLEAR_TOP|SINGLE_TOP: the existing root receives it, never a second MainActivity above a picker (M79).
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return runCatching {
            context.startActivity(intent)
        }.onFailure { error ->
            Logger.w(TAG, "Failed to open MainActivity from watch command: ${error.message}")
        }.isSuccess
    }

    private suspend fun sendCurrentSnapshot(includePreviewThreadPages: Boolean) {
        val boards = stateStore.boards.first()
        val history = stateStore.readHistory().watchTopHistory()
        val watchWords = stateStore.watchWords.first()
        val readAloudStatus = WatchReadAloudStatusStore.status.value
        sendSnapshot(
            buildSnapshot(
                boards = boards,
                history = history,
                watchWords = watchWords,
                readAloudStatus = readAloudStatus,
                includePreviewThreadPages = includePreviewThreadPages
            )
        )
    }

    private suspend fun buildSnapshot(
        boards: List<BoardSummary>,
        history: List<ThreadHistoryEntry>,
        watchWords: List<String>,
        readAloudStatus: WatchReadAloudStatus?,
        includePreviewThreadPages: Boolean = true
    ): WatchSnapshot {
        val previousCountsSnapshot = previousReplyCountsMutex.withLock {
            previousReplyCounts.toMap()
        }
        val shouldLoadPreviewThreadPages = shouldLoadWatchPreviewThreadPages(
            includePreviewThreadPages = includePreviewThreadPages,
            previewSuppressedUntilElapsedMillis = previewMetadataSuppressedUntilElapsedMillis.get(),
            nowElapsedMillis = SystemClock.elapsedRealtime()
        )
        val threadPages = if (shouldLoadPreviewThreadPages) {
            loadPreviewThreadPages(history)
        } else {
            emptyMap()
        }
        return snapshotBuilder.build(
            boards = boards,
            history = history,
            watchWords = watchWords,
            threadPages = threadPages,
            previousReplyCounts = previousCountsSnapshot,
            readAloudStatus = readAloudStatus
        // Numbered when built, as generatedAtMillis is dated (12-7 (a)).
        ).withWatchSendOrder()
    }

    private suspend fun beginWatchRefreshIfAllowed(): Boolean {
        val nowElapsedMillis = SystemClock.elapsedRealtime()
        return watchRefreshRequestMutex.withLock {
            val decision = resolveWatchRefreshRequestDecision(
                isRefreshInFlight = isWatchRefreshInFlight,
                lastRefreshStartedElapsedMillis = lastWatchRefreshStartedElapsedMillis,
                nowElapsedMillis = nowElapsedMillis,
                minIntervalMillis = WATCH_REFRESH_MIN_INTERVAL_MILLIS
            )
            if (decision == WatchRefreshRequestDecision.StartRefresh) {
                isWatchRefreshInFlight = true
                lastWatchRefreshStartedElapsedMillis = nowElapsedMillis
                suppressPreviewMetadataLoads(nowElapsedMillis)
                true
            } else {
                false
            }
        }
    }

    private suspend fun finishWatchRefresh() {
        withContext(NonCancellable) {
            suppressPreviewMetadataLoads(SystemClock.elapsedRealtime())
            watchRefreshRequestMutex.withLock {
                isWatchRefreshInFlight = false
            }
        }
    }

    private fun suppressPreviewMetadataLoads(nowElapsedMillis: Long) {
        val suppressedUntil = nowElapsedMillis + WATCH_PREVIEW_METADATA_SUPPRESSION_MILLIS
        previewMetadataSuppressedUntilElapsedMillis.updateAndGet { current ->
            maxOf(current, suppressedUntil)
        }
    }

    private suspend fun loadPreviewThreadPages(
        history: List<ThreadHistoryEntry>
    ): Map<WatchThreadKey, ThreadPage> = coroutineScope {
        // [history] is the most recent threads, newest first (watchTopHistory).
        history
            .asSequence()
            .filter { it.hasAutoSave }
            .take(WATCH_PREVIEW_THREAD_LIMIT)
            .map { entry ->
                async {
                    val metadata = autoSavedThreadRepository
                        .loadThreadMetadataWithTimeout(entry.threadId, entry.boardId)
                        ?: return@async null
                    val key = WatchThreadKey(
                        boardId = entry.boardId,
                        boardUrl = entry.boardUrl,
                        threadId = entry.threadId
                    )
                    key to metadata.toThreadPage(fileSystem)
                }
            }
            .toList()
            .awaitAll()
            .filterNotNull()
            .toMap()
    }

    /** False only when the Data Layer write failed, which is worth another try; nothing to send is not a failure. */
    private suspend fun sendSnapshot(snapshot: WatchSnapshot): Boolean {
        if (!canUseWearDataLayer()) return true
        // Leave room for DataMap's keys and acknowledgement envelope too.
        // The trimmed snapshot comes with its encoding: no decoding of what was just encoded (audit 22). Fields no
        // watch shows are emptied first, leaving their room to previews and threads (audit 23).
        val (delivered, encoded) = com.valoser.futacha.shared.watch.fitWatchSnapshotWithinPayload(
            snapshot.withoutFieldsTheWatchDoesNotShow(), WATCH_SNAPSHOT_PAYLOAD_MAX_BYTES - 1_024
        ) { json.encodeToString(WatchSnapshot.serializer(), it) } ?: return true
        val ackId = nextSnapshotAckId(delivered)
        registerPendingSnapshotAck(ackId, delivered)
        // State goes over the Data Layer only (Phase 9, 9-1): it keeps the item while the
        // watch is away and delivers it on reconnection. Urgent so it does not wait for a sync.
        val request = PutDataMapRequest.create(WATCH_SNAPSHOT_PATH).apply {
            dataMap.putString(WATCH_SNAPSHOT_KEY, encoded)
            dataMap.putString(WATCH_SNAPSHOT_ACK_KEY, ackId)
            dataMap.putLong("generatedAtMillis", snapshot.generatedAtMillis)
            dataMap.putLong(WATCH_PROTOCOL_VERSION_KEY, WATCH_PROTOCOL_VERSION.toLong())
        }.asPutDataRequest().setUrgent()

        val sentDataItem = (Wearable.getDataClient(context.applicationContext)
            .putDataItem(request)
            .awaitOrNull(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS) != null)
        if (!sentDataItem) {
            removePendingSnapshotAck(ackId)
        }
        return sentDataItem
    }

    private suspend fun sendWatchAlertInternal(matches: List<CatalogWatchAlertMatch>): Boolean {
        if (!canUseWearDataLayer()) return false
        val detected = WatchAlert(
            detectedAtMillis = System.currentTimeMillis(),
            totalMatches = matches.size,
            matches = matches.take(WATCH_ALERT_MAX_MATCHES).map { match ->
                WatchAlertMatch(
                    threadId = match.threadId,
                    boardId = match.boardId,
                    boardName = match.boardName,
                    boardUrl = match.boardUrl,
                    title = match.title,
                    replyCount = match.replyCount
                )
            }
        )
        fun payloadOf(alert: WatchAlert): ByteArray = DataMap().apply {
            putString(WATCH_ALERT_KEY, json.encodeToString(WatchAlert.serializer(), alert))
            putLong(WATCH_UPDATED_AT_KEY, alert.detectedAtMillis)
        }.toByteArray()
        // Over 8 KiB the titles are cut, then matches dropped, instead of sending nothing (audit 08).
        val alert = com.valoser.futacha.shared.watch.fitWatchAlertWithinPayload(detected, WATCH_ALERT_PAYLOAD_MAX_BYTES) {
            payloadOf(it).size
        }
        if (alert == null) {
            Logger.w(TAG, "Skipped watch alert because even one shortened match is too large")
            return false
        }
        val payload = payloadOf(alert)
        val appContext = context.applicationContext
        val nodes = v2WatchNodes()
        if (nodes.isEmpty()) return false

        var sent = false
        nodes.forEach { node ->
            val messageId = Wearable.getMessageClient(appContext)
                .sendMessage(node.id, WATCH_ALERT_PATH, payload)
                .awaitOrNull(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS)
            if (messageId != null) {
                sent = true
            }
        }
        return sent
    }

    private suspend fun sendReadAloudStatusUpdate(status: WatchReadAloudStatus?): Boolean {
        if (!canUseWearDataLayer()) return false
        val update = buildWatchReadAloudStatusUpdate(
            status = status,
            nowMillis = System.currentTimeMillis()
        )
        val encoded = json.encodeToString(WatchReadAloudStatusUpdate.serializer(), update)
        if (encoded.encodeToByteArray().size > WATCH_READ_ALOUD_STATUS_PAYLOAD_MAX_BYTES) {
            return false
        }
        val request = PutDataMapRequest.create(WATCH_READ_ALOUD_STATUS_PATH).apply {
            dataMap.putString(WATCH_READ_ALOUD_STATUS_KEY, encoded)
            dataMap.putLong(WATCH_UPDATED_AT_KEY, update.updatedAtMillis)
        }.asPutDataRequest().setUrgent()

        return Wearable.getDataClient(context.applicationContext)
            .putDataItem(request)
            .awaitOrNull(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS) != null
    }

    /** Reachable watches with the v2 app (Phase 9, 9-1), nearby ones first. */
    private suspend fun v2WatchNodes(): List<Node> {
        val nodes = Wearable.getCapabilityClient(context.applicationContext)
            .getCapability(WATCH_WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
            .awaitOrNull(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS)
            ?.nodes
            .orEmpty()
            .toList()
        return nodes.filter { it.isNearby }.ifEmpty { nodes }
    }

    private fun canUseWearDataLayer(): Boolean {
        val canUseWearableApis = WatchDataLayerAvailability.canUseWearableApis(context)
        if (!canUseWearableApis && hasLoggedUnavailableWearDataLayer.compareAndSet(false, true)) {
            Logger.w(TAG, "Wear OS sync is disabled for this process because the Data Layer API is unavailable.")
        }
        return canUseWearableApis
    }

    private suspend fun registerPendingSnapshotAck(ackId: String, snapshot: WatchSnapshot) {
        pendingSnapshotAckMutex.withLock {
            pendingSnapshotAcks[ackId] = PendingSnapshotAck(snapshotAckOrder.next(), snapshot)
            while (pendingSnapshotAcks.size > WATCH_PENDING_SNAPSHOT_ACK_MAX_COUNT) {
                val oldestAckId = pendingSnapshotAcks.keys.firstOrNull() ?: break
                pendingSnapshotAcks.remove(oldestAckId)
            }
        }
    }

    private suspend fun removePendingSnapshotAck(ackId: String) {
        pendingSnapshotAckMutex.withLock {
            pendingSnapshotAcks.remove(ackId)
        }
    }

    private suspend fun completeSnapshotAck(ackId: String) {
        val (sequence, snapshot) = pendingSnapshotAckMutex.withLock {
            pendingSnapshotAcks.remove(ackId)
        } ?: return

        previousReplyCountsMutex.withLock {
            if (!snapshotAckOrder.acknowledge(sequence)) return@withLock
            val activeKeys = snapshot.threads.mapTo(mutableSetOf()) { it.toPreviousReplyCountKey() }
            previousReplyCounts.keys.retainAll(activeKeys)
            snapshot.threads.forEach { thread ->
                previousReplyCounts[thread.toPreviousReplyCountKey()] = thread.replyCount
            }
        }
    }

    private fun nextSnapshotAckId(snapshot: WatchSnapshot): String {
        return "${snapshot.generatedAtMillis}-${System.nanoTime()}"
    }

    private fun WatchThreadSummary.toPreviousReplyCountKey() =
        WatchThreadKey(
            boardId = boardId,
            boardUrl = boardUrl,
            threadId = threadId
        )

    private suspend fun SavedThreadRepository.loadThreadMetadataWithTimeout(
        threadId: String,
        boardId: String
    ) = withTimeoutOrNull(WATCH_METADATA_LOAD_TIMEOUT_MILLIS) {
        loadThreadMetadata(threadId, boardId).getOrNull()
    }

    private suspend fun <T> Task<T>.awaitOrNull(timeoutMillis: Long): T? {
        return withTimeoutOrNull(timeoutMillis.coerceAtLeast(1L)) {
            suspendCancellableCoroutine { continuation ->
                val continuationRef = AtomicReference<CancellableContinuation<T?>?>(continuation)
                continuation.invokeOnCancellation {
                    continuationRef.set(null)
                }
                addOnCompleteListener { task ->
                    val activeContinuation = continuationRef.getAndSet(null) ?: return@addOnCompleteListener
                    if (!activeContinuation.isActive) return@addOnCompleteListener
                    activeContinuation.resume(
                        if (task.isSuccessful) task.result else null
                    )
                }
            }
        }
    }

    private data class WatchSnapshotInputs(
        val boards: List<BoardSummary>,
        val history: List<ThreadHistoryEntry>,
        val watchWords: List<String>
    )

    private data class WatchHistorySnapshotInput(
        val history: List<ThreadHistoryEntry>,
        val fingerprint: List<WatchHistoryEntryFingerprint>
    )

    private fun watchSnapshotRetryDelayMillis(attempt: Long): Long {
        val shift = attempt.coerceAtMost(WATCH_SNAPSHOT_RETRY_MAX_SHIFT.toLong()).toInt()
        val multiplier = 1L shl shift
        return (WATCH_SNAPSHOT_RETRY_BASE_DELAY_MILLIS * multiplier)
            .coerceAtMost(WATCH_SNAPSHOT_RETRY_MAX_DELAY_MILLIS)
    }

    private companion object {
        private const val TAG = "WatchSyncManager"
        private const val WATCH_PREVIEW_THREAD_LIMIT = 8
        private const val WATCH_COMMAND_PAYLOAD_MAX_BYTES = 4 * 1024
        private const val WATCH_COMMAND_ID_MAX_BYTES = 128
        private const val WATCH_COMMAND_PAYLOAD_QUEUE_CAPACITY = 64
        private const val WATCH_SNAPSHOT_ACK_PAYLOAD_MAX_BYTES = 128
        private const val WATCH_SNAPSHOT_PAYLOAD_MAX_BYTES = 96 * 1024
        private const val WATCH_PENDING_SNAPSHOT_ACK_MAX_COUNT = 8
        private const val WATCH_HANDLED_COMMAND_ID_MAX_COUNT = 128
        private const val WATCH_SNAPSHOT_DEBOUNCE_MILLIS = 1_000L
        private const val WATCH_READ_ALOUD_STATUS_DEBOUNCE_MILLIS = 500L
        private const val WATCH_READ_ALOUD_STATUS_MIN_INTERVAL_MILLIS = 5_000L
        private const val WATCH_READ_ALOUD_STATUS_PAYLOAD_MAX_BYTES = 4 * 1024
        private const val WATCH_ALERT_PAYLOAD_MAX_BYTES = 8 * 1024
        private const val WATCH_ALERT_MAX_MATCHES = 8
        private const val WATCH_SNAPSHOT_RETRY_BASE_DELAY_MILLIS = 1_000L
        private const val WATCH_SNAPSHOT_RETRY_MAX_DELAY_MILLIS = 60_000L
        private const val WATCH_SNAPSHOT_RETRY_MAX_SHIFT = 6
        private const val WATCH_SNAPSHOT_SEND_MAX_ATTEMPTS = 5
        private const val WATCH_SNAPSHOT_REQUEST_TIMEOUT_MILLIS = 10_000L
        private const val WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS = 10_000L
        private const val WATCH_DATA_LAYER_CONNECTION_CHECK_TIMEOUT_MILLIS = 2_000L
        private const val WATCH_STOP_TIMEOUT_MILLIS = 5_000L
        private const val WATCH_METADATA_LOAD_TIMEOUT_MILLIS = 1_000L
        private val WATCH_REFRESH_TIMEOUT_MILLIS = TimeUnit.MINUTES.toMillis(6)
        private val WATCH_REFRESH_AUTO_SAVE_BUDGET_MILLIS = TimeUnit.SECONDS.toMillis(90)
        private val WATCH_REFRESH_MIN_INTERVAL_MILLIS = TimeUnit.MINUTES.toMillis(2)
        private val WATCH_PREVIEW_METADATA_SUPPRESSION_MILLIS = TimeUnit.MINUTES.toMillis(2)
        private const val WATCH_REFRESH_MAX_THREADS_PER_RUN = 60
        private const val WATCH_REFRESH_MAX_AUTO_SAVES_PER_RUN = 2
    }
}

/** How long a watch command waiting for the phone UI stays valid (C-4). */
internal const val WATCH_UI_COMMAND_MAX_AGE_MILLIS = 60_000L

/** Whether a start/seek queued at [queuedElapsedMillis] may still be run by the UI. */
internal fun isWithinWatchUiCommandMaxAge(
    queuedElapsedMillis: Long,
    nowElapsedMillis: Long,
    maxAgeMillis: Long = WATCH_UI_COMMAND_MAX_AGE_MILLIS
): Boolean {
    if (queuedElapsedMillis == Long.MIN_VALUE || queuedElapsedMillis > nowElapsedMillis) return false
    return nowElapsedMillis - queuedElapsedMillis <= maxAgeMillis
}

internal data class WatchHistoryEntryFingerprint(
    val threadId: String,
    val boardId: String,
    val boardUrl: String,
    val title: String,
    val titleImageUrl: String,
    val boardName: String,
    val replyCount: Int,
    val hasAutoSave: Boolean,
    val isAutoRefreshDisabled: Boolean,
    /** A revisit clears the watch's "new replies" for the thread, so it must send a snapshot (audit 01). */
    val lastVisitedEpochMillis: Long
)

/**
 * The threads the watch can be sent, newest first: the snapshot holds at most [WATCH_SNAPSHOT_MAX_THREADS]. The stable
 * sort keeps the builder's own order for these (it sorts them again, now 20 entries instead of the whole history).
 */
internal fun List<ThreadHistoryEntry>.watchTopHistory(): List<ThreadHistoryEntry> =
    sortedByDescending { it.lastVisitedEpochMillis }.take(com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_MAX_THREADS)

internal fun List<ThreadHistoryEntry>.watchSnapshotFingerprint(): List<WatchHistoryEntryFingerprint> {
    return map { entry ->
        WatchHistoryEntryFingerprint(
            threadId = entry.threadId,
            boardId = entry.boardId,
            boardUrl = entry.boardUrl,
            title = entry.title,
            titleImageUrl = entry.titleImageUrl,
            boardName = entry.boardName,
            replyCount = entry.replyCount,
            hasAutoSave = entry.hasAutoSave,
            isAutoRefreshDisabled = entry.isAutoRefreshDisabled,
            lastVisitedEpochMillis = entry.lastVisitedEpochMillis
        )
    }
}

/**
 * Runs [attempt] until it reports done or [maxAttempts] have run, waiting [delayFor] (given the failed attempt's
 * index from 0) between them; true when it was done (audit 09: a failed automatic write was not tried again until
 * the next history change or watch request).
 */
internal suspend fun retryLatestWatchSend(
    maxAttempts: Int,
    delayFor: (Long) -> Long,
    attempt: suspend () -> Boolean
): Boolean {
    var failed = 0L
    while (true) {
        if (attempt()) return true
        if (++failed >= maxAttempts) return false
        kotlinx.coroutines.delay(delayFor(failed - 1))
    }
}

/**
 * Whether a watch with the v2 app is reachable, for starting the sync. [lookup] gives null when it could not tell (the
 * capability lookup timed out or failed): that is asked again a few times instead of being taken for "no watch".
 */
internal suspend fun watchReachableForStart(
    attempts: Int = 3,
    backoffMillis: Long = 1_000L,
    lookup: suspend () -> Boolean?
): Boolean {
    repeat(attempts) { attempt ->
        lookup()?.let { return it }
        if (attempt < attempts - 1) delay(backoffMillis * (attempt + 1))
    }
    return false
}
