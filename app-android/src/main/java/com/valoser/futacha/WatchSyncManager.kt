package com.valoser.futacha

import com.valoser.futacha.shared.util.OnlyCancelFails
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.watch.keepCountsOfAbsentThreads
import com.valoser.futacha.shared.watch.WATCH_PHONE_STATUS_PATH
import android.content.Context
import android.content.Intent
import android.os.SystemClock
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
import com.valoser.futacha.shared.service.toThreadPage
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.state.CatalogWatchAlertMatch
import com.valoser.futacha.shared.service.HistoryRefresher
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.watch.WATCH_ALERT_PATH
import com.valoser.futacha.shared.watch.WATCH_TITLES_HIDDEN_PATH
import com.valoser.futacha.shared.watch.WATCH_LOCK_ORDER_CAPABILITY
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
import com.valoser.futacha.shared.watch.ReceivedWatchCommand
import com.valoser.futacha.shared.watch.WatchCommand
import com.valoser.futacha.shared.watch.WatchCommandReceipt
import com.valoser.futacha.shared.watch.receiveWatchCommand
import com.valoser.futacha.shared.watch.WatchReadAloudOrder
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchReadAloudStatusStore
import com.valoser.futacha.shared.watch.WatchReadAloudStatusUpdate
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.service.TitlesOutsideTheApp
import com.valoser.futacha.shared.watch.asAllowedNow
import com.valoser.futacha.shared.watch.withoutFieldsTheWatchDoesNotShow
import com.valoser.futacha.shared.watch.WatchSnapshotBuilder
import com.valoser.futacha.shared.watch.WatchThreadKey
import com.valoser.futacha.shared.watch.toWatchThreadKey
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.shared.watch.ThreadReadAloudRemoteControl
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.TimeUnit

class WatchSyncManager(
    context: Context,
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
    private val startedMainActivities: kotlinx.coroutines.flow.StateFlow<Int>? = null,
    /** What the watch's list is made of; null sends no list (the watch then offers no deletes). */
    private val watchList: WatchListSources? = null,
    /** Asks whether the listed watch-word matches are still there and records it through the given commit gate. */
    private val checkWatchWordMatches: suspend (commitGate: suspend (suspend () -> Unit) -> Boolean) -> Unit,
) {
    /** The application's context: a given Activity is never kept past it. */
    private val context: Context = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }
    private val snapshotBuilder = WatchSnapshotBuilder()
    private val previousReplyCountsMutex = Mutex()
    private val previousReplyCounts = mutableMapOf<WatchThreadKey, Int>()
    private val snapshotAckOrder = WatchSnapshotAckOrder()
    private val snapshotRequestMutex = Mutex()

    /**
     * Every snapshot goes to the watch through this queue, built when its turn comes: one is sent at a time, in the order
     * asked, each with what was current when it was built. The automatic sends and the watch's requests were sent side by
     * side, so an older snapshot could be written last and stay on the watch. A caller that gives up (a newer input, a
     * timeout) takes its send out, or stops it.
     */
    private val snapshotSends = com.valoser.futacha.shared.util.WorkQueue("watch-snapshots", maxRequests = WATCH_SNAPSHOT_SENDS_MAX)

    /** Builds a snapshot and sends it in its turn; false when it was not written (a failure is logged). */
    internal suspend fun sendInTurn(build: suspend () -> WatchSnapshot): Boolean =
        snapshotSends.run(com.valoser.futacha.shared.util.WorkQueue.CallerCancel.FreeAtOnce) { sendSnapshot(build()) }
            .getOrElse { error ->
                if (error is CancellationException) throw error
                Logger.w(TAG, "A watch snapshot was not sent: ${error.message}")
                false
            }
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
    private val isStarted = AtomicBoolean(false)
    private var startCheckJob: Job? = null
    // Starts against stops: a start a stop came after never starts the collectors (WatchSyncStartGate).
    private val starts = WatchSyncStartGate()
    // Guards snapshotCollectorJob/readAloudCollectorJob and isStarted so a
    // cancelled collector's late finally cannot reset a newer start().
    private val collectorLock = starts.lock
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
        // A reply at most: with the watches unknown, only the senders are answered.
        watchDroppedCommandTargetIds(senders) { v2WatchNodes().knownOrNone().nearbyOrAll(Node::isNearby).map(Node::getId) }.forEach { nodeId ->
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
        val asked = starts.ask()
        if (watchKnownReachable) {
            startCollectors(asked)
            return
        }
        if (!starts.beginCheck(asked)) return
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
                    startCollectors(asked)
                }
            } finally {
                starts.endCheck(asked)
                if (startCheckJob == coroutineContext[Job]) {
                    startCheckJob = null
                }
            }
        }
        startCheckJob = nextStartCheckJob
        nextStartCheckJob.start()
    }

    @OptIn(FlowPreview::class)
    private fun startCollectors(asked: Long) {
        if (!isModernProfileActive()) return
        val _ = starts.startIfAsked(asked) {
            if (isStarted.compareAndSet(false, true)) {
                snapshotCollectorJob = launchSnapshotCollector()
                readAloudCollectorJob = launchReadAloudCollector()
            }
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
                    stateStore.watchWords,
                    watchList?.inputs() ?: kotlinx.coroutines.flow.flowOf(null),
                ) { boards, history, watchWords, list ->
                    WatchSnapshotInputs(
                        boards = boards,
                        history = history,
                        watchWords = watchWords,
                        watchList = list,
                    )
                }
                    // The lock is not held back: the list without its titles goes at once.
                    .debounce { inputs ->
                        com.valoser.futacha.shared.watch.watchSnapshotSettleMillis(
                            listHidden = inputs.watchList?.titlesHidden == true,
                            settledMillis = WATCH_SNAPSHOT_DEBOUNCE_MILLIS,
                        )
                    }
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
                            val sent = retryLatestWatchSend(WATCH_SNAPSHOT_SEND_MAX_ATTEMPTS, ::watchSnapshotRetryDelayMillis) {
                                sendInTurn {
                                    buildSnapshot(
                                        boards = inputs.boards,
                                        history = inputs.history,
                                        watchWords = inputs.watchWords,
                                        readAloud = currentReadAloud(),
                                        watchList = inputs.watchList,
                                    )
                                }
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

    /**
     * Sends each read-aloud status to the watch. A send the Data Layer did not take is tried again
     * ([retryLatestWatchSend], as the snapshots are), each try with the status as it is then, until it is taken or a newer
     * status replaces it (collectLatest). Before, a failed send was only left unrecorded: nothing sent again until the
     * status changed, and a last "stopped" was never repeated.
     */
    @OptIn(FlowPreview::class)
    private fun launchReadAloudCollector(): Job =
        scope.launch {
            var hasObservedInitialStatus = false
            WatchReadAloudStatusStore.status
                .debounce(WATCH_READ_ALOUD_STATUS_DEBOUNCE_MILLIS)
                .distinctUntilChanged()
                .collectLatest { status ->
                    if (!hasObservedInitialStatus) {
                        hasObservedInitialStatus = true
                        if (status == null) return@collectLatest
                    }
                    if (!shouldSendWatchReadAloudStatusUpdate(
                            status = status,
                            lastSentStatus = lastReadAloudStatusSent.get(),
                            lastSentElapsedMillis = lastReadAloudStatusSentElapsedMillis.get(),
                            nowElapsedMillis = SystemClock.elapsedRealtime(),
                            minIntervalMillis = WATCH_READ_ALOUD_STATUS_MIN_INTERVAL_MILLIS
                        )
                    ) {
                        return@collectLatest
                    }
                    val sent = retryLatestWatchSend(WATCH_SNAPSHOT_SEND_MAX_ATTEMPTS, ::watchSnapshotRetryDelayMillis) {
                        // The status as it is now: a try after a pause never sends one older than the store holds.
                        val latest = WatchReadAloudStatusStore.status.value
                        sendReadAloudStatusUpdate(latest).also { taken ->
                            if (taken) {
                                lastReadAloudStatusSentElapsedMillis.set(SystemClock.elapsedRealtime())
                                lastReadAloudStatusSent.set(latest)
                            }
                        }
                    }
                    if (!sent) Logger.w(TAG, "A read-aloud status was not written after $WATCH_SNAPSHOT_SEND_MAX_ATTEMPTS attempts")
                }
        }

    fun stop() {
        startCheckJob?.cancel()
        startCheckJob = null
        starts.stop {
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

    /** Stops the sync and waits up to [timeoutMillis] for its work to end. False when some was still running then. */
    suspend fun stopAndAwait(timeoutMillis: Long = WATCH_STOP_TIMEOUT_MILLIS): Boolean {
        val jobs = listOfNotNull(
            startCheckJob,
            synchronized(collectorLock) { snapshotCollectorJob },
            synchronized(collectorLock) { readAloudCollectorJob },
            synchronized(watchRefreshJobLock) { watchRefreshJob }
        ).distinct()
        stop()
        if (jobs.isEmpty()) return true
        return withTimeoutOrNull(timeoutMillis.coerceAtLeast(1L)) {
            jobs.joinAll()
            true
        } ?: false
    }

    fun requestSnapshot() {
        if (!isModernProfileActive()) return
        requestSnapshot(includePreviewThreadPages = true)
    }

    /** The send runs in this manager's scope; the job is returned so a background run can wait for it to end. */
    /** Whether the watch got its own alert (Gemini 12-07 r2 R2-M07: the result, not only that a send started). */
    /**
     * [titlesAllowed]: whether boards and titles may leave the phone now (false once the app lock is set). Read again
     * right before the send to each watch: the lock set while the watches are looked up or while one is sent to stops
     * the rest, and the alert counts as not sent (the phone's own, count-only, is bridged instead).
     */
    fun sendWatchAlert(matches: List<CatalogWatchAlertMatch>, titlesAllowed: () -> Boolean): kotlinx.coroutines.Deferred<Boolean>? {
        if (!isModernProfileActive() || matches.isEmpty() || !canUseWearDataLayer() || !titlesAllowed()) return null
        return scope.async {
            try {
                sendWatchAlertInternal(matches, titlesAllowed)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w(TAG, "Failed to send watch alert: ${error.message}")
                false
            }
        }
    }

    /**
     * Tells every reachable watch that boards and titles are hidden from now ([WATCH_TITLES_HIDDEN_PATH]): the alerts it
     * shows become count-only. [stillHidden] is read before each send (the lock taken off meanwhile sends nothing more).
     * Whether every watch took the message: every reachable one, nearby or not; none reachable, nothing to tell, true; a
     * lookup that failed, false (tried again by [tellUntilTaken]).
     *
     * A watch that declares [WATCH_LOCK_ORDER_CAPABILITY] gets the ordered form ([watchTitlesHiddenPayloadFor]): where
     * this phone stands among its snapshots, read after the lock was set (each send reads it after [stillHidden]), so the
     * watch can tell a history made after the lock was taken off from an earlier one with no clock. While that lookup
     * fails, every watch gets the decimal form at once and the word is told again (false).
     */
    suspend fun tellWatchesTitlesHidden(stillHidden: () -> Boolean): Boolean {
        if (!canUseWearDataLayer()) return true
        val appContext = context.applicationContext
        val readsOrdered = lockOrderWatchIds()
        val told = tellEveryWatch(v2WatchNodes(), stillHidden) { node ->
            val payload = watchTitlesHiddenPayloadFor(
                System.currentTimeMillis(), watchSnapshotOrderNow(sessionOrder), readsOrdered?.contains(node.id) == true,
            )
            Wearable.getMessageClient(appContext)
                .sendMessage(node.id, WATCH_TITLES_HIDDEN_PATH, payload)
                .awaitOrNull(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS) != null
        }
        return told && readsOrdered != null
    }

    /** The reachable watches that read the ordered lock word; null when the lookup failed. */
    private suspend fun lockOrderWatchIds(): Set<String>? =
        Wearable.getCapabilityClient(context.applicationContext)
            .getCapability(WATCH_LOCK_ORDER_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
            .awaitOrNull(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS)
            ?.nodes?.mapTo(mutableSetOf()) { it.id }

    /** [tellWatchesTitlesHidden] until taken ([tellUntilTaken]), on this sync's scope: the caller's thread is free at once. */
    fun tellWatchesTitlesHiddenInBackground(stillHidden: () -> Boolean) {
        val _ = scope.launch {
            if (!tellUntilTaken(stillHidden) { tellWatchesTitlesHidden(stillHidden) }) {
                Logger.w(TAG, "A watch could not be told to hide its titles; told again when it comes back")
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
                runSuspendCatchingPreservingCancellation {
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
        val command = runSuspendCatchingPreservingCancellation {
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

    /** Acts on a command changed into its type first; one that lacks what its type needs is refused and logged. */
    private suspend fun handleCommand(command: WatchCommand, sourceNodeId: String?) {
        when (val receipt = receiveWatchCommand(command)) {
            is WatchCommandReceipt.Refused ->
                Logger.w(TAG, "Watch command refused: type=${receipt.type}, reason=${receipt.reason}")
            is WatchCommandReceipt.Accepted -> when (val received = receipt.command) {
                is ReceivedWatchCommand.Refresh -> handleRefreshCommand()
                is ReceivedWatchCommand.OpenBoard -> enqueueWhenUiStarted(watchAiCommandOf(received), sourceNodeId)
                is ReceivedWatchCommand.OnThread -> enqueueWhenUiStarted(watchAiCommandOf(received), sourceNodeId)
                is ReceivedWatchCommand.ReducePlayback -> handlePlaybackReductionCommand(received, sourceNodeId)
                is ReceivedWatchCommand.RemoveFromWatchList -> {
                    val sources = watchList
                    if (sources == null) {
                        Logger.w(TAG, "A delete from the watch's list came, but no list is kept")
                    } else {
                        // The answer goes back in the next snapshot: the answers are one of the list's inputs.
                        sources.removals.remove(received)
                    }
                }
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
                runSuspendCatchingPreservingCancellation {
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
                // With the alerts and the background refresh off no worker runs: the watch's own refresh asks then.
                checkWatchWordMatches { commit -> runIfModernProfileGenerationCurrent(expectedGeneration, commit) }
            } finally {
                if (didStartRefresh) {
                    withContext(NonCancellable) { finishWatchRefresh() }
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

    /**
     * Pause/stop act now on the thread screen that is still composed (also in
     * the background or behind the app lock) instead of waiting for the UI
     * (C-4/D7). They are queued as well only when a queued start/seek could
     * otherwise run after them, which keeps the watch's order.
     */
    private suspend fun handlePlaybackReductionCommand(command: ReceivedWatchCommand.ReducePlayback, sourceNodeId: String?) {
        val remoteCommand = when (command.act) {
            ReceivedWatchCommand.PlaybackReduction.Pause -> ThreadReadAloudRemoteControl.Command.Pause
            ReceivedWatchCommand.PlaybackReduction.Stop -> ThreadReadAloudRemoteControl.Command.Stop
        }
        val handled = withContext(Dispatchers.Main.immediate) {
            ThreadReadAloudRemoteControl.dispatch(remoteCommand, command.boardId, command.boardUrl, command.threadId)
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
            watchAiCommandOf(command)?.let { enqueueWhenUiStarted(it, sourceNodeId) }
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
        val _ = sendInTurn { // false: logged; the watch asks again
            buildSnapshot(
                boards = stateStore.readBoards(),
                history = stateStore.readHistory().watchTopHistory(),
                watchWords = stateStore.watchWords.first(),
                readAloud = currentReadAloud(),
                includePreviewThreadPages = includePreviewThreadPages,
                watchList = watchList?.current(),
            )
        }
    }

    /**
     * The status a snapshot carries, with the order of the newest update sent before it was read (read first: the
     * status is never older than the order says).
     */
    private fun currentReadAloud(): Pair<WatchReadAloudStatus?, WatchReadAloudOrder?> {
        val order = watchReadAloudOrderNow(sessionOrder)
        return WatchReadAloudStatusStore.status.value to order
    }

    /** This process's place among the phone's processes ([watchSessionOrder]); read once. */
    private val sessionOrder: Long by lazy {
        val bootCount = runCatching {
            android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        watchSessionOrder(bootCount, android.os.Process.getStartElapsedRealtime())
    }

    private suspend fun buildSnapshot(
        boards: List<BoardSummary>,
        history: List<ThreadHistoryEntry>,
        watchWords: List<String>,
        readAloud: Pair<WatchReadAloudStatus?, WatchReadAloudOrder?>,
        includePreviewThreadPages: Boolean = true,
        watchList: WatchListInputs?,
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
            readAloudStatus = readAloud.first
        // Numbered when built, as generatedAtMillis is dated (12-7 (a)).
        ).copy(
            readAloudOrder = readAloud.second,
            watchList = watchList?.let { list ->
                com.valoser.futacha.shared.watch.buildWatchList(
                    watchWordMatches = list.watchWordMatches,
                    patrol = list.patrol,
                    boards = boards,
                    titlesHidden = list.titlesHidden,
                    removeAnswers = list.removeAnswers,
                ) { json.encodeToString(com.valoser.futacha.shared.watch.WatchList.serializer(), it) }
            },
        ).withWatchSendOrder(sessionOrder)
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

    @OnlyCancelFails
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
                    entry.toWatchThreadKey() to metadata.toThreadPage(fileSystem)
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
        // The lock as it is now, not as it was when the list was built (before the previews were read).
        val allowed = snapshot.asAllowedNow(TitlesOutsideTheApp.hidden.value)
        val (delivered, encoded) = com.valoser.futacha.shared.watch.fitWatchSnapshotWithinPayload(
            allowed.withoutFieldsTheWatchDoesNotShow(), WATCH_SNAPSHOT_PAYLOAD_MAX_BYTES - 1_024
        ) { json.encodeToString(WatchSnapshot.serializer(), it) } ?: return true
        // The acknowledgement is registered before the last check of the lock: its registration waits for a Mutex, and a
        // lock set while it waited would otherwise reach the watch only after the titles. Nothing from the check to the
        // write waits (WatchDataLayerLockArchitectureTest).
        val ackId = nextSnapshotAckId(delivered)
        registerPendingSnapshotAck(ackId, delivered)
        var sentDataItem = false
        try {
            // Set while it was encoded or registered: not written; the send is tried again, and the next try leaves the
            // titles out.
            if (delivered.asAllowedNow(TitlesOutsideTheApp.hidden.value) != delivered) return false
            // State goes over the Data Layer only (Phase 9, 9-1): it keeps the item while the
            // watch is away and delivers it on reconnection. Urgent so it does not wait for a sync.
            val request = PutDataMapRequest.create(WATCH_SNAPSHOT_PATH).apply {
                dataMap.putString(WATCH_SNAPSHOT_KEY, encoded)
                dataMap.putString(WATCH_SNAPSHOT_ACK_KEY, ackId)
                dataMap.putLong("generatedAtMillis", snapshot.generatedAtMillis)
                dataMap.putLong(WATCH_PROTOCOL_VERSION_KEY, WATCH_PROTOCOL_VERSION.toLong())
            }.asPutDataRequest().setUrgent()

            sentDataItem = (Wearable.getDataClient(context.applicationContext)
                .putDataItem(request)
                .awaitOrNull(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS) != null)
            return sentDataItem
        } finally {
            // Not written (the check, a failure or a cancel): its registration goes with it, once.
            if (!sentDataItem) withContext(NonCancellable) { removePendingSnapshotAck(ackId) }
        }
    }

    private suspend fun sendWatchAlertInternal(matches: List<CatalogWatchAlertMatch>, titlesAllowed: () -> Boolean): Boolean {
        if (!canUseWearDataLayer()) return false
        val detected = WatchAlert(
            detectedAtMillis = System.currentTimeMillis(),
            // A place of its own among this process's snapshots, taken after the lock was last checked: a lock set before
            // it stops the send (sendTitledToEach asks again), and one set after it reads a later place for its word.
            madeOrder = watchAlertOrderNow(sessionOrder),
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
        // The watch replies with this id once it shows the alert (WatchAlertShownReplies).
        val alertId = java.util.UUID.randomUUID().toString()
        val payload = fittedWatchAlertPayload(detected.copy(alertId = alertId), json)
        if (payload == null) {
            Logger.w(TAG, "Skipped watch alert because even one shortened match is too large")
            return false
        }
        val appContext = context.applicationContext
        // Not delivered while the watches are unknown: tried again as an alert no watch took.
        val nodes = (v2WatchNodes() as? WatchNodes.Known)?.all?.nearbyOrAll(Node::isNearby).orEmpty()
        if (nodes.isEmpty()) return false
        // Delivered only when it was sent to every watch and every one says it shows it.
        return watchAlertShownReplies.allShown(alertId, nodes.map { it.id }, WATCH_ALERT_SHOWN_WAIT_MILLIS) {
            sendTitledToEach(nodes, titlesAllowed) { node ->
                Wearable.getMessageClient(appContext)
                    .sendMessage(node.id, WATCH_ALERT_PATH, payload)
                    .awaitOrNull(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS) != null
            }
        }
    }

    private suspend fun sendReadAloudStatusUpdate(status: WatchReadAloudStatus?): Boolean {
        if (!canUseWearDataLayer()) return false
        val update = buildWatchReadAloudStatusUpdate(
            status = status,
            nowMillis = System.currentTimeMillis(),
            sessionOrder = sessionOrder,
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

    /** Reachable watches with the v2 app (Phase 9, 9-1), as the lookup answered ([WatchNodes.Unknown] when it failed). */
    private suspend fun v2WatchNodes(): WatchNodes<Node> = watchNodesFrom(
        Wearable.getCapabilityClient(context.applicationContext)
            .getCapability(WATCH_WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
            .awaitOrNull(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS)
            ?.nodes
    )

    /** Whether a watch with the v2 app is reachable now; false while the lookup does not answer. */
    suspend fun hasReachableWatch(): Boolean = canUseWearDataLayer() && v2WatchNodes().knownOrNone().isNotEmpty()

    /** The watches known, or none while unknown: for a best-effort reply only. */
    private fun WatchNodes<Node>.knownOrNone(): List<Node> = when (this) {
        is WatchNodes.Known -> all
        WatchNodes.Unknown -> emptyList()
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

    @OnlyCancelFails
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
            // A thread this snapshot left out (its cap, the payload's fitting) keeps its count, so its replies are
            // still new when it comes back.
            val kept = keepCountsOfAbsentThreads(
                previousReplyCounts,
                snapshot.threads.associate { thread -> thread.toPreviousReplyCountKey() to thread.replyCount },
            )
            previousReplyCounts.clear()
            previousReplyCounts.putAll(kept)
        }
    }

    private fun nextSnapshotAckId(snapshot: WatchSnapshot): String {
        return "${snapshot.generatedAtMillis}-${System.nanoTime()}"
    }

    /** The sent thread's key: the same board in one spelling as the row the builder looks it up by. */
    private fun WatchThreadSummary.toPreviousReplyCountKey() =
        WatchThreadKey.of(boardId = boardId, boardUrl = boardUrl, threadId = threadId)

    private suspend fun SavedThreadRepository.loadThreadMetadataWithTimeout(
        threadId: String,
        boardId: String
    ) = withTimeoutOrNull(WATCH_METADATA_LOAD_TIMEOUT_MILLIS) {
        loadThreadMetadata(threadId, boardId).getOrNull()
    }

    private data class WatchSnapshotInputs(
        val boards: List<BoardSummary>,
        val history: List<ThreadHistoryEntry>,
        val watchWords: List<String>,
        val watchList: WatchListInputs?,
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
        private const val WATCH_ALERT_MAX_MATCHES = 8
        private const val WATCH_SNAPSHOT_RETRY_BASE_DELAY_MILLIS = 1_000L
        private const val WATCH_SNAPSHOT_RETRY_MAX_DELAY_MILLIS = 60_000L
        private const val WATCH_SNAPSHOT_RETRY_MAX_SHIFT = 6
        private const val WATCH_SNAPSHOT_SEND_MAX_ATTEMPTS = 5
        private const val WATCH_SNAPSHOT_SENDS_MAX = 8
        private const val WATCH_SNAPSHOT_REQUEST_TIMEOUT_MILLIS = 10_000L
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

/**
 * One history row as the change check sees it: what the builder would send of it ([sent]: its thread, with no time, board
 * list, watch words or counts the watch took, which are inputs of their own), and whether its previews are read
 * ([hasAutoSave]). Compared instead of a hand-made list of fields: the list left out the count read on the phone, which
 * the builder sends, so reading on in a thread sent nothing to the watch.
 */
internal data class WatchHistoryEntryFingerprint(val sent: WatchThreadSummary, val hasAutoSave: Boolean)

/**
 * The threads the watch can be sent, newest first: the snapshot holds at most [WATCH_SNAPSHOT_MAX_THREADS]. The stable
 * sort keeps the builder's own order for these (it sorts them again, now 20 entries instead of the whole history).
 */
internal fun List<ThreadHistoryEntry>.watchTopHistory(): List<ThreadHistoryEntry> =
    sortedByDescending { it.lastVisitedEpochMillis }.take(com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_MAX_THREADS)

/** The builder the change check asks; its clock is never read for a row (no read-aloud status is given). */
private val watchFingerprintBuilder = WatchSnapshotBuilder(nowMillis = { 0L })

internal fun List<ThreadHistoryEntry>.watchSnapshotFingerprint(): List<WatchHistoryEntryFingerprint> = map { entry ->
    WatchHistoryEntryFingerprint(
        sent = watchFingerprintBuilder.build(boards = emptyList(), history = listOf(entry), watchWords = emptyList()).threads.single(),
        hasAutoSave = entry.hasAutoSave,
    )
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
 * The place of an alert detected now among this process's snapshots ([WatchAlert.madeOrder]): the next number of the
 * snapshots' own count, so it comes after every snapshot numbered before it and after the place a lock word read before
 * it, and before the place of a lock word read after it. Null without a place for this process ([watchSessionOrder] 0).
 */
internal fun watchAlertOrderNow(
    sessionOrder: Long,
    sequenceSource: WatchReadAloudSequenceSource = watchSnapshotSequenceSource,
): WatchReadAloudOrder? =
    if (sessionOrder > 0L) WatchReadAloudOrder(sessionOrder, sequenceSource.sessionId, sequenceSource.next()) else null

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

/**
 * Sends what carries boards or titles to each of [targets], asking [titlesAllowed] right before each send: the app lock
 * set after the content was made (while the watches were looked up, or while one was sent to) stops the rest. Whether
 * every one of [targets] was sent to while allowed; a target stopped by the lock, or one the send failed for, makes it
 * false, so the caller treats the content as not shown there (the phone's own alert is bridged instead). Before, one
 * watch reached counted for all.
 */
internal suspend fun <T> sendTitledToEach(targets: List<T>, titlesAllowed: () -> Boolean, send: suspend (T) -> Boolean): Boolean {
    var sentAll = targets.isNotEmpty()
    for (target in targets) {
        if (!titlesAllowed()) return false
        if (!send(target)) sentAll = false
    }
    return sentAll
}

/**
 * Runs [tell] until it is taken, while [stillHidden]: once, then after each of [pauses] (1 s, 2 s … 30 s by default,
 * about a minute in all). A watch out of reach meanwhile is told again when it comes back (the capability event).
 * Whether it was taken (or the lock taken off meanwhile, so nothing is left to tell).
 */
internal suspend fun tellUntilTaken(
    stillHidden: () -> Boolean,
    pauses: List<Long> = List(6) { com.valoser.futacha.shared.notification.notificationRetryDelayMillis(it) },
    tell: suspend () -> Boolean,
): Boolean {
    for (attempt in 0..pauses.size) {
        if (!stillHidden()) return true
        if (com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { tell() }.getOrDefault(false)) return true
        if (attempt < pauses.size) kotlinx.coroutines.delay(pauses[attempt])
    }
    return false
}
